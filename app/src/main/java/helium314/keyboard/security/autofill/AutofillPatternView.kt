// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.security.autofill

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import kotlin.math.min

/**
 * Standalone 3x3 pattern input for :autofill. Rendering intentionally mirrors
 * PatternGridView's default stealth mode: no visible path or selected nodes.
 */
internal class AutofillPatternView(context: Context) : View(context) {
    var onPatternCompleted: ((List<Int>) -> Unit)? = null

    private val selectedNodes = ArrayList<Int>(9)
    private val nodePositions = Array(9) { FloatArray(2) }
    private val density = resources.displayMetrics.density
    private var hitRadius = 0f
    private var isDragging = false
    private val stealthDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFF455A64.toInt()
        alpha = 50
    }

    init {
        isClickable = true
        isFocusable = true
        contentDescription = "Draw the Security Vault unlock pattern"
    }

    fun clear() {
        selectedNodes.clear()
        isDragging = false
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val bottomSafeArea = (32 * density).toInt()
        val effectiveHeight = (h - paddingTop - paddingBottom - bottomSafeArea).coerceAtLeast(1)
        val availableSize = min(w - paddingLeft - paddingRight, effectiveHeight).toFloat()
        val cellSize = availableSize / 3f
        val startX = (w - availableSize) / 2f + cellSize / 2f
        val startY = paddingTop + (effectiveHeight - availableSize) / 2f + cellSize / 2f
        hitRadius = cellSize * 0.42f
        for (row in 0..2) {
            for (column in 0..2) {
                val index = row * 3 + column
                nodePositions[index][0] = startX + column * cellSize
                nodePositions[index][1] = startY + row * cellSize
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // Same low-visibility micro-dots used by the existing pattern grid's stealth mode.
        if (!isDragging) return
        val radius = 2.5f * density
        for (index in 0..8) {
            canvas.drawCircle(nodePositions[index][0], nodePositions[index][1], radius, stealthDotPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                selectedNodes.clear()
                isDragging = true
                checkNodeTouch(event.x, event.y)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                checkNodeTouch(event.x, event.y)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                isDragging = false
                val completed = selectedNodes.toList()
                clear()
                if (completed.isNotEmpty()) onPatternCompleted?.invoke(completed)
                performClick()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun checkNodeTouch(x: Float, y: Float) {
        for (index in 0..8) {
            if (index in selectedNodes) continue
            val dx = x - nodePositions[index][0]
            val dy = y - nodePositions[index][1]
            if (dx * dx + dy * dy <= hitRadius * hitRadius) {
                selectedNodes.add(index)
                performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            }
        }
    }
}
