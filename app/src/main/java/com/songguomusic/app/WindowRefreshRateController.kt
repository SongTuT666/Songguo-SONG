package com.songguomusic.app

import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.preferredFrameRate
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.songguomusic.app.data.prefs.DisplayRefreshRatePreference
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class DisplayRefreshMode(
    val id: Int,
    val width: Int,
    val height: Int,
    val refreshRate: Float,
)

internal fun selectDisplayRefreshMode(
    current: DisplayRefreshMode,
    supportedModes: List<DisplayRefreshMode>,
): DisplayRefreshMode = selectDisplayRefreshMode(current, supportedModes, Float.POSITIVE_INFINITY)

internal fun selectDisplayRefreshMode(
    current: DisplayRefreshMode,
    supportedModes: List<DisplayRefreshMode>,
    maxRefreshRateHz: Float,
): DisplayRefreshMode {
    val cap = if (maxRefreshRateHz.isFinite() && maxRefreshRateHz > 0f) maxRefreshRateHz else Float.POSITIVE_INFINITY
    var selected: DisplayRefreshMode? = null
    for (mode in supportedModes) {
        if (mode.width == current.width && mode.height == current.height &&
            mode.refreshRate.isFinite() && mode.refreshRate > 0f &&
            mode.refreshRate <= cap + 0.5f &&
            (selected == null || mode.refreshRate > selected.refreshRate)) {
            selected = mode
        }
    }
    if (selected != null) return selected
    var fallback = current
    for (mode in supportedModes) {
        if (mode.width == current.width && mode.height == current.height &&
            mode.refreshRate.isFinite() && mode.refreshRate > 0f &&
            (!fallback.refreshRate.isFinite() || fallback.refreshRate <= 0f ||
                mode.refreshRate < fallback.refreshRate)) {
            fallback = mode
        }
    }
    return fallback
}

private fun Display.highestRefreshMode(maxRefreshRateHz: Float = Float.POSITIVE_INFINITY): DisplayRefreshMode {
    val current = mode
    return selectDisplayRefreshMode(
        DisplayRefreshMode(current.modeId, current.physicalWidth, current.physicalHeight, current.refreshRate),
        supportedModes.map { mode ->
            DisplayRefreshMode(mode.modeId, mode.physicalWidth, mode.physicalHeight, mode.refreshRate)
        },
        maxRefreshRateHz,
    )
}

internal val LocalDisplayRefreshRatePreference =
    compositionLocalOf { DisplayRefreshRatePreference.FOLLOW_DISPLAY }

internal object DisplayRefreshRateRuntime {
    @Volatile
    var mode: DisplayRefreshRatePreference = DisplayRefreshRatePreference.FOLLOW_DISPLAY
        private set
    private val controllers = mutableSetOf<WindowRefreshRateController>()
    private val listeners = LinkedHashSet<(DisplayRefreshRatePreference) -> Unit>()

    fun register(controller: WindowRefreshRateController) { controllers.add(controller) }
    fun unregister(controller: WindowRefreshRateController) { controllers.remove(controller) }

    fun addListener(listener: (DisplayRefreshRatePreference) -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: (DisplayRefreshRatePreference) -> Unit) {
        listeners.remove(listener)
    }

    fun update(next: DisplayRefreshRatePreference) {
        if (mode == next) return
        mode = next
        controllers.toList().forEach { it.refresh() }
        listeners.toList().forEach { it(next) }
    }
}

internal fun displayMaxRefreshRateHz(view: View): Int {
    val targetDisplay = view.display ?: view.context.getSystemService(DisplayManager::class.java)
        ?.getDisplay(Display.DEFAULT_DISPLAY) ?: return 60
    val hz = targetDisplay.highestRefreshMode().refreshRate
    return if (hz.isFinite() && hz > 0f) hz.roundToInt().coerceAtLeast(60) else 60
}

/** Active motion leases belong to their real drawing View and its native children. */
private object MotionRefreshRateRequests {
    private val owners = WeakHashMap<View, MutableSet<Any>>()
    private val controllers = mutableSetOf<WindowRefreshRateController>()

    fun register(controller: WindowRefreshRateController) { controllers.add(controller) }
    fun unregister(controller: WindowRefreshRateController) { controllers.remove(controller) }

    fun update(view: View, token: Any, active: Boolean) {
        val changed = if (active) owners.getOrPut(view) { mutableSetOf() }.add(token)
        else owners[view]?.let { tokens ->
            val removed = tokens.remove(token)
            if (tokens.isEmpty()) owners.remove(view)
            removed
        } ?: false
        if (changed) controllers.forEach { it.refreshMotionViewRates(view) }
    }

    fun contains(view: View): Boolean {
        var owner: View? = view
        while (owner != null) {
            if (owners[owner]?.isNotEmpty() == true) return true
            owner = owner.parent as? View
        }
        return false
    }

    fun owns(view: View): Boolean = owners[view]?.isNotEmpty() == true

    fun hasActiveIn(rootView: View): Boolean {
        for ((owner, tokens) in owners) {
            if (tokens.isNotEmpty() && owner.isAttachedToWindow && owner.rootView === rootView) {
                return true
            }
        }
        return false
    }
}

internal fun resolveWindowPreferredRefreshRate(
    preference: DisplayRefreshRatePreference,
    highestRefreshRateHz: Float,
    capped60Hz: Float,
    @Suppress("UNUSED_PARAMETER") hasActiveMotion: Boolean,
    sdk: Int,
): Float {
    val high = highestRefreshRateHz.takeIf { it.isFinite() && it > 0f } ?: 0f
    val cap60 = minOf(capped60Hz.takeIf { it.isFinite() && it > 0f } ?: 60f, 60f)
    if (sdk >= 35) {
        return when (preference) {
            DisplayRefreshRatePreference.POWER_SAVING_60 -> cap60
            DisplayRefreshRatePreference.LOCKED_HIGH -> high
            // Keep window.attributes invariant under FOLLOW_DISPLAY on API 35+: mutating
            // preferredRefreshRate/preferredDisplayModeId mid-touch triggers WMS relayoutWindow
            // and display-mode renegotiation on OEM panels, stalling drags across all pages.
            // High Hz during touch/scroll/lyrics is driven via frameRateBoostOnTouchEnabled,
            // View.requestedFrameRate and Compose Modifier.preferredFrameRate instead.
            DisplayRefreshRatePreference.FOLLOW_DISPLAY -> 0f
        }
    }
    return when (preference) {
        DisplayRefreshRatePreference.POWER_SAVING_60 -> cap60
        DisplayRefreshRatePreference.LOCKED_HIGH,
        DisplayRefreshRatePreference.FOLLOW_DISPLAY -> high
    }
}

internal fun resolveWindowPreferredDisplayModeId(
    preference: DisplayRefreshRatePreference,
    highestModeId: Int,
    capped60ModeId: Int,
    @Suppress("UNUSED_PARAMETER") hasActiveMotion: Boolean,
    sdk: Int,
): Int {
    if (sdk >= 35) {
        return when (preference) {
            DisplayRefreshRatePreference.POWER_SAVING_60 -> capped60ModeId
            DisplayRefreshRatePreference.LOCKED_HIGH -> highestModeId
            DisplayRefreshRatePreference.FOLLOW_DISPLAY -> 0
        }
    }
    if (sdk == 34) {
        return when (preference) {
            DisplayRefreshRatePreference.POWER_SAVING_60 -> capped60ModeId
            DisplayRefreshRatePreference.LOCKED_HIGH,
            DisplayRefreshRatePreference.FOLLOW_DISPLAY -> highestModeId
        }
    }
    return if (preference == DisplayRefreshRatePreference.POWER_SAVING_60) capped60ModeId else highestModeId
}

internal fun resolveFrameRatePowerSavingsBalanced(
    preference: DisplayRefreshRatePreference,
    @Suppress("UNUSED_PARAMETER") hasActiveMotion: Boolean,
): Boolean = when (preference) {
    DisplayRefreshRatePreference.POWER_SAVING_60 -> true
    DisplayRefreshRatePreference.LOCKED_HIGH -> false
    DisplayRefreshRatePreference.FOLLOW_DISPLAY -> true
}

internal fun resolveFrameRateBoostOnTouchEnabled(
    preference: DisplayRefreshRatePreference,
): Boolean = preference != DisplayRefreshRatePreference.POWER_SAVING_60

internal fun resolveViewRequestedFrameRate(
    preference: DisplayRefreshRatePreference,
    highestRefreshRateHz: Float,
    moving: Boolean,
    defaultCategory: Float,
    highCategory: Float,
): Float {
    val high = highestRefreshRateHz.takeIf { it.isFinite() && it > 0f } ?: highCategory
    return when (preference) {
        DisplayRefreshRatePreference.LOCKED_HIGH -> high
        DisplayRefreshRatePreference.POWER_SAVING_60 -> 60f
        DisplayRefreshRatePreference.FOLLOW_DISPLAY -> if (moving) high else defaultCategory
    }
}

internal fun requestMotionHighRefreshRate(view: View, token: Any, active: Boolean) {
    if (Build.VERSION.SDK_INT >= 35) MotionRefreshRateRequests.update(view, token, active)
}

/** A visible app window requests its display's highest rate at the current resolution. */
internal class WindowRefreshRateController private constructor(
    private val window: Window?,
    private val decor: View,
) {
    constructor(window: Window) : this(window, window.decorView)
    constructor(rootView: View) : this(null, rootView)

    private val windowManager = window?.windowManager ?: decor.context.getSystemService(WindowManager::class.java)
    private val displayManager = decor.context.getSystemService(DisplayManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private class ViewRateOverride(
        val originalRate: Float,
        val originalWebViewRate: Float?,
        var appliedRate: Float,
        var appliedWebViewRate: Float?,
    )
    private val originalViewRates = WeakHashMap<View, ViewRateOverride>()
    private var active = false
    private var displayId = Display.INVALID_DISPLAY
    private var originalWindowRate = 0f
    private var originalWindowMode = 0
    private var originalPowerSavingsBalanced = true
    private var originalBoostOnTouch = true
    private var appliedWindowRate = 0f
    private var appliedWindowMode = 0
    private var appliedPowerSavingsBalanced = true
    private var appliedBoostOnTouch = true
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = refresh()
        override fun onDisplayRemoved(displayId: Int) = refresh()
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == this@WindowRefreshRateController.displayId) refresh()
        }
    }
    private var viewRateRefreshPosted = false
    private val applyPostedViewRates = Runnable {
        viewRateRefreshPosted = false
        if (active) {
            if (decor.display?.displayId != displayId) updateWindowRate()
            if (Build.VERSION.SDK_INT >= 35) updateViewRates(decor)
        }
    }
    private val layoutListener = ViewTreeObserver.OnGlobalLayoutListener {
        if (active && !viewRateRefreshPosted) {
            viewRateRefreshPosted = true
            handler.post(applyPostedViewRates)
        }
    }
    private val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
        if (focused && !viewRateRefreshPosted) {
            viewRateRefreshPosted = true
            handler.post(applyPostedViewRates)
        }
    }

    fun start() {
        if (active) return
        val attributes = windowAttributes() ?: return
        active = true
        originalWindowRate = attributes.preferredRefreshRate
        originalWindowMode = attributes.preferredDisplayModeId
        if (Build.VERSION.SDK_INT >= 35) {
            originalPowerSavingsBalanced = attributes.isFrameRatePowerSavingsBalanced
            appliedPowerSavingsBalanced = originalPowerSavingsBalanced
            originalBoostOnTouch = attributes.frameRateBoostOnTouchEnabled
            appliedBoostOnTouch = originalBoostOnTouch
        }
        MotionRefreshRateRequests.register(this)
        DisplayRefreshRateRuntime.register(this)
        displayManager?.registerDisplayListener(displayListener, handler)
        decor.viewTreeObserver.addOnGlobalLayoutListener(layoutListener)
        decor.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)
        refresh()
    }

    fun stop() {
        if (!active) return
        active = false
        viewRateRefreshPosted = false
        handler.removeCallbacks(applyPostedViewRates)
        MotionRefreshRateRequests.unregister(this)
        DisplayRefreshRateRuntime.unregister(this)
        displayManager?.unregisterDisplayListener(displayListener)
        decor.viewTreeObserver.takeIf { it.isAlive }?.apply {
            removeOnGlobalLayoutListener(layoutListener)
            removeOnWindowFocusChangeListener(focusListener)
        }
        val attributes = windowAttributes()
        if (attributes != null && attributes.preferredDisplayModeId == appliedWindowMode &&
            abs(attributes.preferredRefreshRate - appliedWindowRate) < .01f) {
            attributes.preferredRefreshRate = originalWindowRate
            attributes.preferredDisplayModeId = originalWindowMode
            if (Build.VERSION.SDK_INT >= 35) {
                attributes.isFrameRatePowerSavingsBalanced = originalPowerSavingsBalanced
                attributes.frameRateBoostOnTouchEnabled = originalBoostOnTouch
            }
            applyWindowAttributes(attributes)
        }
        if (Build.VERSION.SDK_INT >= 35) {
            for ((view, rates) in originalViewRates) {
                // An attached View moved to another window now belongs to that
                // window's controller. Its earlier owner only drops the receipt.
                if (view.isAttachedToWindow && view.rootView !== decor.rootView) continue
                if (view is RendererWebView &&
                    view.highRefreshRateOverride == rates.appliedWebViewRate) {
                    view.highRefreshRateOverride = rates.originalWebViewRate ?: 0f
                }
                if (view.requestedFrameRate.compareTo(rates.appliedRate) == 0) {
                    view.requestedFrameRate = rates.originalRate
                }
            }
        }
        originalViewRates.clear()
        displayId = Display.INVALID_DISPLAY
    }

    fun refresh() {
        if (!active) return
        updateWindowRate()
        if (Build.VERSION.SDK_INT >= 35) updateViewRates(decor)
    }

    internal fun refreshMotionViewRates(owner: View) {
        if (active && (owner.rootView === decor.rootView ||
                (!owner.isAttachedToWindow && originalViewRates.containsKey(owner)))) {
            // Never mutate window.attributes mid-touch/motion; drive dynamic high Hz via
            // View.requestedFrameRate and Compose preferredFrameRate only.
            if (Build.VERSION.SDK_INT >= 35) updateViewRates(decor)
        }
    }

    private fun updateWindowRate() {
        @Suppress("DEPRECATION")
        val display = decor.display ?: windowManager.defaultDisplay
        displayId = display.displayId
        val pref = DisplayRefreshRateRuntime.mode
        val highest = display.highestRefreshMode()
        val capped60 = display.highestRefreshMode(60f)
        val hasActiveMotion = Build.VERSION.SDK_INT >= 35 && MotionRefreshRateRequests.hasActiveIn(decor.rootView)
        val desiredRate = resolveWindowPreferredRefreshRate(
            preference = pref,
            highestRefreshRateHz = highest.refreshRate,
            capped60Hz = capped60.refreshRate,
            hasActiveMotion = hasActiveMotion,
            sdk = Build.VERSION.SDK_INT,
        )
        val desiredMode = resolveWindowPreferredDisplayModeId(
            preference = pref,
            highestModeId = highest.id,
            capped60ModeId = capped60.id,
            hasActiveMotion = hasActiveMotion,
            sdk = Build.VERSION.SDK_INT,
        )
        val desiredBalanced = resolveFrameRatePowerSavingsBalanced(pref, hasActiveMotion)
        val desiredBoostOnTouch = resolveFrameRateBoostOnTouchEnabled(pref)
        if (Build.VERSION.SDK_INT < 35 && (!desiredRate.isFinite() || desiredRate <= 0f)) return
        appliedWindowRate = desiredRate
        appliedWindowMode = desiredMode
        appliedPowerSavingsBalanced = desiredBalanced
        appliedBoostOnTouch = desiredBoostOnTouch
        val attributes = windowAttributes() ?: return
        val balancedChanged = Build.VERSION.SDK_INT >= 35 &&
            (attributes.isFrameRatePowerSavingsBalanced != appliedPowerSavingsBalanced ||
                attributes.frameRateBoostOnTouchEnabled != appliedBoostOnTouch)
        if (attributes.preferredDisplayModeId != appliedWindowMode ||
            abs(attributes.preferredRefreshRate - appliedWindowRate) >= .01f ||
            balancedChanged) {
            attributes.preferredRefreshRate = appliedWindowRate
            attributes.preferredDisplayModeId = appliedWindowMode
            if (Build.VERSION.SDK_INT >= 35) {
                attributes.isFrameRatePowerSavingsBalanced = appliedPowerSavingsBalanced
                attributes.frameRateBoostOnTouchEnabled = appliedBoostOnTouch
            }
            applyWindowAttributes(attributes)
        }
    }

    private fun windowAttributes(): WindowManager.LayoutParams? =
        window?.attributes ?: (decor.layoutParams as? WindowManager.LayoutParams)

    private fun applyWindowAttributes(attributes: WindowManager.LayoutParams) {
        if (window != null) window.attributes = attributes
        else if (decor.isAttachedToWindow) windowManager.updateViewLayout(decor, attributes)
    }

    private fun updateViewRates(
        view: View,
        movingParent: Boolean = MotionRefreshRateRequests.contains(view) ||
            (view === decor && MotionRefreshRateRequests.hasActiveIn(decor.rootView)),
        highestHz: Float = view.highestRefreshRate(),
    ) {
        if (Build.VERSION.SDK_INT < 35) return
        val pref = DisplayRefreshRateRuntime.mode
        val previous = view.requestedFrameRate
        val moving = movingParent || MotionRefreshRateRequests.owns(view)
        // Explicit numeric Hz ensures devices whose FrameRateCategoryRate.high is <120Hz
        // (e.g. OnePlus 13: high=90Hz, hasArrSupport=false) still reach native 120Hz when active.
        val requested = resolveViewRequestedFrameRate(
            preference = pref,
            highestRefreshRateHz = highestHz,
            moving = moving,
            defaultCategory = View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT,
            highCategory = View.REQUESTED_FRAME_RATE_CATEGORY_HIGH,
        )
        val renderer = view as? RendererWebView
        val webViewRate = renderer?.let {
            when (pref) {
                DisplayRefreshRatePreference.POWER_SAVING_60 -> 60f
                DisplayRefreshRatePreference.LOCKED_HIGH -> highestHz
                DisplayRefreshRatePreference.FOLLOW_DISPLAY -> if (moving) highestHz else 0f
            }
        }
        val rates = originalViewRates.getOrPut(view) {
            ViewRateOverride(previous, renderer?.highRefreshRateOverride, requested, webViewRate)
        }
        rates.appliedRate = requested
        rates.appliedWebViewRate = webViewRate
        if (view is RendererWebView) {
            view.highRefreshRateOverride = webViewRate ?: 0f
        }
        val unchanged = (previous.isNaN() && requested.isNaN()) ||
            (previous.isFinite() && requested.isFinite() && abs(previous - requested) < .01f)
        if (!unchanged) {
            view.requestedFrameRate = requested
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) updateViewRates(view.getChildAt(index), moving, highestHz)
        }
    }
}

/** On API 35+ ARR, active touch/motion leases drive 120Hz via motionFrameRate without pinning idle frames. */
internal fun Modifier.followDisplayRefreshRate(): Modifier = this

/**
 * Root Compose frame-rate vote for explicit user modes on API 35+.
 * Compose's AndroidComposeView resets requestedFrameRate every dispatchDraw from its
 * drawn OwnedLayers; placing a trailing graphicsLayer ensures FrameRateModifierNode
 * binds directly to a non-null OwnedLayer so LOCKED_HIGH and POWER_SAVING_60 always vote.
 */
internal fun Modifier.rootRefreshRatePreference(preference: DisplayRefreshRatePreference): Modifier {
    if (Build.VERSION.SDK_INT < 35) return this
    return when (preference) {
        DisplayRefreshRatePreference.FOLLOW_DISPLAY -> this
        DisplayRefreshRatePreference.POWER_SAVING_60 -> this.preferredFrameRate(60f).graphicsLayer {}
        DisplayRefreshRatePreference.LOCKED_HIGH -> composed {
            val view = LocalView.current
            val highHz = remember(view) { displayMaxRefreshRateHz(view).toFloat() }
            if (highHz > 60f) Modifier.preferredFrameRate(highHz).graphicsLayer {}
            else Modifier
        }
    }
}

private fun View.highestRefreshRate(): Float {
    val targetDisplay = display ?: context.getSystemService(DisplayManager::class.java)
        ?.getDisplay(Display.DEFAULT_DISPLAY) ?: return 0f
    return targetDisplay.highestRefreshMode().refreshRate.takeIf { it.isFinite() && it > 0f } ?: 0f
}

/** Install once inside each real Dialog or Popup content root. */
@Composable
internal fun FollowDisplayRefreshRate() {
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window
    val root = window?.decorView ?: view.rootView
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(root, window, lifecycleOwner) {
        val controller = if (window != null) WindowRefreshRateController(window)
            else WindowRefreshRateController(root)
        fun reconcile() {
            if (root.isAttachedToWindow &&
                lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                controller.start()
            } else controller.stop()
        }
        val attachment = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = reconcile()
            override fun onViewDetachedFromWindow(view: View) = controller.stop()
        }
        val observer = LifecycleEventObserver { _, _ -> reconcile() }
        root.addOnAttachStateChangeListener(attachment)
        lifecycleOwner.lifecycle.addObserver(observer)
        reconcile()
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            root.removeOnAttachStateChangeListener(attachment)
            controller.stop()
        }
    }
}
