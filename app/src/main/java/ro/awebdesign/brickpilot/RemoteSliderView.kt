package ro.awebdesign.brickpilot

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.animation.ValueAnimator
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Slider de telecomandă: -100..100, cu zero la mijloc. Cât timp e ținut urmează degetul; lăsat, revine
 * singur la zero, ca motorul să se oprească. Vertical: sus = +; orizontal: dreapta = +.
 * Fiecare slider își primește propriile atingeri, deci se pot folosi amândouă deodată.
 */
class RemoteSliderView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    /** Valoarea curentă, -100..100. */
    var value = 0
        private set

    var vertical = true
        set(v) {
            field = v
            requestLayout()
            invalidate()
        }

    /** Eticheta de sub slider, de exemplu „LEFT TRACK · A”. */
    var label = ""
        set(v) {
            field = v
            invalidate()
        }

    var onValueChanged: ((Int) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val accent = ContextCompat.getColor(context, R.color.accent)
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ContextCompat.getColor(context, R.color.glass) }
    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = ContextCompat.getColor(context, R.color.glass_outline)
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent; alpha = 150 }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.text_secondary)
        strokeWidth = 2f * density
    }
    private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ContextCompat.getColor(context, R.color.text_primary) }
    private val knobRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f * density
        color = accent
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.text_primary)
        textAlign = Paint.Align.CENTER
        textSize = 22f * density
        isFakeBoldText = true
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.text_secondary)
        textAlign = Paint.Align.CENTER
        textSize = 12f * density
        letterSpacing = 0.08f
    }

    private val track = RectF()
    private var springBack: ValueAnimator? = null
    // Poziția butonului, -1..1, ca revenirea la zero să fie lină pe ecran
    private var position = 0f

    private val thickness get() = 56f * density
    private val knobRadius get() = 24f * density

    override fun onDraw(canvas: Canvas) {
        val textSpace = 26f * density
        val cx = width / 2f
        if (vertical) {
            val t = min(thickness, width.toFloat())
            track.set(cx - t / 2, textSpace + 8 * density, cx + t / 2, height - textSpace - 8 * density)
        } else {
            val t = min(thickness, height - 2 * textSpace)
            val cy = height / 2f
            track.set(8 * density, cy - t / 2, width - 8 * density, cy + t / 2)
        }
        val r = min(track.width(), track.height()) / 2
        canvas.drawRoundRect(track, r, r, trackPaint)
        canvas.drawRoundRect(track, r, r, outlinePaint)

        // Umplerea de la zero până la buton, ca să se vadă cât și în ce sens
        val (kx, ky) = knobCenter()
        if (vertical) {
            canvas.drawLine(track.left + r * 0.4f, track.centerY(), track.right - r * 0.4f, track.centerY(), tickPaint)
            if (abs(position) > 0.01f) {
                val top = min(ky, track.centerY())
                val bottom = maxOf(ky, track.centerY())
                canvas.drawRoundRect(track.left + 6 * density, top, track.right - 6 * density, bottom, r, r, fillPaint)
            }
        } else {
            canvas.drawLine(track.centerX(), track.top + r * 0.4f, track.centerX(), track.bottom - r * 0.4f, tickPaint)
            if (abs(position) > 0.01f) {
                val left = min(kx, track.centerX())
                val right = maxOf(kx, track.centerX())
                canvas.drawRoundRect(left, track.top + 6 * density, right, track.bottom - 6 * density, r, r, fillPaint)
            }
        }
        canvas.drawCircle(kx, ky, knobRadius, knobPaint)
        canvas.drawCircle(kx, ky, knobRadius - knobRing.strokeWidth / 2, knobRing)

        val text = if (value == 0) "0" else "%+d".format(value)
        if (vertical) {
            canvas.drawText(text, cx, textSpace - 4 * density, valuePaint)
            canvas.drawText(label, cx, height - 6 * density, labelPaint)
        } else {
            canvas.drawText(text, cx, track.top - 10 * density, valuePaint)
            canvas.drawText(label, cx, track.bottom + 20 * density, labelPaint)
        }
    }

    private fun knobCenter(): Pair<Float, Float> {
        val travel = travel()
        return if (vertical) {
            track.centerX() to track.centerY() - position * travel
        } else {
            track.centerX() + position * travel to track.centerY()
        }
    }

    private fun travel() = (if (vertical) track.height() else track.width()) / 2 - knobRadius - 4 * density

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                springBack?.cancel()
                parent?.requestDisallowInterceptTouchEvent(true)
                val travel = travel().coerceAtLeast(1f)
                val p = if (vertical) (track.centerY() - e.y) / travel else (e.x - track.centerX()) / travel
                setPosition(p.coerceIn(-1f, 1f))
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                release()
                return true
            }
        }
        return super.onTouchEvent(e)
    }

    /** Revine la zero: valoarea imediat (motorul se oprește), butonul lin pe ecran. */
    fun release() {
        springBack?.cancel()
        val from = position
        setValue(0)
        springBack = ValueAnimator.ofFloat(from, 0f).apply {
            duration = 160
            interpolator = DecelerateInterpolator()
            addUpdateListener { position = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    private fun setPosition(p: Float) {
        position = p
        setValue((p * 100).roundToInt())
        invalidate()
    }

    private fun setValue(v: Int) {
        if (v == value) return
        value = v
        onValueChanged?.invoke(v)
    }
}
