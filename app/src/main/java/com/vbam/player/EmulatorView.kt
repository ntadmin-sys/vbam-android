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
 * 画面输出：EGL + GLES3 纹理直传。没有 SDL、没有 Surface 里的 Java Bitmap 中转，
 * 一帧就是一次 glTexSubImage2D + 一个全屏四边形。
 */
class EmulatorView(context: Context, private val session: Session) :
    GLSurfaceView(context) {

    private val renderer = FrameRenderer(session)

    /** 整数倍缩放（点对点）或拉伸铺满 */
    var integerScale: Boolean = false

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 8, 0, 0)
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

    fun setLcdFilter(on: Boolean) = queueEvent { renderer.lcdFilter = on }

    private inner class FrameRenderer(private val s: Session) : Renderer {
        private var program = 0
        private var texture = 0
        private var vbo = 0
        private var uAspect = 0
        private var uFit = 0
        private var uLcd = 0
        private var uTex = 0
        private var pixelBuffer: ByteBuffer =
            ByteBuffer.allocateDirect(s.width * s.height * 4).order(ByteOrder.nativeOrder())
        private var drawnSeq = -1L
        var lcdFilter = false

        private val quad = floatArrayOf(
            -1f, -1f, 0f, 1f,
            1f, -1f, 1f, 1f,
            -1f, 1f, 0f, 0f,
            1f, 1f, 1f, 0f,
        )

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            program = buildProgram(VERTEX, FRAGMENT)
            uAspect = GLES30.glGetUniformLocation(program, "uAspect")
            uFit = GLES30.glGetUniformLocation(program, "uFit")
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
            GLES30.glViewport(0, 0, width, height)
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
            GLES30.glUniform1f(uAspect, s.aspect)
            GLES30.glUniform1f(uFit, if (integerScale) 0f else 1f)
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
            uniform float uAspect;   // 画面宽高比
            uniform float uFit;      // 1 = 按比例留边，0 = 整数倍缩放
            out vec2 vUv;
            void main() {
                vUv = aUv;
                gl_Position = vec4(aPos, 0.0, 1.0);
            }
        """.trimIndent()

        private val FRAGMENT = """
            #version 300 es
            precision mediump float;
            in vec2 vUv;
            uniform sampler2D uTex;
            uniform float uLcd;      // 1 = 轻微 LCD 栅格感，0 = 纯净
            out vec4 fragColor;
            void main() {
                vec4 c = texture(uTex, vUv);
                if (uLcd > 0.5) {
                    // 只压一点亮度做扫描线，别糊成马赛克
                    float line = mod(gl_FragCoord.y, 2.0) < 1.0 ? 1.0 : 0.92;
                    c.rgb *= line;
                }
                fragColor = vec4(c.rgb, 1.0);
            }
        """.trimIndent()
    }
}
