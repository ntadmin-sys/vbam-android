package com.vbam.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 画面输出：普通 View + Bitmap 直绘。
 *
 * 刻意不用 SurfaceView / GLSurfaceView：那套东西有独立的 Surface，
 * 在 Compose 里尺寸/位置容易和窗口对不上，出现过画面缩在右上角一格的问题。
 * 240×160 的画面用 Canvas 缩放绘制完全不吃力（像素量不到 4 万），
 * 换成普通 View 以后坐标就是 Compose 的坐标，不可能错位。
 *
 * 每帧流程：nativeCopyFrame 拷进直接缓冲 -> copyPixelsFromBuffer 写进 Bitmap
 * -> drawBitmap 放大到目标矩形（关闭双线性，保持点阵锐利）。
 */
class EmulatorView(context: Context, private val session: Session) : View(context) {

    /** 缩放方式，由设置页控制。 */
    var scaleMode: ScaleMode = ScaleMode.FIT
        set(value) {
            field = value
            invalidate()
        }

    /** 是否叠加 LCD 栅格（隔行压暗）。 */
    var lcdFilter: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    private val bitmap: Bitmap =
        Bitmap.createBitmap(session.width, session.height, Bitmap.Config.ARGB_8888)

    private val pixelBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(session.width * session.height * 4)
            .order(ByteOrder.nativeOrder())

    private val bitmapPaint = Paint().apply {
        isAntiAlias = false
        isFilterBitmap = false
        isDither = false
    }

    private val clearPaint = Paint().apply { color = Color.BLACK }

    private val scanlinePaint = Paint().apply {
        color = Color.argb(46, 0, 0, 0)
        style = Paint.Style.FILL
    }

    private val dst = RectF()
    private var drawnSeq = -1L
    private var attached = false

    init {
        setBackgroundColor(Color.BLACK)
        isFocusable = true
        keepScreenOn = true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
    }

    override fun onDetachedFromWindow() {
        attached = false
        super.onDetachedFromWindow()
    }

    private fun pullFrame() {
        val seq = NativeCore.nativeFrameSeq(session.handle)
        if (seq == drawnSeq) return
        drawnSeq = seq
        if (!NativeCore.nativeCopyFrame(session.handle, pixelBuffer, session.width * 4)) return
        pixelBuffer.position(0)
        runCatching { bitmap.copyPixelsFromBuffer(pixelBuffer) }
    }

    /** 按缩放模式算出画面落在屏幕上的矩形，永远保持原比例（STRETCH 除外）。 */
    private fun computeDest(): RectF {
        val vw = width.toFloat()
        val vh = height.toFloat()
        if (vw <= 0f || vh <= 0f) return RectF(0f, 0f, 0f, 0f)

        val fw = session.width.toFloat()
        val fh = session.height.toFloat()

        val w: Float
        val h: Float
        when (scaleMode) {
            ScaleMode.STRETCH -> {
                w = vw
                h = vh
            }

            ScaleMode.FIT -> {
                val k = minOf(vw / fw, vh / fh)
                w = fw * k
                h = fh * k
            }

            ScaleMode.INTEGER -> {
                val n = maxOf(1, minOf((vw / fw).toInt(), (vh / fh).toInt()))
                w = fw * n
                h = fh * n
            }
        }

        val left = (vw - w) / 2f
        val top = (vh - h) / 2f
        return RectF(left, top, left + w, top + h)
    }

    override fun onDraw(canvas: Canvas) {
        pullFrame()

        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), clearPaint)

        dst.set(computeDest())
        if (dst.width() <= 0f || dst.height() <= 0f) return

        canvas.drawBitmap(bitmap, null, dst, bitmapPaint)

        if (lcdFilter) {
            val step = (dst.height() / session.height).coerceAtLeast(2f)
            var y = dst.top + step * 0.5f
            while (y < dst.bottom) {
                canvas.drawRect(dst.left, y, dst.right, y + step * 0.4f, scanlinePaint)
                y += step
            }
        }

        if (attached) postInvalidateOnAnimation()
    }

    /** 供无障碍/自动化读取当前画面矩形（调试用）。 */
    fun currentDestRect(): Rect {
        val r = computeDest()
        return Rect(r.left.toInt(), r.top.toInt(), r.right.toInt(), r.bottom.toInt())
    }
}
