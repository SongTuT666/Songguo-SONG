package com.songguomusic.app.ui.screens.home

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import coil3.size.Scale
import com.songguomusic.app.util.artworkDisplayIdentity
import com.songguomusic.app.util.loadArtworkBitmap
import com.songguomusic.app.visual.immersive.StageFramePacer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.ceil
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Bounded process-local LRU cache of decoded square covers + pre-sampled 4-quadrant paper light,
 * scoped to the active daily recommendation account/source so returning from the song list
 * presents the first real Photo Paper frame immediately without re-decoding artwork.
 */
internal object DailyPhotoCoverMemoryCache {
    private const val MAX_ENTRIES = 18
    private val lock = Any()
    private var ownerKey: String? = null
    private val entries = LinkedHashMap<String, DailyPhotoCoverPixels>(32, 0.75f, true)

    fun read(owner: String, key: String, identity: String): DailyPhotoCoverPixels? = synchronized(lock) {
        if (ownerKey != owner) return null
        entries[key]?.takeIf { it.identity == identity && it.bitmap?.isRecycled != true }
    }

    fun put(owner: String, pixels: DailyPhotoCoverPixels) = synchronized(lock) {
        if (ownerKey != owner) {
            entries.clear()
            ownerKey = owner
        }
        entries[pixels.key] = pixels
        while (entries.size > MAX_ENTRIES) {
            val iter = entries.entries.iterator()
            if (iter.hasNext()) {
                iter.next()
                iter.remove()
            } else break
        }
    }

    fun clear() = synchronized(lock) {
        entries.clear()
        ownerKey = null
    }
}

/**
 * Native OpenGL ES 2.0 TextureView for 每日推荐「相纸歌片」:
 * - Same-process zero-IPC rendering synchronized with Compose 120Hz motion and Choreographer Vsync
 * - Direct GPU texture upload from native artwork Bitmaps (no WebView / WebP re-encoding)
 * - Synchronous hit-testing on the last rendered card transforms
 * - Transparent alpha surface compositing cleanly over Compose's diffused cover atmosphere
 */
internal class DailyPhotoGlView(
    context: Context,
    private val ownerKey: String,
) : TextureView(context), TextureView.SurfaceTextureListener {

    var onPresented: () -> Unit = {}
    var onError: (String) -> Unit = {}

    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val work = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val imageSlots = Semaphore(2)

    private val latestScene = AtomicReference<DailyPhotoSceneFrame?>(null)
    private val sceneRevision = AtomicLong(0L)
    private val coverRevision = AtomicLong(0L)
    private val lastHitInstances = AtomicReference<List<DailyPhotoHitInstance>>(emptyList())
    private val readyCovers = ConcurrentHashMap<String, DailyPhotoCoverPixels>()

    private class CoverRequest(
        val identity: String,
        var requestUri: String?,
        val side: Int,
    ) {
        var job: Job? = null
        var priority: Int = Int.MAX_VALUE
        var needsLoad: Boolean = requestUri != null
        var attemptedUri: String? = null
        var retries: Int = 0
        var published: Boolean = false
    }

    private val coverRequests = LinkedHashMap<String, CoverRequest>()
    private var updatingQueue = false
    private var coverSerial = 0L

    @Volatile private var requestedActive = false
    @Volatile private var windowActive = true
    @Volatile private var released = false
    @Volatile private var firstFrameNotified = false
    @Volatile private var surfaceRevealed = false
    private var wakePosted = false
    private val postTraversalWake = Runnable {
        wakePosted = false
        if (!released) {
            sceneRevision.incrementAndGet()
            renderThread?.wakeAfterSync()
        }
    }
    private var renderThread: RenderThread? = null

    init {
        isOpaque = false
        alpha = 0f
        isFocusable = false
        isFocusableInTouchMode = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        surfaceTextureListener = this
    }

    fun submit(scene: DailyPhotoSceneFrame, artwork: List<DailyCdArtworkInput>) {
        if (released) return
        val previous = latestScene.get()
        latestScene.set(scene)
        updateArtworkQueue(scene, artwork)
        if (previous == null || previous != scene) {
            if (!firstFrameNotified) {
                sceneRevision.incrementAndGet()
                renderThread?.wakeUp()
            } else if (!wakePosted) {
                // Defer publishing sceneRevision + GL queueBuffer until after Choreographer#doFrame
                // hands off to RenderThread and HWUI acquires the previous TextureView frame,
                // guaranteeing SurfaceTexture transitions 0 -> 1 and fires onFrameAvailable every Vsync.
                wakePosted = true
                main.post(postTraversalWake)
            }
        }
    }

    fun setActive(active: Boolean) {
        if (released || requestedActive == active) return
        requestedActive = active
        sceneRevision.incrementAndGet()
        renderThread?.wakeUp()
    }

    /** Instant synchronous hit-test against the last rendered card geometry. */
    fun pick(x: Float, y: Float): String? {
        if (released || !requestedActive) return null
        return pickDailyPhotoHitInstance(lastHitInstances.get(), x, y)
    }

    fun release() {
        if (released) return
        released = true
        requestedActive = false
        onPresented = {}
        onError = {}
        main.removeCallbacks(postTraversalWake)
        wakePosted = false
        work.cancel()
        coverRequests.values.forEach { it.job?.cancel() }
        coverRequests.clear()
        readyCovers.clear()
        latestScene.set(null)
        lastHitInstances.set(emptyList())
        renderThread?.stopRendering()
        renderThread = null
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean = false

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        val active = visibility == View.VISIBLE
        if (windowActive == active) return
        windowActive = active
        if (active) renderThread?.onSurfaceMayHaveReset()
        sceneRevision.incrementAndGet()
        renderThread?.wakeUp()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus && windowActive && !released) {
            renderThread?.onSurfaceMayHaveReset()
            sceneRevision.incrementAndGet()
            renderThread?.wakeUp()
        }
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        if (released) return
        renderThread?.stopRendering()
        surfaceRevealed = false
        alpha = 0f
        renderThread = RenderThread(surface, width, height).also { it.start() }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        renderThread?.resize(width, height)
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        val thread = renderThread
        renderThread = null
        return if (thread != null) thread.detachSurface() else true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
        if (!released && !surfaceRevealed) {
            surfaceRevealed = true
            alpha = 1f
        }
    }

    private fun updateArtworkQueue(scene: DailyPhotoSceneFrame, artwork: List<DailyCdArtworkInput>) {
        if (released) return
        var widest = 1.0
        for (item in scene.items) {
            if (item.width.isFinite() && item.width > widest) widest = item.width.toDouble()
        }
        // Upload clean power-of-two square textures (512px max) for mipmapped crispness.
        val side = (ceil(widest.coerceIn(128.0, 512.0) / 128.0) * 128.0).toInt().let {
            if (it <= 256) 256 else 512
        }

        updatingQueue = true
        try {
            val preferred = artwork.sortedBy { it.coverPriority }.take(48)
            val needed = preferred.associateBy { it.key }
            coverRequests.values.forEach { it.priority = Int.MAX_VALUE }
            for (input in preferred) {
                val requestUri = input.uri?.toString()
                val existing = coverRequests[input.key]
                val identity = if (requestUri != null && existing != null && existing.requestUri == requestUri) {
                    existing.identity
                } else {
                    requestUri?.let(::artworkDisplayIdentity) ?: "paper:${input.fallbackSeed}"
                }
                if (existing == null || existing.identity != identity || existing.side < side) {
                    existing?.job?.cancel()
                    val req = CoverRequest(identity, requestUri, side).apply {
                        priority = input.coverPriority
                    }
                    coverRequests[input.key] = req
                    // Instant memory-cache hit when returning from song list or scrolling back.
                    val cached = DailyPhotoCoverMemoryCache.read(ownerKey, input.key, identity)
                    if (cached != null) {
                        req.needsLoad = false
                        req.published = true
                        readyCovers[input.key] = cached
                        coverRevision.incrementAndGet()
                    } else if (input.uri == null) {
                        req.needsLoad = false
                        req.published = true
                        readyCovers[input.key] = DailyPhotoCoverPixels(
                            key = input.key,
                            identity = identity,
                            bitmap = null,
                            paperLight = FloatArray(12) { 1f },
                            revision = ++coverSerial,
                        )
                        coverRevision.incrementAndGet()
                    }
                } else {
                    if (existing.requestUri != requestUri) {
                        existing.requestUri = requestUri
                        if (existing.published && readyCovers[input.key]?.bitmap == null &&
                            requestUri != existing.attemptedUri
                        ) {
                            existing.needsLoad = requestUri != null
                            existing.retries = 0
                        }
                    }
                    existing.priority = input.coverPriority
                }
            }
            if (coverRequests.size > 56) {
                val removable = coverRequests.keys.filter { it !in needed }
                for (key in removable) {
                    if (coverRequests.size <= 56) break
                    coverRequests.remove(key)?.job?.cancel()
                    readyCovers.remove(key)
                }
            }
        } finally {
            updatingQueue = false
        }
        scheduleCovers()
    }

    private fun scheduleCovers() {
        if (released || updatingQueue) return
        updatingQueue = true
        try {
            repeat(2) {
                val next = coverRequests.entries
                    .filter { it.value.needsLoad && it.value.job == null }
                    .minByOrNull { it.value.priority } ?: return
                val active = coverRequests.values.filter { it.job?.isActive == true }
                if (active.size >= 2) {
                    val worst = active.maxBy { it.priority }
                    val urgentFocus = next.value.priority <= 1 && worst.priority > next.value.priority
                    val nearbyBeforeFar = next.value.priority <= 8 && worst.priority >= 100
                    if (!urgentFocus && !nearbyBeforeFar) return
                    worst.job?.cancel()
                    worst.job = null
                }
                loadCover(next.key, next.value)
            }
        } finally {
            updatingQueue = false
        }
    }

    private fun loadCover(key: String, req: CoverRequest) {
        val requestUri = req.requestUri ?: return
        req.attemptedUri = requestUri
        req.job = work.launch {
            val myJob = currentCoroutineContext().job
            try {
                val loaded: Pair<Bitmap?, FloatArray> = try {
                    imageSlots.withPermit {
                        val square = withContext(Dispatchers.IO) {
                            val raw = loadArtworkBitmap(appContext, Uri.parse(requestUri), req.side, scale = Scale.FILL)
                                ?: return@withContext null
                            try {
                                val minSide = min(raw.width, raw.height)
                                val cropped = if (raw.width == minSide && raw.height == minSide) {
                                    raw
                                } else {
                                    Bitmap.createBitmap(
                                        raw,
                                        (raw.width - minSide) / 2,
                                        (raw.height - minSide) / 2,
                                        minSide,
                                        minSide,
                                    )
                                }
                                // Scale to clean power-of-two texture for GL mipmaps.
                                val target = if (req.side <= 256) 256 else 512
                                if (cropped.width == target && cropped.height == target && cropped.config == Bitmap.Config.ARGB_8888) {
                                    if (cropped === raw) cropped.copy(Bitmap.Config.ARGB_8888, false) else cropped
                                } else {
                                    Bitmap.createScaledBitmap(cropped, target, target, true).also {
                                        if (cropped !== raw && !cropped.isRecycled) cropped.recycle()
                                    }
                                }
                            } finally {
                                if (!raw.isRecycled) raw.recycle()
                            }
                        }
                        if (square != null) {
                            val light = withContext(Dispatchers.Default) {
                                sampleDailyPhotoPaperLight(square)
                            }
                            square to light
                        } else {
                            null to FloatArray(12) { 1f }
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    null to FloatArray(12) { 1f }
                }

                if (!released && coverRequests[key] === req && req.job === myJob) {
                    if (loaded.first == null && req.requestUri != requestUri && req.retries < 1) {
                        req.retries++
                    } else {
                        req.needsLoad = false
                        req.published = true
                        val pixels = DailyPhotoCoverPixels(
                            key = key,
                            identity = req.identity,
                            bitmap = loaded.first,
                            paperLight = loaded.second,
                            revision = ++coverSerial,
                        )
                        readyCovers[key] = pixels
                        if (loaded.first != null) {
                            DailyPhotoCoverMemoryCache.put(ownerKey, pixels)
                        }
                        coverRevision.incrementAndGet()
                        renderThread?.wakeUp()
                    }
                }
            } finally {
                if (req.job === myJob) req.job = null
                scheduleCovers()
            }
        }
    }

    private fun resolvePhotoBufferSize(viewWidth: Int, viewHeight: Int): Pair<Int, Int> {
        val safeW = viewWidth.coerceAtLeast(64)
        val safeH = viewHeight.coerceAtLeast(64)
        val density = resources.displayMetrics.density.coerceAtLeast(1f)
        // Cap GL backing resolution to ~340 DPI (~2.65x density) on 2K/4x displays so 2x MSAA
        // + Compose Backdrop glass finish comfortably inside the 8.33ms 120Hz frame budget.
        val scale = (2.65f / density).coerceIn(0.55f, 1.0f)
        val desiredW = ((safeW * scale).toInt() and 1.inv()).coerceAtLeast(64)
        val desiredH = ((safeH * scale).toInt() and 1.inv()).coerceAtLeast(64)
        return desiredW to desiredH
    }

    private inner class RenderThread(
        private val surface: SurfaceTexture,
        initialWidth: Int,
        initialHeight: Int,
    ) : Thread("SONG-DailyPhoto-GL") {
        @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
        private val gate = Object()
        @Volatile private var stopped = false
        private var ownsSurface = false
        private var finished = false
        @Volatile private var surfaceWidth = initialWidth
        @Volatile private var surfaceHeight = initialHeight
        @Volatile private var bufferResizeAttempts = 0
        @Volatile private var earliestDrawNanos = 0L
        private val eglScratch = IntArray(1)
        private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        private var renderer: DailyPhotoGlRenderer? = null
        private val framePacer = StageFramePacer()
        private val canAwaitDisplayFrame = { !stopped && requestedActive && windowActive }

        fun onSurfaceMayHaveReset() {
            bufferResizeAttempts = 0
        }

        fun wakeAfterSync() {
            // Give HWUI RenderThread ~1.2ms after traversal ends to finish syncFrameState /
            // acquireBuffer so our queueBuffer always transitions SurfaceTexture 0 -> 1.
            earliestDrawNanos = System.nanoTime() + 1_200_000L
            synchronized(gate) { gate.notifyAll() }
            framePacer.wakeUp()
        }

        fun wakeUp() {
            earliestDrawNanos = 0L
            synchronized(gate) { gate.notifyAll() }
            framePacer.wakeUp()
        }

        fun resize(width: Int, height: Int) {
            surfaceWidth = width
            surfaceHeight = height
            bufferResizeAttempts = 0
            sceneRevision.incrementAndGet()
            wakeUp()
        }

        fun stopRendering() {
            stopped = true
            framePacer.close()
            wakeUp()
        }

        fun detachSurface(): Boolean = synchronized(gate) {
            stopped = true
            framePacer.close()
            gate.notifyAll()
            if (finished) true else {
                ownsSurface = true
                false
            }
        }

        override fun run() {
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY) }
            var seenScene = -1L
            var seenCover = -1L
            var wantsContinuous = false
            var initialDeadlineMs = 0L
            var recoveryCount = 0
            try {
                while (!stopped) {
                    synchronized(gate) {
                        while (!stopped && (!windowActive || !requestedActive || latestScene.get() == null)) {
                            framePacer.cancel()
                            gate.wait()
                        }
                    }
                    if (stopped) break

                    if (renderer == null) {
                        val (initW, initH) = resolvePhotoBufferSize(surfaceWidth, surfaceHeight)
                        surface.setDefaultBufferSize(initW, initH)
                        bufferResizeAttempts = 0
                        createEgl()
                        renderer = DailyPhotoGlRenderer(appContext)
                        seenScene = -1L
                        seenCover = -1L
                    }

                    val curSceneRev = sceneRevision.get()
                    val curCoverRev = coverRevision.get()
                    val hasFreshInput = curSceneRev != seenScene || curCoverRev != seenCover

                    if (hasFreshInput) {
                        val waitNs = earliestDrawNanos - System.nanoTime()
                        if (waitNs in 1L..5_000_000L) {
                            synchronized(gate) {
                                if (!stopped && windowActive && requestedActive) {
                                    try {
                                        gate.wait(waitNs / 1_000_000L, (waitNs % 1_000_000L).toInt())
                                    } catch (_: InterruptedException) {
                                    }
                                }
                            }
                            if (stopped || !windowActive || !requestedActive) continue
                        }
                    } else {
                        if (!wantsContinuous) {
                            framePacer.cancel()
                            synchronized(gate) {
                                if (!stopped && windowActive && requestedActive &&
                                    sceneRevision.get() == seenScene && coverRevision.get() == seenCover
                                ) {
                                    gate.wait()
                                }
                            }
                            continue
                        }
                        // Continuous GL-owned idle animation (playing sway / favorite glint / marquee):
                        // pace strictly against Choreographer Vsync and queue just after RenderThread acquires.
                        if (framePacer.awaitFrame(canAwaitDisplayFrame) == null) continue
                        if (stopped || !windowActive || !requestedActive) continue
                        synchronized(gate) {
                            if (!stopped && windowActive && requestedActive &&
                                sceneRevision.get() == seenScene && coverRevision.get() == seenCover
                            ) {
                                try {
                                    gate.wait(1L, 800_000)
                                } catch (_: InterruptedException) {
                                }
                            }
                        }
                        if (stopped || !windowActive || !requestedActive) continue
                    }

                    val scene = latestScene.get() ?: continue
                    val drawnSceneRev = sceneRevision.get()
                    val drawnCoverRev = coverRevision.get()
                    val targetRenderer = renderer ?: continue

                    if (drawnCoverRev != seenCover) {
                        val visibleKeys = scene.items.mapTo(HashSet(scene.items.size)) { it.key }
                        targetRenderer.syncCovers(readyCovers, visibleKeys)
                    }

                    val (desiredW, desiredH) = resolvePhotoBufferSize(surfaceWidth, surfaceHeight)
                    val eglW = queryEglSurfaceDim(EGL14.EGL_WIDTH).takeIf { it > 0 } ?: desiredW
                    val eglH = queryEglSurfaceDim(EGL14.EGL_HEIGHT).takeIf { it > 0 } ?: desiredH
                    val result = targetRenderer.draw(scene, eglW, eglH)
                    lastHitInstances.set(result.hitInstances)
                    wantsContinuous = result.wantsContinuousAnimation
                    seenScene = drawnSceneRev
                    seenCover = drawnCoverRev

                    val swapped = EGL14.eglSwapBuffers(display, eglSurface)
                    if (!swapped) {
                        val err = EGL14.eglGetError()
                        if (err == EGL14.EGL_CONTEXT_LOST && recoveryCount++ < 1) {
                            destroyEgl()
                            continue
                        }
                        check(stopped) { "DailyPhoto eglSwapBuffers failed (EGL $err)" }
                    }
                    if ((eglW != desiredW || eglH != desiredH) && bufferResizeAttempts < 3) {
                        // TextureView may reset SurfaceTexture default size after layer recreation;
                        // reapply scaled buffer cleanly after swap so the next dequeue matches desiredW/H.
                        surface.setDefaultBufferSize(desiredW, desiredH)
                        bufferResizeAttempts++
                    } else if (eglW == desiredW && eglH == desiredH) {
                        bufferResizeAttempts = 0
                    }

                    if (!firstFrameNotified && result.selectedDrawn) {
                        val nowMs = SystemClock.uptimeMillis()
                        if (initialDeadlineMs == 0L) initialDeadlineMs = nowMs + 135L
                        if (result.allVisibleCoversReady || nowMs >= initialDeadlineMs) {
                            firstFrameNotified = true
                            main.post {
                                if (!released) onPresented.invoke()
                            }
                        } else {
                            // Keep checking briefly until visible covers finish decoding or 135ms elapses.
                            wantsContinuous = true
                        }
                    }
                }
            } catch (error: Throwable) {
                if (!stopped && !released) {
                    Log.e("SONG-DailyPhotoGL", "Native Photo Paper GL error", error)
                    main.post {
                        if (!released) onError.invoke("gl_render")
                    }
                }
            } finally {
                framePacer.close()
                destroyEgl()
                synchronized(gate) {
                    finished = true
                    if (ownsSurface) surface.release()
                }
            }
        }

        private fun queryEglSurfaceDim(attribute: Int): Int {
            if (display == EGL14.EGL_NO_DISPLAY || eglSurface == EGL14.EGL_NO_SURFACE) return 0
            return if (EGL14.eglQuerySurface(display, eglSurface, attribute, eglScratch, 0)) eglScratch[0] else 0
        }

        private fun createEgl() {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            check(display != EGL14.EGL_NO_DISPLAY) { "No EGL display" }
            val versions = IntArray(2)
            if (!EGL14.eglInitialize(display, versions, 0, versions, 1)) {
                display = EGL14.EGL_NO_DISPLAY
                error("Unable to initialize EGL")
            }
            val config = chooseEglConfig(display)
                ?: error("No compatible OpenGL ES 2 configuration")
            eglContext = EGL14.eglCreateContext(
                display, config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
            )
            check(eglContext != EGL14.EGL_NO_CONTEXT) { "Unable to create OpenGL ES 2 context" }
            eglSurface = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
            check(eglSurface != EGL14.EGL_NO_SURFACE) { "Unable to create Photo Paper EGL surface" }
            check(EGL14.eglMakeCurrent(display, eglSurface, eglSurface, eglContext)) { "Unable to bind GL context" }
            // Motion frames are already Vsync-paced by Compose, and idle animations by StageFramePacer.
            EGL14.eglSwapInterval(display, 0)
        }

        private fun chooseEglConfig(dpy: EGLDisplay): EGLConfig? {
            // Single-sample RGBA8+D16 paired with analytical edge AA in the fragment shader
            // eliminates tiled MSAA resolve bandwidth so 3 visible cards + holographic foil
            // finish cleanly inside the 8.33ms 120Hz budget alongside Compose Backdrop glass.
            val attrs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_DEPTH_SIZE, 16,
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            return if (EGL14.eglChooseConfig(dpy, attrs, 0, configs, 0, 1, count, 0) && count[0] > 0) {
                configs[0]
            } else {
                null
            }
        }

        private fun destroyEgl() {
            if (display == EGL14.EGL_NO_DISPLAY) return
            runCatching { renderer?.release() }
            renderer = null
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, eglSurface)
            if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, eglContext)
            EGL14.eglReleaseThread()
            EGL14.eglTerminate(display)
            eglSurface = EGL14.EGL_NO_SURFACE
            eglContext = EGL14.EGL_NO_CONTEXT
            display = EGL14.EGL_NO_DISPLAY
        }
    }
}
