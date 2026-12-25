package com.youtubelite.app.ui

import android.content.Context
import android.util.AttributeSet
import android.view.SurfaceView
import android.widget.FrameLayout
import androidx.core.view.children

/** Shows the picture as big as it fits, without stretching or cutting it. */
class VideoFrame @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {
    private var ratio = 16f / 9

    fun setVideoSize(width: Int, height: Int, pixelRatio: Float) {
        if (width <= 0 || height <= 0) return // between two videos: keeps the shape instead of jumping
        val next = width * pixelRatio / height
        if (next == ratio) return
        ratio = next
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val (width, height) = VideoFit.inside(measuredWidth, measuredHeight, ratio)
        children.filterIsInstance<SurfaceView>().forEach {
            it.measure(
                MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
            )
        }
    }
}

object VideoFit {
    fun inside(boxWidth: Int, boxHeight: Int, ratio: Float): Pair<Int, Int> =
        if (boxWidth > boxHeight * ratio) (boxHeight * ratio).toInt() to boxHeight
        else boxWidth to (boxWidth / ratio).toInt()
}
