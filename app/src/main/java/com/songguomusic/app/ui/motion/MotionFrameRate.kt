package com.songguomusic.app.ui.motion

import android.os.Build
import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.FrameRateCategory
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.preferredFrameRate
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import com.songguomusic.app.LocalDisplayRefreshRatePreference
import com.songguomusic.app.data.prefs.DisplayRefreshRatePreference
import com.songguomusic.app.displayMaxRefreshRateHz
import com.songguomusic.app.requestMotionHighRefreshRate

/** High follows this drawing owner through its final motion frame. */
internal fun Modifier.motionFrameRate(moving: () -> Boolean): Modifier {
    if (Build.VERSION.SDK_INT < 35) return this
    return composed {
        val view = LocalView.current
        val refreshPref = LocalDisplayRefreshRatePreference.current
        val allowHigh = refreshPref != DisplayRefreshRatePreference.POWER_SAVING_60
        // A popped entry may change its local lifecycle before its last visible
        // navigation frame. The actual window's View-tree owner retains this lease.
        val lifecycle = view.findViewTreeLifecycleOwner()?.lifecycle ?: LocalLifecycleOwner.current.lifecycle
        val currentMoving by rememberUpdatedState(moving)
        val movingNow by remember(allowHigh) { derivedStateOf { allowHigh && currentMoving() } }
        var held by remember(view) { mutableStateOf(false) }
        val lease = remember(view) { MotionFrameRateLease(view) { held = it } }
        DisposableEffect(lease, lifecycle) {
            lease.start(lifecycle)
            onDispose { lease.dispose() }
        }
        // Read derivedStateOf in composition (not only inside SideEffect) so false<->true
        // transitions always recompose this scope and release the lease promptly when motion stops.
        val activeNow = movingNow
        SideEffect { lease.update(activeNow) }
        // Request exact numeric highest Hz (e.g. 120f) bound directly to an inner OwnedLayer
        // so Compose 1.12's AndroidComposeView votes 120f on every dispatchDraw while active.
        if (held && allowHigh) {
            val highHz = remember(view) { displayMaxRefreshRateHz(view).toFloat() }
            if (highHz > 60f) Modifier.preferredFrameRate(highHz).graphicsLayer {}
            else Modifier.preferredFrameRate(FrameRateCategory.High).graphicsLayer {}
        } else Modifier
    }
}

private class MotionFrameRateLease(
    private val view: View,
    private val onHeldChanged: (Boolean) -> Unit,
) : View.OnAttachStateChangeListener, ViewTreeObserver.OnWindowFocusChangeListener {
    private val token = Any()
    private var lifecycle: Lifecycle? = null
    private var observerTree: ViewTreeObserver? = null
    private var moving = false
    private var held = false
    private var releasePending = false
    private val lifecycleObserver = LifecycleEventObserver { _, _ -> reconcile() }
    private val release = Runnable {
        releasePending = false
        if (!moving || !eligible()) setHeld(false)
    }

    fun start(lifecycle: Lifecycle) {
        this.lifecycle = lifecycle
        lifecycle.addObserver(lifecycleObserver)
        view.addOnAttachStateChangeListener(this)
        observeFocus()
        reconcile()
    }

    fun update(moving: Boolean) {
        if (this.moving == moving) return
        this.moving = moving
        reconcile()
    }

    private fun eligible(): Boolean = view.isAttachedToWindow && view.hasWindowFocus() &&
        lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true

    private fun reconcile() {
        if (!eligible()) {
            cancelRelease()
            setHeld(false)
        } else if (moving) {
            cancelRelease()
            setHeld(true)
        } else if (held && !releasePending) {
            // One cleanup boundary keeps the final submitted pose under the same
            // request. This callback schedules no draw and never reposts itself.
            releasePending = true
            view.postOnAnimation(release)
        }
    }

    private fun setHeld(value: Boolean) {
        if (held == value) return
        held = value
        requestMotionHighRefreshRate(view, token, value)
        onHeldChanged(value)
    }

    private fun cancelRelease() {
        if (!releasePending) return
        view.removeCallbacks(release)
        releasePending = false
    }

    private fun observeFocus() {
        observerTree?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(this)
        observerTree = view.viewTreeObserver.also { it.addOnWindowFocusChangeListener(this) }
    }

    override fun onViewAttachedToWindow(view: View) {
        observeFocus()
        reconcile()
    }

    override fun onViewDetachedFromWindow(view: View) {
        observerTree?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(this)
        observerTree = null
        reconcile()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) = reconcile()

    fun dispose() {
        cancelRelease()
        lifecycle?.removeObserver(lifecycleObserver)
        lifecycle = null
        view.removeOnAttachStateChangeListener(this)
        observerTree?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(this)
        observerTree = null
        setHeld(false)
    }
}
