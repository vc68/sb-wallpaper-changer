package io.github.vc68.wpchanger.wallpaper

import android.graphics.Bitmap
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import android.os.Message
import android.view.Surface
import io.github.vc68.wpchanger.core.Interpolation
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLContext
import javax.microedition.khronos.egl.EGLDisplay
import javax.microedition.khronos.egl.EGLSurface
import javax.microedition.khronos.egl.EGL10

/**
 * Dedicated GLES 2.0 render thread for the wallpaper surface.
 *
 * Compared with the original GLWallpaperService based renderer this implementation:
 *  - uploads a texture only when the bitmap instance actually changes;
 *  - draws with a tiny shader instead of fixed-function GLES 1.x state changes;
 *  - recycles nothing that the controller may still reference (no System.gc() calls);
 *  - computes all geometry on the render thread from an immutable [Frame].
 */
class GlRenderThread(
    private val surface: Surface,
    private val use16Bit: Boolean,
    private val onReady: (maxTextureSize: Int) -> Unit
) {
    private val thread = HandlerThread("wpc-render").apply { start() }
    private val handler = Handler(thread.looper) { msg -> handleMessage(msg); true }

    // Render-thread-only state
    private var egl: EGL10? = null
    private var display: EGLDisplay? = null
    private var context: EGLContext? = null
    private var eglSurface: EGLSurface? = null
    private var program = 0
    private var aPosLoc = 0
    private var aTexLoc = 0
    private var uAlphaLoc = 0
    private var uTexLoc = 0
    private var textureId = 0
    private var uploadedBitmap: Bitmap? = null
    private var texW = 0
    private var texH = 0
    private var surfaceW = 0
    private var surfaceH = 0
    private var lastFrame: Frame? = null
    private var surfaceCreated = false

    private val posBuffer: FloatBuffer = ByteBuffer.allocateDirect(4 * 2 * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val texBuffer: FloatBuffer = ByteBuffer.allocateDirect(4 * 2 * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer()

    init {
        handler.sendEmptyMessage(MSG_SURFACE_CREATE)
    }

    fun submitFrame(frame: Frame) {
        handler.obtainMessage(MSG_FRAME, frame).sendToTarget()
    }

    fun onSizeChanged(width: Int, height: Int) {
        handler.obtainMessage(MSG_SIZE, width, height).sendToTarget()
    }

    fun destroySurface() {
        handler.sendEmptyMessage(MSG_SURFACE_DESTROY)
    }

    fun quit() {
        handler.sendEmptyMessage(MSG_QUIT)
    }

    private fun handleMessage(msg: Message) {
        when (msg.what) {
            MSG_SURFACE_CREATE -> {
                if (initEgl()) {
                    surfaceCreated = true
                    drawFrame()
                }
            }
            MSG_SIZE -> {
                surfaceW = msg.arg1
                surfaceH = msg.arg2
                drawFrame()
            }
            MSG_FRAME -> {
                lastFrame = msg.obj as Frame
                drawFrame()
            }
            MSG_SURFACE_DESTROY -> {
                surfaceCreated = false
                releaseEgl()
            }
            MSG_QUIT -> {
                releaseEgl()
                thread.quitSafely()
            }
        }
    }

    private fun initEgl(): Boolean {
        // EGL10 is not thread-safe; obtain the instance from EGLContext.getEGL().
        val e = EGLContext.getEGL() as EGL10
        this.egl = e
        val d = e.eglGetDisplay(EGL10.EGL_DEFAULT_DISPLAY)
        display = d
        val version = IntArray(2)
        if (!e.eglInitialize(d, version)) return false

        val configAttribs = if (use16Bit) {
            intArrayOf(
                EGL10.EGL_RED_SIZE, 5,
                EGL10.EGL_GREEN_SIZE, 6,
                EGL10.EGL_BLUE_SIZE, 5,
                EGL10.EGL_ALPHA_SIZE, 0,
                EGL10.EGL_DEPTH_SIZE, 0,
                EGL10.EGL_STENCIL_SIZE, 0,
                EGL10.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
                EGL10.EGL_SURFACE_TYPE, EGL10.EGL_WINDOW_BIT,
                EGL10.EGL_NONE
            )
        } else {
            intArrayOf(
                EGL10.EGL_RED_SIZE, 8,
                EGL10.EGL_GREEN_SIZE, 8,
                EGL10.EGL_BLUE_SIZE, 8,
                EGL10.EGL_ALPHA_SIZE, 0,
                EGL10.EGL_DEPTH_SIZE, 0,
                EGL10.EGL_STENCIL_SIZE, 0,
                EGL10.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
                EGL10.EGL_SURFACE_TYPE, EGL10.EGL_WINDOW_BIT,
                EGL10.EGL_NONE
            )
        }
        var config: EGLConfig? = null
        val numConfig = IntArray(1)
        val configs = arrayOfNulls<EGLConfig>(1)
        if (e.eglChooseConfig(d, configAttribs, configs, 1, numConfig) && numConfig[0] > 0) {
            config = configs[0]
        }
        if (config == null) {
            // Fall back to the most permissive config.
            val fallback = intArrayOf(
                EGL10.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
                EGL10.EGL_SURFACE_TYPE, EGL10.EGL_WINDOW_BIT,
                EGL10.EGL_NONE
            )
            val arr = arrayOfNulls<EGLConfig>(1)
            if (!e.eglChooseConfig(d, fallback, arr, 1, numConfig) || numConfig[0] <= 0) return false
            config = arr[0]
        }
        val ctx = e.eglCreateContext(
            d, config, EGL10.EGL_NO_CONTEXT,
            intArrayOf(EGL_CONTEXT_CLIENT_VERSION, 2, EGL10.EGL_NONE)
        )
        if (ctx == null || ctx == EGL10.EGL_NO_CONTEXT) return false
        context = ctx
        val s = try {
            e.eglCreateWindowSurface(d, config, surface, intArrayOf(EGL10.EGL_NONE))
        } catch (_: Throwable) {
            null
        }
        if (s == null || s == EGL10.EGL_NO_SURFACE) return false
        eglSurface = s
        if (!e.eglMakeCurrent(d, s, s, ctx)) return false

        if (!createProgram()) return false

        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glDisable(GLES20.GL_DITHER)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        val maxTex = IntArray(1)
        GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, maxTex, 0)
        val maxTexture = if (maxTex[0] > 0) maxTex[0] else 4096
        handler.post { onReady(maxTexture) }
        return true
    }

    private fun createProgram(): Boolean {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        if (vs == 0 || fs == 0) return false
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, vs)
        GLES20.glAttachShader(p, fs)
        GLES20.glLinkProgram(p)
        val linked = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, linked, 0)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        if (linked[0] == 0) {
            GLES20.glDeleteProgram(p)
            return false
        }
        program = p
        aPosLoc = GLES20.glGetAttribLocation(p, "aPos")
        aTexLoc = GLES20.glGetAttribLocation(p, "aTex")
        uAlphaLoc = GLES20.glGetUniformLocation(p, "uAlpha")
        uTexLoc = GLES20.glGetUniformLocation(p, "uTex")
        return true
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            GLES20.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    private fun drawFrame() {
        if (!surfaceCreated || surfaceW <= 0 || surfaceH <= 0) return
        val e = egl ?: return
        val d = display ?: return
        val s = eglSurface ?: return
        if (s == EGL10.EGL_NO_SURFACE) return
        val frame = lastFrame
        GLES20.glViewport(0, 0, surfaceW, surfaceH)
        val bg = frame?.backgroundColor ?: 0xFF000000.toInt()
        GLES20.glClearColor(
            ((bg shr 16) and 0xFF) / 255f,
            ((bg shr 8) and 0xFF) / 255f,
            (bg and 0xFF) / 255f,
            1f
        )
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        val bitmap = frame?.bitmap
        if (frame != null && bitmap != null && !bitmap.isRecycled && program != 0) {
            if (bitmap !== uploadedBitmap) {
                uploadTexture(bitmap, frame.interpolation)
                uploadedBitmap = bitmap
                texW = bitmap.width
                texH = bitmap.height
            }
            if (textureId != 0 && texW > 0 && texH > 0) {
                drawTexturedQuad(frame)
            }
        }
        e.eglSwapBuffers(d, s)
    }

    private fun uploadTexture(bitmap: Bitmap, interpolation: Interpolation) {
        if (textureId == 0) {
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            textureId = ids[0]
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        val filter = when (interpolation) {
            Interpolation.NEAREST -> GLES20.GL_NEAREST
            Interpolation.AUTO -> if (bitmap.width < surfaceW / 2 && bitmap.height < surfaceH / 2) GLES20.GL_NEAREST else GLES20.GL_LINEAR
            Interpolation.LINEAR -> GLES20.GL_LINEAR
        }
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, filter)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, filter)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
    }

    private fun drawTexturedQuad(frame: Frame) {
        val vw = surfaceW.toFloat()
        val vh = surfaceH.toFloat()
        val bw = texW.toFloat()
        val bh = texH.toFloat()
        val scaleX = bw / vw
        val scaleY = bh / vh

        var left: Float
        var right: Float
        var uL: Float
        var uR: Float
        if (scaleX <= 1f) {
            left = -scaleX
            right = scaleX
            uL = 0f
            uR = 1f
        } else {
            left = -1f
            right = 1f
            val visible = 1f / scaleX
            uL = if (frame.fixed) (1f - visible) / 2f else frame.offset.coerceIn(0f, 1f) * (1f - visible)
            uR = uL + visible
        }

        var bottom: Float
        var top: Float
        var vTop: Float
        var vBottom: Float
        if (scaleY <= 1f) {
            bottom = -scaleY
            top = scaleY
            vTop = 0f
            vBottom = 1f
            val sb = frame.statusBarHeight / vh
            val nav = frame.navBarHeight / vh
            if (frame.excludeStatusBar) {
                top -= sb
                bottom -= sb
            }
            if (frame.excludeNavBar) {
                top += nav
                bottom += nav
            }
        } else {
            bottom = -1f
            top = 1f
            val visible = 1f / scaleY
            vTop = (1f - visible) / 2f
            vBottom = vTop + visible
        }

        // Triangle strip: bottom-left, bottom-right, top-left, top-right
        posBuffer.position(0)
        posBuffer.put(left).put(bottom)
        posBuffer.put(right).put(bottom)
        posBuffer.put(left).put(top)
        posBuffer.put(right).put(top)
        posBuffer.position(0)

        texBuffer.position(0)
        texBuffer.put(uL).put(vBottom)
        texBuffer.put(uR).put(vBottom)
        texBuffer.put(uL).put(vTop)
        texBuffer.put(uR).put(vTop)
        texBuffer.position(0)

        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        GLES20.glUniform1i(uTexLoc, 0)
        GLES20.glUniform1f(uAlphaLoc, frame.alpha.coerceIn(0f, 1f))

        GLES20.glEnableVertexAttribArray(aPosLoc)
        GLES20.glVertexAttribPointer(aPosLoc, 2, GLES20.GL_FLOAT, false, 0, posBuffer)
        GLES20.glEnableVertexAttribArray(aTexLoc)
        GLES20.glVertexAttribPointer(aTexLoc, 2, GLES20.GL_FLOAT, false, 0, texBuffer)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPosLoc)
        GLES20.glDisableVertexAttribArray(aTexLoc)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
    }

    private fun releaseEgl() {
        val e = egl
        val d = display
        if (e != null && d != null) {
            if (textureId != 0) {
                try {
                    GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
                } catch (_: Throwable) {
                }
                textureId = 0
            }
            if (program != 0) {
                try {
                    GLES20.glDeleteProgram(program)
                } catch (_: Throwable) {
                }
                program = 0
            }
            try {
                e.eglMakeCurrent(d, EGL10.EGL_NO_SURFACE, EGL10.EGL_NO_SURFACE, EGL10.EGL_NO_CONTEXT)
            } catch (_: Throwable) {
            }
            val s = eglSurface
            if (s != null && s != EGL10.EGL_NO_SURFACE) {
                try {
                    e.eglDestroySurface(d, s)
                } catch (_: Throwable) {
                }
            }
            val c = context
            if (c != null && c != EGL10.EGL_NO_CONTEXT) {
                try {
                    e.eglDestroyContext(d, c)
                } catch (_: Throwable) {
                }
            }
        }
        eglSurface = null
        context = null
        uploadedBitmap = null
        egl = null
        display = null
    }

    companion object {
        private const val MSG_SURFACE_CREATE = 1
        private const val MSG_SIZE = 2
        private const val MSG_FRAME = 3
        private const val MSG_SURFACE_DESTROY = 4
        private const val MSG_QUIT = 5
        private const val EGL_OPENGL_ES2_BIT = 4
        private const val EGL_CONTEXT_CLIENT_VERSION = 0x3098

        private const val VERTEX_SHADER = """
            attribute vec2 aPos;
            attribute vec2 aTex;
            varying vec2 vTex;
            void main() {
                gl_Position = vec4(aPos, 0.0, 1.0);
                vTex = aTex;
            }
        """
        private const val FRAGMENT_SHADER = """
            precision mediump float;
            varying vec2 vTex;
            uniform sampler2D uTex;
            uniform float uAlpha;
            void main() {
                vec4 c = texture2D(uTex, vTex);
                gl_FragColor = vec4(c.rgb, c.a * uAlpha);
            }
        """
    }
}
