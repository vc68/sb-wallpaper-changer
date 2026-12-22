package io.github.vc68.wpchanger.wallpaper

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.service.wallpaper.WallpaperService
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.SurfaceHolder
import io.github.vc68.wpchanger.core.EngineStatus

/**
 * Live wallpaper service. Hosts one [WallpaperController] and one [GlRenderThread] per engine.
 */
class WpChangerService : WallpaperService() {

    override fun onCreateEngine(): Engine = WpEngine()

    inner class WpEngine : Engine(), WallpaperController.Bridge {
        private val HEARTBEAT_MS = 30_000L

        private val appContext: Context = applicationContext
        private val mainHandler = Handler(Looper.getMainLooper())
        private val controller = WallpaperController(appContext, this)
        private val gestureDetector = GestureDetector(appContext, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean = controller.onDoubleTap()
        })

        private var renderThread: GlRenderThread? = null
        private var pendingFrame: Frame? = null
        private var surfaceW = 0
        private var surfaceH = 0
        private var heartbeatStarted = false
        private val heartbeat = object : Runnable {
            override fun run() {
                EngineStatus.heartbeat(appContext)
                mainHandler.postDelayed(this, HEARTBEAT_MS)
            }
        }

        override fun onCreate(holder: SurfaceHolder) {
            super.onCreate(holder)
            setTouchEventsEnabled(true)
            controller.onCreate()
            if (!isPreview()) {
                EngineStatus.setRunning(appContext, true)
                heartbeatStarted = true
                mainHandler.postDelayed(heartbeat, HEARTBEAT_MS)
            }
        }

        override fun onSurfaceCreated(holder: SurfaceHolder) {
            super.onSurfaceCreated(holder)
            renderThread?.quit()
            renderThread = GlRenderThread(holder.surface, controller.use16BitEgl()) { maxTexture ->
                controller.onRendererReady(maxTexture)
            }
            pendingFrame?.let { renderThread?.submitFrame(it) }
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            surfaceW = width
            surfaceH = height
            renderThread?.onSizeChanged(width, height)
            controller.onSurfaceChanged(width, height)
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            controller.onSurfaceDestroyed()
            renderThread?.destroySurface()
            super.onSurfaceDestroyed(holder)
        }

        override fun onVisibilityChanged(visible: Boolean) {
            super.onVisibilityChanged(visible)
            controller.onVisibilityChanged(visible)
        }

        override fun onOffsetsChanged(
            xOffset: Float,
            yOffset: Float,
            xOffsetStep: Float,
            yOffsetStep: Float,
            xPixelOffset: Int,
            yPixelOffset: Int
        ) {
            super.onOffsetsChanged(xOffset, yOffset, xOffsetStep, yOffsetStep, xPixelOffset, yPixelOffset)
            controller.onOffsetsChanged(xOffset)
        }

        override fun onTouchEvent(event: MotionEvent) {
            gestureDetector.onTouchEvent(event)
        }

        override fun onDestroy() {
            if (heartbeatStarted) {
                heartbeatStarted = false
                mainHandler.removeCallbacks(heartbeat)
                EngineStatus.setRunning(appContext, false)
            }
            controller.onDestroy()
            renderThread?.quit()
            renderThread = null
            pendingFrame = null
            super.onDestroy()
        }

        // ---- WallpaperController.Bridge --------------------------------

        override fun submitFrame(frame: Frame) {
            pendingFrame = frame
            renderThread?.submitFrame(frame)
        }

        override fun isEngineVisible(): Boolean = isVisible()

        override fun isPreviewMode(): Boolean = isPreview()

        override fun postMain(runnable: Runnable) {
            mainHandler.post(runnable)
        }
    }
}
