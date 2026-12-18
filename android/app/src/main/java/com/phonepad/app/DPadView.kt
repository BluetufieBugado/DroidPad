package com.phonepad.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min

/** Direções do [DPadView] (combináveis: UP or RIGHT = diagonal). */
const val DPAD_UP = 1
const val DPAD_DOWN = 2
const val DPAD_LEFT = 4
const val DPAD_RIGHT = 8

/**
 * Converte a posição do dedo (relativa ao centro, Y+ = cima) numa máscara de direções.
 * Perto do centro = nada. Fora isso, o ângulo decide: os 4 lados pegam 60° cada e as
 * diagonais 30° cada, então "cima" é fácil de acertar e a diagonal exige intenção.
 */
internal fun dpadMaskFor(dx: Float, dy: Float, deadZone: Float): Int {
    if (hypot(dx, dy) < deadZone) return 0
    var a = Math.toDegrees(atan2(dy, dx).toDouble()).toFloat()
    if (a < 0f) a += 360f
    return when {
        a < 30f || a >= 330f -> DPAD_RIGHT
        a < 60f -> DPAD_UP or DPAD_RIGHT
        a < 120f -> DPAD_UP
        a < 150f -> DPAD_UP or DPAD_LEFT
        a < 210f -> DPAD_LEFT
        a < 240f -> DPAD_DOWN or DPAD_LEFT
        a < 300f -> DPAD_DOWN
        else -> DPAD_DOWN or DPAD_RIGHT
    }
}

/**
 * D-pad em formato de cruz, como o de um controle de verdade.
 *
 * O dedo pode deslizar de uma direção para outra sem soltar (passando pelas diagonais):
 * a direção é recalculada a cada movimento. Soltou o dedo = solta tudo.
 * Só um dedo controla o D-pad por vez (os outros dedos nesta view são ignorados).
 */
class DPadView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    companion object {
        const val UP = DPAD_UP
        const val DOWN = DPAD_DOWN
        const val LEFT = DPAD_LEFT
        const val RIGHT = DPAD_RIGHT
    }

    /** Chamado só quando as direções seguradas mudam. Máscara de UP/DOWN/LEFT/RIGHT. */
    var onDirection: ((Int) -> Unit)? = null

    /** Quando false (modo edição de layout), ignora toques p/ o D-pad poder ser arrastado. */
    var inputEnabled = true
        set(value) {
            field = value
            if (!value) release()
        }

    private var baseColor = 0xFF616161.toInt()
    private var glyphColor = 0xFFFFFFFF.toInt()
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var mask = 0

    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val litPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dimplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rect = RectF()
    private val arrow = Path()

    fun setColors(base: Int, glyph: Int) {
        baseColor = base
        glyphColor = glyph
        invalidate()
    }

    private fun mix(color: Int, with: Int, t: Float): Int {
        val r = (Color.red(color) * (1f - t) + Color.red(with) * t).toInt()
        val g = (Color.green(color) * (1f - t) + Color.green(with) * t).toInt()
        val b = (Color.blue(color) * (1f - t) + Color.blue(with) * t).toInt()
        return Color.argb(Color.alpha(color), r, g, b)
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val s = min(width, height).toFloat()
        val ox = (width - s) / 2f
        val oy = (height - s) / 2f
        val arm = s / 3f
        val rad = s * 0.09f
        val cx = ox + s / 2f
        val cy = oy + s / 2f

        // Cruz = barra horizontal + barra vertical
        basePaint.color = baseColor
        rect.set(ox, oy + arm, ox + s, oy + 2f * arm)
        c.drawRoundRect(rect, rad, rad, basePaint)
        rect.set(ox + arm, oy, ox + 2f * arm, oy + s)
        c.drawRoundRect(rect, rad, rad, basePaint)

        // Braços acesos (o dedo está nessa direção): do canto de fora até o centro da cruz
        litPaint.color = mix(baseColor, Color.WHITE, 0.45f)
        if (mask and DPAD_UP != 0) {
            rect.set(ox + arm, oy, ox + 2f * arm, cy)
            c.drawRoundRect(rect, rad, rad, litPaint)
        }
        if (mask and DPAD_DOWN != 0) {
            rect.set(ox + arm, cy, ox + 2f * arm, oy + s)
            c.drawRoundRect(rect, rad, rad, litPaint)
        }
        if (mask and DPAD_LEFT != 0) {
            rect.set(ox, oy + arm, cx, oy + 2f * arm)
            c.drawRoundRect(rect, rad, rad, litPaint)
        }
        if (mask and DPAD_RIGHT != 0) {
            rect.set(cx, oy + arm, ox + s, oy + 2f * arm)
            c.drawRoundRect(rect, rad, rad, litPaint)
        }

        // Covinha no centro
        dimplePaint.color = mix(baseColor, Color.BLACK, 0.3f)
        c.drawCircle(cx, cy, arm * 0.28f, dimplePaint)

        // Setinhas: um triângulo "pra cima" no braço de cima, girado p/ os outros 3
        glyphPaint.color = glyphColor
        val g = arm * 0.22f
        val ty = oy + arm / 2f
        arrow.reset()
        arrow.moveTo(cx, ty - g)
        arrow.lineTo(cx - g, ty + g * 0.7f)
        arrow.lineTo(cx + g, ty + g * 0.7f)
        arrow.close()
        for (angle in intArrayOf(0, 90, 180, 270)) {
            c.save()
            c.rotate(angle.toFloat(), cx, cy)
            c.drawPath(arrow, glyphPaint)
            c.restore()
        }
    }

    private fun setMask(m: Int) {
        if (m == mask) return
        mask = m
        invalidate()
        onDirection?.invoke(m)
    }

    private fun release() {
        activePointerId = MotionEvent.INVALID_POINTER_ID
        setMask(0)
    }

    private fun update(x: Float, y: Float) {
        val dx = x - width / 2f
        val dy = height / 2f - y // Y+ cima
        setMask(dpadMaskFor(dx, dy, min(width, height) * 0.09f))
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!inputEnabled) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = e.getPointerId(0)
                update(e.getX(0), e.getY(0))
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val i = e.findPointerIndex(activePointerId)
                if (i < 0) return true // o dedo do D-pad já saiu; ignora os outros
                update(e.getX(i), e.getY(i))
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> return true // dedos extras são ignorados
            MotionEvent.ACTION_POINTER_UP -> {
                if (e.getPointerId(e.actionIndex) == activePointerId) release()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                release()
                return true
            }
        }
        return super.onTouchEvent(e)
    }

    override fun onDetachedFromWindow() {
        release()
        super.onDetachedFromWindow()
    }
}
