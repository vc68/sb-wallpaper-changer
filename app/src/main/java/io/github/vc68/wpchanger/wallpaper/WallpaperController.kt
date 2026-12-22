package io.github.vc68.wpchanger.wallpaper

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat
import io.github.vc68.wpchanger.R
import io.github.vc68.wpchanger.core.CategoryState
import io.github.vc68.wpchanger.core.Effect
import io.github.vc68.wpchanger.core.ImageDecoder
import io.github.vc68.wpchanger.core.ImageItem
import io.github.vc68.wpchanger.core.ImageRepository
import io.github.vc68.wpchanger.core.Order
import io.github.vc68.wpchanger.core.Settings
import io.github.vc68.wpchanger.core.SettingsCategory
import io.github.vc68.wpchanger.core.SettingsStore
import io.github.vc68.wpchanger.core.StateStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.Random

/**
 * State machine of the live wallpaper.
 *
 * Home / lock screen switching no longer relies on the wallpaper surface being recreated.
 * On Android 13+ the surface stays alive while the keyguard is shown, so the controller
 * evaluates the keyguard state on every relevant event (surface change, visibility change,
 * screen on/off, user present) and swaps the displayed bitmap accordingly.
 */
class WallpaperController(
    private val context: Context,
    private val bridge: Bridge
) {
    interface Bridge {
        fun submitFrame(frame: Frame)
        fun isEngineVisible(): Boolean
        fun isPreviewMode(): Boolean
        fun postMain(runnable: Runnable)
    }

    private enum class Reason { INIT, LOCK_STATE, ROTATION, SETTINGS, COMMAND }

    private val store = SettingsStore(context)
    private val stateStore = StateStore(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val random = Random()

    private var settings: Settings = store.load()
    private val imageLists = HashMap<SettingsCategory, List<ImageItem>>()

    private var currentCategory: SettingsCategory? = null
    private var currentBitmap: Bitmap? = null
    private var pendingBitmap: Bitmap? = null
    private var currentImageUri: String? = null
    private var transitionAnim: ValueAnimator? = null
    private var loadJob: Job? = null
    private var loadGeneration = 0
    private var maxTextureSize = 4096

    private var surfaceW = 0
    private var surfaceH = 0
    private var surfaceReady = false
    private var visible = false
    private var preview = false
    private var locked = false
    private var lastOffset = 0.5f
    private var graceUntil = 0L

    private var timerRunning = false
    private var created = false
    private var settingsRefreshScheduled = false

    // ---- lifecycle ------------------------------------------------------

    fun onCreate() {
        if (created) return
        created = true
        locked = isLockedNow()
        store.watchedPrefs().forEach { it.registerOnSharedPreferenceChangeListener(prefListener) }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(ACTION_CHANGE_WALLPAPER)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun onDestroy() {
        created = false
        stopTimer()
        loadJob?.cancel()
        cancelTransition()
        scope.cancel()
        store.watchedPrefs().forEach { it.unregisterOnSharedPreferenceChangeListener(prefListener) }
        try {
            context.unregisterReceiver(receiver)
        } catch (_: Throwable) {
        }
        mainHandler.removeCallbacksAndMessages(null)
        currentBitmap = null
        pendingBitmap = null
        imageLists.clear()
    }

    /** 16 bit EGL config is chosen when the engine/surface is created. */
    fun use16BitEgl(): Boolean = settings.use16BitColor || preview

    fun onRendererReady(maxTexture: Int) {
        mainHandler.post {
            maxTextureSize = maxTexture
            if (surfaceReady && currentCategory == null) evaluate(Reason.INIT, forceReload = true)
        }
    }

    fun onSurfaceChanged(width: Int, height: Int) {
        if (surfaceReady && surfaceW == width && surfaceH == height && currentCategory != null) {
            submitFrame()
            return
        }
        val hadSurface = surfaceReady && surfaceW > 0
        val wasPortrait = surfaceH > surfaceW
        surfaceW = width
        surfaceH = height
        surfaceReady = width > 0 && height > 0
        preview = bridge.isPreviewMode()
        val nowPortrait = height > width
        val rotated = hadSurface && wasPortrait != nowPortrait
        evaluate(if (rotated) Reason.ROTATION else Reason.INIT, forceReload = true)
    }

    fun onSurfaceDestroyed() {
        surfaceReady = false
        loadJob?.cancel()
    }

    fun onVisibilityChanged(isVisible: Boolean) {
        visible = isVisible
        if (isVisible) {
            graceUntil = System.currentTimeMillis() + GRACE_MS
            evaluate(Reason.LOCK_STATE, forceReload = false)
            mainHandler.removeCallbacks(recheckRunnable)
            mainHandler.postDelayed(recheckRunnable, 350)
            if (settings.triggerTimer) startTimer()
        } else {
            stopTimer()
            mainHandler.removeCallbacks(recheckRunnable)
        }
    }

    fun onOffsetsChanged(offset: Float) {
        lastOffset = offset
        if (surfaceReady && currentCategory != null && transitionAnim == null && !locked) {
            submitFrame()
        }
    }

    fun onDoubleTap(): Boolean {
        if (!settings.triggerDoubleTap) return false
        val cat = currentCategory ?: return false
        if (!settings.category(cat).changerEnabled) return false
        advanceCurrent(animate = true)
        return true
    }

    // ---- events ---------------------------------------------------------

    private val recheckRunnable = Runnable {
        if (visible && created) evaluate(Reason.LOCK_STATE, forceReload = false)
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_ON -> {
                    graceUntil = System.currentTimeMillis() + GRACE_MS
                    evaluate(Reason.LOCK_STATE, forceReload = false)
                    mainHandler.removeCallbacks(recheckRunnable)
                    mainHandler.postDelayed(recheckRunnable, 350)
                }
                Intent.ACTION_USER_PRESENT -> {
                    graceUntil = System.currentTimeMillis() + GRACE_MS
                    evaluate(Reason.LOCK_STATE, forceReload = false)
                }
                Intent.ACTION_SCREEN_OFF -> {
                    stopTimer()
                }
                ACTION_CHANGE_WALLPAPER -> {
                    advanceCurrent(animate = true)
                }
            }
        }
    }

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        scheduleSettingsRefresh()
    }

    private fun scheduleSettingsRefresh() {
        if (settingsRefreshScheduled) return
        settingsRefreshScheduled = true
        mainHandler.post {
            settingsRefreshScheduled = false
            onSettingsChanged()
        }
    }

    private fun onSettingsChanged() {
        val old = settings
        val new = store.load()
        settings = new
        // Only settings that affect decoded pixels force a re-decode. Cheap changes
        // (border / overlay color, fixed flag, filters ...) are applied on the next frame.
        var needReload = old.useLowRes != new.useLowRes ||
            old.use16BitColor != new.use16BitColor ||
            old.reduceMaxTextureSize != new.reduceMaxTextureSize
        for (cat in SettingsCategory.entries) {
            val a = old.category(cat)
            val b = new.category(cat)
            if (a.multiSources != b.multiSources) {
                imageLists.remove(cat)
                ImageRepository.invalidateCache(context, cat)
                needReload = true
            }
            if (a.changerEnabled != b.changerEnabled) {
                imageLists.remove(cat)
                needReload = true
            }
            if (a.resizeMethod != b.resizeMethod || a.singleSourceUri != b.singleSourceUri ||
                a.singleName != b.singleName || a.singleOrientation != b.singleOrientation
            ) {
                needReload = true
            }
        }
        if (old.includeSubDirectories != new.includeSubDirectories) {
            imageLists.clear()
            ImageRepository.invalidateCache(context)
            needReload = true
        }
        if (!created) return
        if (new.triggerTimer) {
            if (visible) startTimer()
        } else {
            stopTimer()
        }
        if (currentCategory != null) {
            evaluate(Reason.SETTINGS, forceReload = needReload)
        }
    }

    // ---- state machine --------------------------------------------------

    private fun evaluate(reason: Reason, forceReload: Boolean) {
        if (!surfaceReady || surfaceW <= 0 || surfaceH <= 0) return
        val lockedNow = if (preview) false else isLockedNow()
        val portrait = surfaceH > surfaceW
        val newCat = resolveCategory(lockedNow, portrait)
        val oldCat = currentCategory
        val wasLocked = locked
        locked = lockedNow
        Log.d(TAG, "evaluate reason=$reason forceReload=$forceReload locked=$lockedNow(was $wasLocked) portrait=$portrait cat=$newCat(was $oldCat)")

        if (oldCat == null) {
            currentCategory = newCat
            loadCategory(newCat, animate = false)
            return
        }

        var needReload = forceReload
        var animate = false

        if (lockedNow != wasLocked) {
            if (lockedNow && settings.triggerLock) {
                if (advanceIndex(newCat)) needReload = true
            } else if (!lockedNow && settings.triggerLock && newCat != oldCat) {
                if (advanceIndex(newCat)) needReload = true
            }
        } else if (reason == Reason.ROTATION && settings.triggerRotation) {
            if (advanceIndex(newCat)) needReload = true
        }
        if (reason == Reason.ROTATION) needReload = true

        if (newCat != oldCat) {
            currentCategory = newCat
            needReload = true
            if (!lockedNow && wasLocked && settings.effectOnUnlock && settings.effect != Effect.NONE) {
                animate = true
            }
        }
        if (needReload) loadCategory(newCat, animate) else submitFrame()
    }

    private fun resolveCategory(lockedNow: Boolean, portrait: Boolean): SettingsCategory {
        if (lockedNow) {
            if (!portrait && settings.isCategoryEnabled(SettingsCategory.LOCK_LANDSCAPE)) {
                return SettingsCategory.LOCK_LANDSCAPE
            }
            if (settings.isCategoryEnabled(SettingsCategory.LOCK_PORTRAIT)) {
                return SettingsCategory.LOCK_PORTRAIT
            }
        }
        if (!portrait && settings.isCategoryEnabled(SettingsCategory.LANDSCAPE)) {
            return SettingsCategory.LANDSCAPE
        }
        return SettingsCategory.PORTRAIT
    }

    private fun isLockedNow(): Boolean {
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return false
        return try {
            km.isKeyguardLocked || km.isDeviceLocked
        } catch (_: Throwable) {
            false
        }
    }

    // ---- image loading --------------------------------------------------

    private fun loadCategory(cat: SettingsCategory, animate: Boolean) {
        Log.d(TAG, "loadCategory cat=$cat animate=$animate")
        val gen = ++loadGeneration
        loadJob?.cancel()
        cancelTransition()
        val cs = settings.category(cat)
        if (cs.changerEnabled) {
            val cached = imageLists[cat]
            if (cached == null) {
                loadJob = scope.launch {
                    val resolved = ImageRepository.resolve(context, cat, cs, settings.includeSubDirectories)
                    val ordered = if (settings.order == Order.SHUFFLE) {
                        shuffled(resolved, stateStore.read(cat).randomSeed)
                    } else resolved
                    imageLists[cat] = ordered
                    if (gen != loadGeneration || currentCategory != cat) return@launch
                    showFromList(cat, ordered, animate, gen)
                }
            } else {
                showFromList(cat, cached, animate, gen)
            }
            return
        }
        val file = ImageRepository.singleFile(context, cat)
        if (!cs.hasSingleImage || !file.exists()) {
            val err = if (cs.hasSingleImage) {
                ImageDecoder.ErrorKind(
                    context.getString(R.string.err_image_missing_title),
                    context.getString(R.string.err_image_missing_detail, cs.singleName ?: file.name)
                )
            } else {
                ImageDecoder.ErrorKind(
                    context.getString(R.string.err_not_selected_title),
                    context.getString(R.string.err_not_selected_detail)
                )
            }
            loadErrorBitmap(err, gen, animate)
            return
        }
        decodeAndApply(Uri.fromFile(file), gen, animate, null, cs)
    }

    private fun showFromList(cat: SettingsCategory, list: List<ImageItem>, animate: Boolean, gen: Int) {
        if (list.isEmpty()) {
            loadErrorBitmap(
                ImageDecoder.ErrorKind(
                    context.getString(R.string.err_no_files_title),
                    context.getString(R.string.err_no_files_detail)
                ),
                gen, animate
            )
            return
        }
        val st = stateStore.read(cat)
        val idx = if (st.imageIndex in list.indices) st.imageIndex else 0
        if (idx != st.imageIndex) stateStore.write(cat, st.copy(imageIndex = idx))
        val item = list[idx]
        decodeAndApply(Uri.parse(item.uri), gen, animate, item, settings.category(cat))
    }

    private fun decodeAndApply(
        uri: Uri,
        gen: Int,
        animate: Boolean,
        item: ImageItem?,
        cs: io.github.vc68.wpchanger.core.CategorySettings
    ) {
        val use16 = settings.use16BitColor || preview
        val lowRes = settings.useLowRes || preview
        val tw = if (lowRes) maxOf(1, surfaceW / 2) else surfaceW
        val th = if (lowRes) maxOf(1, surfaceH / 2) else surfaceH
        val maxTex = maxTextureSize
        loadJob = scope.launch {
            val result: Bitmap? = withContext(Dispatchers.IO) {
                try {
                    ImageDecoder.decode(context, uri, tw, th, cs.resizeMethod, use16, maxTex)
                } catch (_: Throwable) {
                    null
                }
            }
            if (gen != loadGeneration) return@launch
            if (result != null) {
                applyBitmap(result, animate, uri.toString(), item)
            } else {
                val name = item?.name ?: uri.lastPathSegment ?: uri.toString()
                loadErrorBitmap(
                    ImageDecoder.ErrorKind(
                        context.getString(R.string.err_decode_title),
                        context.getString(R.string.err_decode_detail, name)
                    ),
                    gen, animate
                )
            }
        }
    }

    private fun loadErrorBitmap(err: ImageDecoder.ErrorKind, gen: Int, animate: Boolean) {
        val w = if (surfaceW > 0) minOf(surfaceW, 1280) else 640
        val h = if (surfaceH > 0) minOf(surfaceH, 1280) else 640
        loadJob = scope.launch {
            val bmp = withContext(Dispatchers.IO) {
                ImageDecoder.createErrorBitmap(context, w, h, err)
            }
            if (gen != loadGeneration) return@launch
            applyBitmap(bmp, animate, null, null)
        }
    }

    private fun applyBitmap(bmp: Bitmap, animate: Boolean, uri: String?, item: ImageItem?) {
        Log.d(TAG, "applyBitmap cat=$currentCategory uri=$uri size=${bmp.width}x${bmp.height} animate=$animate")
        currentImageUri = uri
        val cat = currentCategory
        if (item != null && cat != null && !preview) {
            val st = stateStore.read(cat)
            if (st.latestImage != item.uri) {
                stateStore.write(
                    cat,
                    st.copy(
                        previousImage = st.latestImage,
                        previousName = st.latestName,
                        latestImage = item.uri,
                        latestName = item.name
                    )
                )
            }
        }
        val old = currentBitmap
        if (animate && old != null && settings.effect != Effect.NONE && !preview) {
            startTransition(old, bmp)
        } else {
            cancelTransition()
            currentBitmap = bmp
            pendingBitmap = null
            submitFrame()
        }
    }

    // ---- transitions ----------------------------------------------------

    private fun startTransition(old: Bitmap, new: Bitmap) {
        val effect = settings.effect
        val bg = if (effect.isFadeBlack) Color.BLACK else normalBackgroundColor()
        val duration = if (effect.fast) 420L else 900L
        cancelTransition()
        pendingBitmap = new
        val anim = ValueAnimator.ofFloat(0f, 1f)
        anim.duration = duration
        anim.interpolator = LinearInterpolator()
        anim.addUpdateListener { va ->
            val f = va.animatedValue as Float
            if (f < 0.5f) {
                submitFrame(bitmapOverride = old, alphaOverride = 1f - f * 2f, bgOverride = bg)
            } else {
                submitFrame(bitmapOverride = new, alphaOverride = (f - 0.5f) * 2f, bgOverride = bg)
            }
        }
        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (transitionAnim === anim) {
                    transitionAnim = null
                    currentBitmap = new
                    pendingBitmap = null
                    submitFrame()
                }
            }
        })
        transitionAnim = anim
        anim.start()
    }

    private fun cancelTransition() {
        val anim = transitionAnim ?: return
        transitionAnim = null
        anim.cancel()
    }

    // ---- rotation / advancing -------------------------------------------

    private fun advanceCurrent(animate: Boolean) {
        val cat = currentCategory ?: return
        if (!settings.category(cat).changerEnabled) return
        if (advanceIndex(cat)) {
            loadCategory(cat, animate)
        }
    }

    private fun advanceIndex(cat: SettingsCategory): Boolean {
        val cs = settings.category(cat)
        if (!cs.changerEnabled) return false
        val list = imageLists[cat] ?: return false
        if (list.isEmpty()) return false
        val st = stateStore.read(cat)
        var idx = st.imageIndex
        var seed = st.randomSeed
        when (settings.order) {
            Order.NORMAL -> idx = (idx + 1) % list.size
            Order.SHUFFLE -> {
                idx++
                if (idx >= list.size) {
                    idx = 0
                    seed = random.nextLong()
                    imageLists[cat] = shuffled(list, seed)
                }
            }
            Order.RANDOM -> {
                idx = if (list.size > 1) {
                    var n = idx
                    while (n == idx) n = random.nextInt(list.size)
                    n
                } else 0
            }
        }
        stateStore.write(cat, st.copy(imageIndex = idx, randomSeed = seed, lastChangedTimestamp = System.currentTimeMillis()))
        Log.d(TAG, "advanceIndex cat=$cat -> $idx / ${list.size}")
        return true
    }

    private fun shuffled(list: List<ImageItem>, seed: Long): List<ImageItem> {
        val copy = ArrayList(list)
        copy.sortWith(ImageRepository.NAME_ORDER)
        Collections.shuffle(copy, Random(seed))
        return copy
    }

    // ---- timer ----------------------------------------------------------

    private val timerTick = object : Runnable {
        override fun run() {
            if (!timerRunning) return
            tickTimer()
            mainHandler.postDelayed(this, 1000L)
        }
    }

    private fun startTimer() {
        if (timerRunning) return
        timerRunning = true
        mainHandler.postDelayed(timerTick, 1000L)
    }

    private fun stopTimer() {
        timerRunning = false
        mainHandler.removeCallbacks(timerTick)
    }

    private fun tickTimer() {
        if (!visible || !created || transitionAnim != null) return
        if (!settings.triggerTimer) return
        val cat = currentCategory ?: return
        val cs = settings.category(cat)
        if (!cs.changerEnabled) return
        val now = System.currentTimeMillis()
        if (now < graceUntil) return
        val st = stateStore.read(cat)
        if (st.lastChangedTimestamp == 0L) {
            stateStore.write(cat, st.copy(lastChangedTimestamp = now))
            return
        }
        val intervalMs = settings.intervalSeconds * 1000L
        if (now < st.lastChangedTimestamp || now - st.lastChangedTimestamp >= intervalMs) {
            advanceCurrent(animate = true)
        }
    }

    // ---- frame submission -----------------------------------------------

    private fun normalBackgroundColor(): Int {
        val cs = settings.category(currentCategory ?: SettingsCategory.PORTRAIT)
        val border = cs.borderColor or 0xFF000000.toInt()
        if (!cs.overlayEnabled) return border
        val ov = cs.overlayColor
        val a = ((ov ushr 24) and 0xFF) / 255f
        if (a <= 0f) return border
        fun mix(shift: Int): Int {
            val b = (border ushr shift) and 0xFF
            val o = (ov ushr shift) and 0xFF
            return (b * (1f - a) + o * a).toInt().coerceIn(0, 255)
        }
        return Color.rgb(mix(16), mix(8), mix(0))
    }

    private fun submitFrame(
        bitmapOverride: Bitmap? = null,
        alphaOverride: Float = 1f,
        bgOverride: Int? = null
    ) {
        if (!surfaceReady) return
        val cs = settings.category(currentCategory ?: SettingsCategory.PORTRAIT)
        val portrait = surfaceH > surfaceW
        val frame = Frame(
            bitmap = bitmapOverride ?: currentBitmap,
            alpha = alphaOverride,
            backgroundColor = bgOverride ?: normalBackgroundColor(),
            offset = if (locked || preview) 0.5f else lastOffset,
            fixed = cs.imageFixed,
            excludeStatusBar = settings.excludeStatusBar,
            excludeNavBar = settings.excludeNavBar,
            interpolation = settings.interpolation,
            statusBarHeight = statusBarHeight(),
            navBarHeight = navBarHeight(portrait)
        )
        bridge.submitFrame(frame)
    }

    private fun statusBarHeight(): Int {
        val res = context.resources
        val id = res.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) res.getDimensionPixelSize(id) else 0
    }

    private fun navBarHeight(portrait: Boolean): Int {
        val res = context.resources
        var id = if (!portrait) res.getIdentifier("navigation_bar_height_landscape", "dimen", "android") else 0
        if (id == 0) id = res.getIdentifier("navigation_bar_height", "dimen", "android")
        return if (id > 0) res.getDimensionPixelSize(id) else 0
    }

    companion object {
        const val ACTION_CHANGE_WALLPAPER = "io.github.vc68.wpchanger.action.CHANGE_WALLPAPER"
        private const val TAG = "WpcController"
        private const val GRACE_MS = 1500L
    }
}
