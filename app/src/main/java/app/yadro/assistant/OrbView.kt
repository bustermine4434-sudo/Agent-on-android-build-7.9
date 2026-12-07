package app.yadro.assistant

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Ядро: шар из частиц. Цвет, скорость и «дыхание» показывают состояние ассистента. */
class OrbView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private val count = 850
    private val px = FloatArray(count)
    private val py = FloatArray(count)
    private val pz = FloatArray(count)
    private val seed = FloatArray(count)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density

    /** Где по высоте находится центр шара (0..1). */
    var centerY = 0.42f

    private var last = 0L
    private var time = 0f
    private var rot = 0f
    private var radius = 0f

    private var r = 90f
    private var g = 170f
    private var b = 255f
    private var speed = 0.25f
    private var jitter = 0.02f
    private var pulse = 0.03f
    private var pulseFreq = 0.8f

    init {
        val golden = (PI * (3.0 - sqrt(5.0))).toFloat()
        val rnd = java.util.Random(7)
        for (i in 0 until count) {
            val y = 1f - 2f * (i + 0.5f) / count
            val ring = sqrt(1f - y * y)
            val a = golden * i
            px[i] = cos(a) * ring
            py[i] = y
            pz[i] = sin(a) * ring
            seed[i] = rnd.nextFloat()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val now = SystemClock.uptimeMillis()
        val dt = if (last == 0L) 0.016f else min((now - last) / 1000f, 0.05f)
        last = now

        var tr = 90f
        var tg = 170f
        var tb = 255f
        var tSpeed = 0.25f
        var tJitter = 0.02f
        var tPulse = 0.03f
        var tFreq = 0.8f
        when (Bus.state.value) {
            CoreState.IDLE -> {}
            CoreState.LISTENING -> { tr = 60f; tg = 230f; tb = 170f; tSpeed = 0.5f; tJitter = 0.05f; tPulse = 0.10f; tFreq = 2.2f }
            CoreState.THINKING -> { tr = 170f; tg = 120f; tb = 255f; tSpeed = 1.4f; tJitter = 0.09f; tPulse = 0.04f; tFreq = 1.5f }
            CoreState.WORKING -> { tr = 255f; tg = 180f; tb = 70f; tSpeed = 0.9f; tJitter = 0.04f; tPulse = 0.06f; tFreq = 3.0f }
            CoreState.ERROR -> { tr = 255f; tg = 70f; tb = 80f; tSpeed = 0.12f; tJitter = 0.16f; tPulse = 0.02f; tFreq = 0.6f }
        }
        val k = 1f - exp(-dt * 4f)
        r += (tr - r) * k
        g += (tg - g) * k
        b += (tb - b) * k
        speed += (tSpeed - speed) * k
        jitter += (tJitter - jitter) * k
        pulse += (tPulse - pulse) * k
        pulseFreq += (tFreq - pulseFreq) * k

        time += dt
        rot += dt * speed

        val cx = width / 2f
        val cy = height * centerY
        val breath = 1f + pulse * sin(time * pulseFreq * 2f * PI.toFloat())
        radius = min(width, height) * 0.30f * breath

        val ri = r.toInt().coerceIn(0, 255)
        val gi = g.toInt().coerceIn(0, 255)
        val bi = b.toInt().coerceIn(0, 255)

        // Мягкое свечение вокруг ядра.
        for (i in 0 until 5) {
            paint.color = Color.argb(7, ri, gi, bi)
            canvas.drawCircle(cx, cy, radius * (0.75f + i * 0.2f), paint)
        }

        val cosY = cos(rot)
        val sinY = sin(rot)
        val tilt = 0.35f + 0.12f * sin(time * 0.3f)
        val cosX = cos(tilt)
        val sinX = sin(tilt)
        val twoPi = 2f * PI.toFloat()

        for (i in 0 until count) {
            val w = 1f + jitter * sin(time * 2.3f + seed[i] * twoPi)
            val x0 = px[i] * w
            val y0 = py[i] * w
            val z0 = pz[i] * w
            val x1 = x0 * cosY + z0 * sinY
            val z1 = -x0 * sinY + z0 * cosY
            val y2 = y0 * cosX - z1 * sinX
            val z2 = y0 * sinX + z1 * cosX
            val persp = 1.6f / (1.6f - z2 * 0.6f)
            val sx = cx + x1 * radius * persp
            val sy = cy + y2 * radius * persp
            val depth = ((z2 + 1f) / 2f).coerceIn(0f, 1f)
            val alpha = (35 + 220 * depth).toInt().coerceIn(0, 255)
            paint.color = Color.argb(alpha, ri, gi, bi)
            canvas.drawCircle(sx, sy, density * (0.6f + 1.5f * depth), paint)
        }
        postInvalidateOnAnimation()
    }

    private fun inside(e: MotionEvent): Boolean {
        val dx = e.x - width / 2f
        val dy = e.y - height * centerY
        val rr = radius * 1.25f
        return dx * dx + dy * dy <= rr * rr
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isClickable) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> return inside(event)
            MotionEvent.ACTION_UP -> {
                if (inside(event)) performClick()
                return true
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
