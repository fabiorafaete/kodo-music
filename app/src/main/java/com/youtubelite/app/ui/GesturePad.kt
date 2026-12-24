package com.youtubelite.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.appcompat.widget.AppCompatTextView
import com.youtubelite.app.R

/**
 * Área do player para trocar de faixa em qualquer aparelho, com ou sem leitor de tela.
 *
 * Com o TalkBack ligado, o Android costuma entregar o arrasto de dois dedos ao app como se fosse de um
 * só; por isso aqui vale a direção do arrasto, e não a quantidade de dedos. Além disso, a área se
 * apresenta como um controle ajustável: com o foco nela, os gestos de ajuste do leitor também trocam.
 */
class GesturePad @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    AppCompatTextView(context, attrs) {

    var onNext: () -> Unit = {}
    var onPrevious: () -> Unit = {}

    private val swipe = SwipeTracker(minDistancePx = 40 * resources.displayMetrics.density)

    @SuppressLint("ClickableViewAccessibility") // não é um botão; o leitor usa as ações abaixo
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = (0 until event.pointerCount).map(event::getX).average().toFloat()
        val y = (0 until event.pointerCount).map(event::getY).average().toFloat()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                swipe.start(x, y)
            }
            // O centro entre os dedos salta quando um deles entra ou sai: recomeça a medir dali.
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> swipe.skipNextDistance()
            MotionEvent.ACTION_MOVE -> when (swipe.move(x, y)) {
                SwipeTracker.Swipe.NEXT -> onNext()
                SwipeTracker.Swipe.PREVIOUS -> onPrevious()
                null -> Unit
            }
        }
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.SeekBar"
        info.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(
            AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT, 0f, 2f, 1f
        )
        // Sem isto o leitor falaria "50 por cento".
        info.stateDescription = context.getString(R.string.gesture_pad_hint)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS)
        info.addAction(
            AccessibilityNodeInfo.AccessibilityAction(R.id.btnNextTrack, context.getString(R.string.a11y_next_song))
        )
        info.addAction(
            AccessibilityNodeInfo.AccessibilityAction(R.id.btnPrevTrack, context.getString(R.string.a11y_previous_song))
        )
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, R.id.btnNextTrack -> onNext()
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, R.id.btnPrevTrack -> onPrevious()
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id -> {
                val value = arguments?.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 1f) ?: 1f
                if (value > 1f) onNext() else if (value < 1f) onPrevious()
            }
            else -> return super.performAccessibilityAction(action, arguments)
        }
        return true
    }
}

/** Reconhece um arrasto: para baixo ou para a esquerda avança; para cima ou para a direita volta. */
class SwipeTracker(private val minDistancePx: Float) {
    enum class Swipe { NEXT, PREVIOUS }

    private var startX = 0f
    private var startY = 0f
    private var done = false
    private var restart = false

    fun start(x: Float, y: Float) {
        startX = x
        startY = y
        done = false
        restart = false
    }

    fun skipNextDistance() {
        restart = true
    }

    /** Devolve a direção uma única vez por toque. */
    fun move(x: Float, y: Float): Swipe? {
        if (done) return null
        if (restart) {
            startX = x
            startY = y
            restart = false
            return null
        }
        val dx = x - startX
        val dy = y - startY
        if (maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) < minDistancePx) return null
        done = true
        val forward = if (kotlin.math.abs(dx) > kotlin.math.abs(dy)) dx < 0 else dy > 0
        return if (forward) Swipe.NEXT else Swipe.PREVIOUS
    }
}
