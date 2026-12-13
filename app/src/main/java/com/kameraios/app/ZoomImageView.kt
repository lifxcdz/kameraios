package com.kameraios.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.ImageView
import kotlin.math.min

/** ImageView dengan pinch-to-zoom, geser saat diperbesar, double tap untuk zoom,
 * tap biasa, dan long-press callback (misalnya untuk fitur Live Photo).
 */
class ZoomImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : ImageView(context, attrs) {

    var onTap: (() -> Unit)? = null
    var onLongPressStart: (() -> Unit)? = null
    var onLongPressEnd: (() -> Unit)? = null
    private val m = Matrix()
    private val v = FloatArray(9)
    private var base = 1f
    private var pressing = false

    private val scaleDetector = ScaleGestureDetector(context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                val cur = scale()
                val target = (cur * d.scaleFactor).coerceIn(base, base * 5f)
                val f = target / cur
                m.postScale(f, f, d.focusX, d.focusY)
                fix()
                imageMatrix = m
                return true
            }
        })

    private val gestureDetector = GestureDetector(context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                onTap?.invoke()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (scale() > base * 1.05f) {
                    reset()
                } else {
                    val f = base * 2.5f / scale()
                    m.postScale(f, f, e.x, e.y)
                    fix()
                    imageMatrix = m
                }
                return true
            }

            override fun onScroll(
                e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float
            ): Boolean {
                if (scale() <= base * 1.01f) return false
                m.postTranslate(-dx, -dy)
                fix()
                imageMatrix = m
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (scale() <= base * 1.01f && onLongPressStart != null) {
                    pressing = true
                    onLongPressStart?.invoke()
                }
            }
        })

    init {
        scaleType = ScaleType.MATRIX
    }

    override fun setImageBitmap(bm: Bitmap?) {
        super.setImageBitmap(bm)
        reset()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        reset()
    }

    private fun scale(): Float {
        m.getValues(v)
        return v[Matrix.MSCALE_X]
    }

    fun reset() {
        val d = drawable ?: return
        val iw = d.intrinsicWidth.toFloat()
        val ih = d.intrinsicHeight.toFloat()
        if (width == 0 || height == 0 || iw <= 0f || ih <= 0f) return
        base = min(width / iw, height / ih)
        m.reset()
        m.postScale(base, base)
        m.postTranslate((width - iw * base) / 2f, (height - ih * base) / 2f)
        imageMatrix = m
    }

    private fun fix() {
        val d = drawable ?: return
        m.getValues(v)
        val s = v[Matrix.MSCALE_X]
        val iw = d.intrinsicWidth * s
        val ih = d.intrinsicHeight * s
        val tx = v[Matrix.MTRANS_X]
        val ty = v[Matrix.MTRANS_Y]
        val nx = if (iw <= width) (width - iw) / 2f else tx.coerceIn(width - iw, 0f)
        val ny = if (ih <= height) (height - ih) / 2f else ty.coerceIn(height - ih, 0f)
        m.postTranslate(nx - tx, ny - ty)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(e)
        if (!scaleDetector.isInProgress) gestureDetector.onTouchEvent(e)
        val a = e.actionMasked
        if ((a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) && pressing) {
            pressing = false
            onLongPressEnd?.invoke()
        }
        parent?.requestDisallowInterceptTouchEvent(scale() > base * 1.01f || e.pointerCount > 1)
        return true
    }
}
