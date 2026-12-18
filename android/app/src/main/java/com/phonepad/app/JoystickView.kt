package com.phonepad.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot
import kotlin.math.min

/** Joystick analógico simples. onMove(x,y) com -1..1, Y+ = cima. */
class JoystickView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {
    var onMove: ((Float, Float) -> Unit)? = null
    /** Chamado ao encostar o dedo (p/ feedback tátil, ex: vibração). */
    var onPress: (() -> Unit)? = null
    /** Quando false (modo edição de layout), ignora toques p/ o bloco poder ser arrastado. */
    var inputEnabled = true
        set(value) {
            field = value
            if (!value) releaseStick()
        }
    var baseColor: Int = 0xFFCCCCCC.toInt()
    var knobColor: Int = 0xFF1E88E5.toInt()
    private var knobX = 0f
    private var knobY = 0f
    /** Id do dedo que está controlando o analógico (INVALID_POINTER_ID = nenhum). */
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private val base = Paint().apply { style = Paint.Style.FILL }
    private val knob = Paint().apply { style = Paint.Style.FILL }

    fun setColors(base: Int, knob: Int) {
        baseColor = base
        knobColor = knob
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        base.color = baseColor
        knob.color = knobColor
        val cx = width / 2f
        val cy = height / 2f
        val r = min(cx, cy) * 0.95f
        c.drawCircle(cx, cy, r, base)
        c.drawCircle(cx + knobX * r * 0.6f, cy - knobY * r * 0.6f, r * 0.4f, knob)
    }

    /** Volta o analógico ao centro e avisa o listener. */
    private fun releaseStick() {
        val wasActive = activePointerId != MotionEvent.INVALID_POINTER_ID || knobX != 0f || knobY != 0f
        activePointerId = MotionEvent.INVALID_POINTER_ID
        knobX = 0f; knobY = 0f
        if (wasActive) onMove?.invoke(0f, 0f)
        invalidate()
    }

    private fun moveStick(x: Float, y: Float) {
        val cx = width / 2f
        val cy = height / 2f
        val r = min(cx, cy) * 0.95f
        var dx = (x - cx) / (r * 0.6f)
        var dy = (cy - y) / (r * 0.6f) // Y+ cima
        val m = hypot(dx, dy)
        if (m > 1f) { dx /= m; dy /= m }
        knobX = dx; knobY = dy
        onMove?.invoke(dx, dy)
        invalidate()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!inputEnabled) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // primeiro dedo: ele passa a controlar o analógico
                activePointerId = e.getPointerId(0)
                onPress?.invoke()
                moveStick(e.getX(0), e.getY(0))
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val idx = e.findPointerIndex(activePointerId)
                if (idx < 0) return true // dedo ativo não está mais aqui; ignora os outros
                moveStick(e.getX(idx), e.getY(idx))
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // dedos extras nesta view são ignorados; o primeiro continua mandando
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // se o dedo que subiu é o do analógico, solta o analógico (não "herda" o outro dedo)
                if (e.getPointerId(e.actionIndex) == activePointerId) releaseStick()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                releaseStick()
                return true
            }
        }
        return super.onTouchEvent(e)
    }

    override fun onDetachedFromWindow() {
        releaseStick()
        super.onDetachedFromWindow()
    }
}
