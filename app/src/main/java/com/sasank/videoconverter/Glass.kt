package com.sasank.videoconverter

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import android.widget.LinearLayout
import kotlin.math.cos
import kotlin.math.sin

/** Frosted-glass panel: translucent fill and a light edge that is brighter at the top. [highlight] adds a glowing cyan to violet edge. */
class GlassDrawable(private val radius: Float, private val highlight: Boolean, private val density: Float) : Drawable() {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()

    override fun onBoundsChange(b: Rect) {
        val sw = (if (highlight) 2f else 1.2f) * density
        rect.set(b.left + sw / 2, b.top + sw / 2, b.right - sw / 2, b.bottom - sw / 2)
        line.strokeWidth = sw
        if (highlight) {
            fill.shader = LinearGradient(b.left.toFloat(), 0f, b.right.toFloat(), 0f,
                Color.argb(70, 70, 224, 255), Color.argb(70, 154, 107, 255), Shader.TileMode.CLAMP)
            val edge = LinearGradient(b.left.toFloat(), 0f, b.right.toFloat(), 0f,
                Color.rgb(110, 231, 249), Color.rgb(179, 140, 255), Shader.TileMode.CLAMP)
            line.shader = edge; glow.shader = edge
        } else {
            fill.shader = LinearGradient(0f, b.top.toFloat(), 0f, b.bottom.toFloat(),
                Color.argb(46, 255, 255, 255), Color.argb(16, 255, 255, 255), Shader.TileMode.CLAMP)
            line.shader = LinearGradient(0f, b.top.toFloat(), 0f, b.bottom.toFloat(),
                Color.argb(110, 255, 255, 255), Color.argb(26, 255, 255, 255), Shader.TileMode.CLAMP)
        }
    }

    override fun draw(c: Canvas) {
        val r = minOf(radius, rect.height() / 2)
        c.drawRoundRect(rect, r, r, fill)
        if (highlight) {
            glow.strokeWidth = 8f * density; glow.alpha = 28; c.drawRoundRect(rect, r, r, glow)
            glow.strokeWidth = 4.5f * density; glow.alpha = 55; c.drawRoundRect(rect, r, r, glow)
        }
        c.drawRoundRect(rect, r, r, line)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(cf: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** LinearLayout with a glass background. XML: app:glassRadius, app:glassHighlight. Clickable ones get a ripple. */
class GlassLinear @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : LinearLayout(ctx, attrs) {
    init {
        val d = resources.displayMetrics.density
        val a = ctx.obtainStyledAttributes(attrs, R.styleable.Glass)
        val r = a.getDimension(R.styleable.Glass_glassRadius, 28 * d)
        val h = a.getBoolean(R.styleable.Glass_glassHighlight, false)
        a.recycle()
        background = GlassDrawable(r, h, d)
        if (isClickable) {
            val mask = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = r }
            foreground = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null, mask)
        }
    }
}

/** Slowly drifting glowing colour clouds on a deep navy base. */
class AuroraView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    private class Blob(val r: Int, val g: Int, val b: Int, val alpha: Int, val cx: Float, val cy: Float, val rad: Float,
                       val ax: Float, val ay: Float, val speed: Float, val phase: Float) { var shader: Shader? = null }

    private val blobs = listOf(
        Blob(70, 200, 230, 150, 0.62f, 0.36f, 0.80f, 0.10f, 0.05f, 0.22f, 0.0f),
        Blob(138, 77, 255, 150, 1.00f, 0.28f, 0.75f, 0.08f, 0.06f, 0.17f, 1.7f),
        Blob(122, 75, 216, 135, 0.00f, 0.72f, 0.70f, 0.10f, 0.05f, 0.19f, 3.1f),
        Blob(46, 107, 255, 120, 0.55f, 0.95f, 0.75f, 0.12f, 0.04f, 0.15f, 4.6f),
        Blob(192, 75, 255, 70, 0.88f, 0.64f, 0.45f, 0.08f, 0.07f, 0.25f, 2.3f)
    )
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var base: Shader? = null

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        base = LinearGradient(0f, 0f, 0f, h.toFloat(), Color.rgb(5, 8, 22), Color.rgb(10, 14, 38), Shader.TileMode.CLAMP)
        blobs.forEach {
            it.shader = RadialGradient(0f, 0f, it.rad * w,
                intArrayOf(Color.argb(it.alpha, it.r, it.g, it.b), Color.argb(it.alpha * 45 / 100, it.r, it.g, it.b), Color.argb(0, it.r, it.g, it.b)),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        }
    }

    override fun onDraw(c: Canvas) {
        paint.shader = base
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        val t = SystemClock.uptimeMillis() / 1000f
        for (b in blobs) {
            c.save()
            c.translate(width * (b.cx + b.ax * sin(t * b.speed + b.phase)), height * (b.cy + b.ay * cos(t * b.speed * 0.8f + b.phase)))
            paint.shader = b.shader
            c.drawCircle(0f, 0f, b.rad * width, paint)
            c.restore()
        }
        postInvalidateDelayed(33)
    }
}

/** Rounded progress bar filled with a violet to aqua gradient. */
class GradientBar @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    var progress = 0
        set(v) { field = v.coerceIn(0, 100); invalidate() }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(46, 255, 255, 255) }
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    override fun onDraw(c: Canvas) {
        val r = height / 2f
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        c.drawRoundRect(rect, r, r, track)
        val w = width * progress / 100f
        if (w > 0) {
            bar.shader = LinearGradient(0f, 0f, width.toFloat(), 0f, Color.rgb(160, 108, 255), Color.rgb(94, 234, 212), Shader.TileMode.CLAMP)
            rect.set(0f, 0f, maxOf(w, height.toFloat()), height.toFloat())
            c.drawRoundRect(rect, r, r, bar)
        }
    }
}
