package com.ismailoksuz.explorer

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import android.view.animation.LinearInterpolator

/** Açılış ekranı: dönen halkalar ve ortada e logosu. */
class SplashView(ctx: Context) : View(ctx) {

    private val yellow = Color.parseColor("#FFD60A")
    private val born = SystemClock.uptimeMillis()

    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = yellow
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = yellow
    }
    private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 7f
        color = yellow
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        letterSpacing = 0.45f
    }

    // 108x108 koordinatlarında e: yatay çizgi + açık halka
    private val mark = Path()
    private val oval = RectF()

    private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1000
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { invalidate() }
    }

    init {
        isClickable = true
        mark.moveTo(34f, 54f)
        mark.lineTo(74f, 54f)
        mark.arcTo(RectF(34f, 34f, 74f, 74f), 0f, -310f, false)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        anim.start()
    }

    override fun onDetachedFromWindow() {
        anim.cancel()
        super.onDetachedFromWindow()
    }

    private fun ring(c: Canvas, cx: Float, cy: Float, r: Float, from: Float, sweep: Float, alpha: Int, width: Float) {
        oval.set(cx - r, cy - r, cx + r, cy + r)
        arcPaint.strokeWidth = width
        arcPaint.alpha = alpha
        c.drawArc(oval, from, sweep, false, arcPaint)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.parseColor("#0B0B0C"))
        val t = (SystemClock.uptimeMillis() - born) / 1000f
        val cx = width / 2f
        val cy = height / 2f
        val k = minOf(width, height) / 400f

        val p = minOf(1f, t / 0.8f)
        val e = 1f - (1f - p) * (1f - p) * (1f - p)

        // ince sabit halkalar
        trackPaint.strokeWidth = 1.2f * k
        trackPaint.alpha = (45 * e).toInt()
        canvas.drawCircle(cx, cy, 120f * k, trackPaint)
        canvas.drawCircle(cx, cy, 150f * k, trackPaint)
        canvas.drawCircle(cx, cy, 180f * k, trackPaint)

        // dönen yaylar
        ring(canvas, cx, cy, 120f * k, t * 230f, 110f, (255 * e).toInt(), 4f * k)
        ring(canvas, cx, cy, 150f * k, 90f - t * 170f, 70f, (190 * e).toInt(), 3.2f * k)
        ring(canvas, cx, cy, 180f * k, 200f + t * 115f, 45f, (120 * e).toInt(), 2.6f * k)

        // e logosu
        canvas.save()
        canvas.translate(cx, cy)
        val s = 3.6f * k * (0.82f + 0.18f * e)
        canvas.scale(s, s)
        canvas.translate(-54f, -54f)
        markPaint.alpha = (255 * e).toInt()
        canvas.drawPath(mark, markPaint)
        canvas.restore()

        textPaint.textSize = 17f * k
        textPaint.alpha = (150 * e).toInt()
        canvas.drawText("EXPLORER", cx, cy + 235f * k, textPaint)
    }
}
