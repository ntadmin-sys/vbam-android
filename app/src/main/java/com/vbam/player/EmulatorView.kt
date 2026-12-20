package com.vbam.player

import android.content.Context
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * 画面输出：EGL + GLES3 纹理直传。一帧就是一次 glTexSubImage2D + 一个四边形。
 *
 * 缩放由顶点着色器的 uScale 完成：
 *  - FIT：按画面比例塞进 surface，四周留黑边（不变形）
 *  - INTEGER：像素点对点，整数倍放大
 *  - STRETCH：铺满（会变形，仅作可选项）
 */
class EmulatorView(context: Context, private val session: Session) :
    GLSurfaceView(context) {

    private val renderer = FrameRenderer(session)

    var scaleMode: ScaleMode = ScaleMode.FIT
        set(value) {
            field = value
            queueEvent { renderer.scaleMode = value }
        }

    var lcdFilter: Boolean = false
        set(value) {
            field = value
            queueEvent { renderer.lcdFilter = value }
        }

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 8, 0, 0)
        preserveEGLContextOnPause = true
        setRenderer(renderer)
        renderMode = RENDERMODE_CONTINUOUSLY
    }

    override fun onPause() {
        super.onPause()
        NativeCore.nativePause(session.handle)
    }

    override fun onResume() {
        super.onResume()
        NativeCore.nativeResume(session.handle, 48000)
    }

    private inner class FrameRenderer(private val s: Session) : Renderer {
        private var program = 0
        private var texture = 0
        private var vbo = 0
        private var uScale = 0
        private var uLcd = 0
        private var uTex = 0

        private var surfaceW = 1
        private var surfaceH = 1
        private var drawnSeq = -1L

        var scaleMode: ScaleMode = ScaleMode.FIT
        var lcdFilter = false

        private val pixelBuffer: ByteBuffer =
            ByteBuffer.allocateDirect(s.width * s.height * 4).order(ByteOrder.nativeOrder())

        private val quad = floatArrayOf(
            -1f, -1f, 0f, 1f,
            1f, -1f, 1f, 1f,
            -1f, 1f, 0f, 0f,
            1f, 1f, 1f, 0f,
        )

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            program = buildProgram(VERTEX, FRAGMENT)
            uScale = GLES30.glGetUniformLocation(program, "uScale")
            uLcd = GLES30.glGetUniformLocation(program, "uLcd")
            uTex = GLES30.glGetUniformLocation(program, "uTex")

            val tex = IntArray(1)
            GLES30.glGenTextures(1, tex, 0)
            texture = tex[0]
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA,
                s.width, s.height, 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
            )

            val buf = IntArray(1)
            GLES30.glGenBuffers(1, buf, 0)
            vbo = buf[0]
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
            GLES30.glBufferData(
                GLES30.GL_ARRAY_BUFFER, quad.size * 4,
                FloatBuffer.wrap(quad), GLES30.GL_STATIC_DRAW
            )
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            surfaceW = width.coerceAtLeast(1)
            surfaceH = height.coerceAtLeast(1)
            GLES30.glViewport(0, 0, surfaceW, surfaceH)
        }

        private fun computeFit(viewAspect: Float, frameAspect: Float): FloatArray =
            if (viewAspect > frameAspect) floatArrayOf(frameAspect / viewAspect, 1f)
            else floatArrayOf(1f, viewAspect / frameAspect)

        /** 计算四边形在两个方向上的缩放，保证不变形。 */
        private fun computeScale(): FloatArray {
            val viewAspect = surfaceW.toFloat() / surfaceH
            val frameAspect = s.aspect
            return when (scaleMode) {
                ScaleMode.STRETCH -> floatArrayOf(1f, 1f)
                ScaleMode.FIT -> computeFit(viewAspect, frameAspect)
                ScaleMode.INTEGER -> {
                    val n = maxOf(1, minOf(surfaceW / s.width, surfaceH / s.height))
                    val w = (s.width * n).toFloat() / surfaceW
                    val h = (s.height * n).toFloat() / surfaceH
                    if (w > 1f || h > 1f) computeFit(viewAspect, frameAspect)
                    else floatArrayOf(w, h)
                }
            }
        }

        override fun onDrawFrame(gl: GL10?) {
            val seq = NativeCore.nativeFrameSeq(s.handle)
            if (seq != drawnSeq) {
                drawnSeq = seq
                NativeCore.nativeCopyFrame(s.handle, pixelBuffer, s.width * 4)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
                pixelBuffer.position(0)
                GLES30.glTexSubImage2D(
                    GLES30.GL_TEXTURE_2D, 0, 0, 0, s.width, s.height,
                    GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixelBuffer
                )
            }

            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

            GLES30.glUseProgram(program)
            val sc = computeScale()
            GLES30.glUniform2f(uScale, sc[0], sc[1])
            GLES30.glUniform1f(uLcd, if (lcdFilter) 1f else 0f)
            GLES30.glUniform1i(uTex, 0)

            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, 0)
            GLES30.glEnableVertexAttribArray(1)
            GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, 8)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        }

        private fun buildProgram(vs: String, fs: String): Int {
            val v = compile(GLES30.GL_VERTEX_SHADER, vs)
            val f = compile(GLES30.GL_FRAGMENT_SHADER, fs)
            val p = GLES30.glCreateProgram()
            GLES30.glAttachShader(p, v)
            GLES30.glAttachShader(p, f)
            GLES30.glLinkProgram(p)
            return p
        }

        private fun compile(type: Int, src: String): Int {
            val sh = GLES30.glCreateShader(type)
            GLES30.glShaderSource(sh, src)
            GLES30.glCompileShader(sh)
            val ok = IntArray(1)
            GLES30.glGetShaderiv(sh, GLES30.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) error("shader: " + GLES30.glGetShaderInfoLog(sh))
            return sh
        }

        private val VERTEX = """
            #version 300 es
            in vec2 aPos;
            in vec2 aUv;
            uniform vec2 uScale;
            out vec2 vUv;
            void main() {
                vUv = aUv;
                gl_Position = vec4(aPos * uScale, 0.0, 1.0);
            }
        """.trimIndent()

        private val FRAGMENT = """
            #version 300 es
            precision mediump float;
            in vec2 vUv;
            uniform sampler2D uTex;
            uniform float uLcd;
            out vec4 fragColor;
            void main() {
                vec4 c = texture(uTex, vUv);
                if (uLcd > 0.5) {
                    float line = mod(gl_FragCoord.y, 2.0) < 1.0 ? 1.0 : 0.92;
                    c.rgb *= line;
                }
                fragColor = vec4(c.rgb, 1.0);
            }
        """.trimIndent()
    }
}
