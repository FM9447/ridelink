package com.ridelink.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.widget.LinearLayout
import kotlin.math.abs

/** Horizontal swipe-to-dismiss card container that intercepts horizontal drags cleanly over child buttons. */
class SwipeDismissLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    var onSwipeDismiss: (() -> Unit)? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val minFlingVelocityPx = 650f * resources.displayMetrics.density

    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var dismissing = false
    private var velocityTracker: VelocityTracker? = null

    fun resetSwipePosition() {
        animate().cancel()
        translationX = 0f
        alpha = 1f
        dragging = false
        dismissing = false
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (dismissing) return true
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.rawX
                downY = ev.rawY
                dragging = false
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(ev) }
            }
            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(ev)
                val dx = abs(ev.rawX - downX)
                val dy = abs(ev.rawY - downY)
                if (dx > touchSlop && dx > dy * 1.2f) {
                    dragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!dragging) {
                    recycleVelocity()
                }
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (dismissing) return true
        velocityTracker?.addMovement(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX
                downY = event.rawY
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downX
                if (!dragging && abs(dx) > touchSlop) {
                    dragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (dragging) {
                    translationX = dx
                    val progress = (abs(dx) / (width.coerceAtLeast(1) * 0.75f)).coerceIn(0f, 0.85f)
                    alpha = 1f - progress
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val dx = event.rawX - downX
                velocityTracker?.computeCurrentVelocity(1000)
                val vx = velocityTracker?.xVelocity ?: 0f
                recycleVelocity()
                parent?.requestDisallowInterceptTouchEvent(false)

                val w = width.coerceAtLeast(1).toFloat()
                val shouldDismiss = event.actionMasked == MotionEvent.ACTION_UP && (
                    abs(dx) > w * 0.28f ||
                        (abs(vx) > minFlingVelocityPx && abs(dx) > touchSlop * 2f)
                    )

                if (shouldDismiss) {
                    dismissing = true
                    val dir = if (dx != 0f) if (dx > 0f) 1f else -1f else if (vx >= 0f) 1f else -1f
                    animate()
                        .translationX(dir * w * 1.15f)
                        .alpha(0f)
                        .setDuration(170L)
                        .setListener(object : AnimatorListenerAdapter() {
                            override fun onAnimationEnd(animation: Animator) {
                                animate().setListener(null)
                                translationX = 0f
                                alpha = 1f
                                dragging = false
                                dismissing = false
                                onSwipeDismiss?.invoke()
                            }
                        })
                        .start()
                } else {
                    dragging = false
                    animate()
                        .translationX(0f)
                        .alpha(1f)
                        .setDuration(150L)
                        .setListener(null)
                        .start()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun recycleVelocity() {
        velocityTracker?.recycle()
        velocityTracker = null
    }
}
