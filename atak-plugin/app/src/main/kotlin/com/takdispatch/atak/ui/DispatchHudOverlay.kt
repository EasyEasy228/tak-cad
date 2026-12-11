package com.takdispatch.atak.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.atakmap.android.maps.MapView
import com.takdispatch.atak.i18n.StringsL10n
import com.takdispatch.atak.state.DispatchSnapshot
import com.takdispatch.core.models.UnitStatus

/**
 * Compact tactical dark HUD anchored in the bottom-left corner:
 * - Equal-height (48dp) status toggle button with LED indicator dot
 * - Equal-height (48dp) protected SOS button with built-in left-to-right 1.5s hold fill
 */
class DispatchHudOverlay(
    private val mapView: MapView,
    private val onStatusTap: () -> Unit,
    private val onSosTriggered: () -> Unit
) {
    companion object {
        private const val SOS_HOLD_DURATION_MS = 1500L
        private const val SOS_TICK_MS = 30L
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var rootContainer: LinearLayout? = null
    private var statusDot: View? = null
    private var statusLabel: TextView? = null
    private var statusContainer: LinearLayout? = null
    private var sosContainer: FrameLayout? = null
    private var sosFillView: View? = null
    private var sosLabel: TextView? = null

    private var sosHolding = false
    private var sosStartMs = 0L

    private val sosTicker = object : Runnable {
        override fun run() {
            if (!sosHolding) return
            val elapsed = System.currentTimeMillis() - sosStartMs
            val fraction = (elapsed.toFloat() / SOS_HOLD_DURATION_MS.toFloat()).coerceIn(0f, 1f)
            updateSosFill(fraction)
            if (elapsed >= SOS_HOLD_DURATION_MS) {
                sosHolding = false
                updateSosFill(1f)
                sosLabel?.text = "SOS!"
                onSosTriggered()
                mainHandler.postDelayed({
                    updateSosFill(0f)
                    sosLabel?.text = "SOS"
                }, 1200L)
            } else {
                mainHandler.postDelayed(this, SOS_TICK_MS)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    fun attach() {
        mainHandler.post {
            if (rootContainer != null) return@post
            val ctx = mapView.context
            val activity = unwrapActivity(ctx)
            val hostRoot: ViewGroup = activity?.findViewById<FrameLayout>(android.R.id.content)
                ?: (mapView.rootView as? ViewGroup)
                ?: (mapView.parent as? ViewGroup)
                ?: return@post

            val btnHeight = dp(ctx, 48)
            val radius = dp(ctx, 6).toFloat()

            val container = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                elevation = dp(ctx, 16).toFloat()
                setPadding(dp(ctx, 5), dp(ctx, 5), dp(ctx, 5), dp(ctx, 5))
                background = roundedBg(
                    fillColor = Color.parseColor("#E60D1117"),
                    radiusPx = dp(ctx, 8).toFloat(),
                    strokeColor = Color.parseColor("#30363D"),
                    strokeWidthPx = dp(ctx, 1)
                )
            }

            // Equal-height Status button with crisp LED dot
            val statusBox = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    btnHeight
                )
                minimumWidth = dp(ctx, 128)
                setPadding(dp(ctx, 12), 0, dp(ctx, 12), 0)
                background = roundedBg(
                    fillColor = Color.parseColor("#161B22"),
                    radiusPx = radius,
                    strokeColor = Color.parseColor("#30363D"),
                    strokeWidthPx = dp(ctx, 1)
                )
                setOnClickListener { onStatusTap() }
            }

            val dot = View(ctx).apply {
                val size = dp(ctx, 9)
                layoutParams = LinearLayout.LayoutParams(size, size).apply {
                    rightMargin = dp(ctx, 8)
                }
                background = circleBg(Color.parseColor("#6E7681"))
            }

            val label = TextView(ctx).apply {
                text = "НЕАКТИВЕН"
                setTextColor(Color.parseColor("#E6EDF3"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
                letterSpacing = 0.04f
                maxLines = 1
            }

            statusBox.addView(dot)
            statusBox.addView(label)

            // Equal-height SOS button with built-in left-to-right progress fill
            val sosWidth = dp(ctx, 76)
            val sosBox = FrameLayout(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(sosWidth, btnHeight).apply {
                    leftMargin = dp(ctx, 6)
                }
                background = roundedBg(
                    fillColor = Color.parseColor("#211214"),
                    radiusPx = radius,
                    strokeColor = Color.parseColor("#B62324"),
                    strokeWidthPx = dp(ctx, 1)
                )
                clipToOutline = true
                setOnTouchListener { _, event ->
                    when (event.action) {
                        MotionEvent.ACTION_DOWN -> {
                            sosHolding = true
                            sosStartMs = System.currentTimeMillis()
                            updateSosFill(0f)
                            mainHandler.removeCallbacks(sosTicker)
                            mainHandler.post(sosTicker)
                            true
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            cancelSosHold()
                            true
                        }
                        else -> false
                    }
                }
            }

            val fillView = View(ctx).apply {
                layoutParams = FrameLayout.LayoutParams(0, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.START)
                background = roundedBg(Color.parseColor("#C62828"), radius)
            }

            val sosText = TextView(ctx).apply {
                text = "SOS"
                setTextColor(Color.parseColor("#FFCDD2"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.DEFAULT_BOLD
                letterSpacing = 0.08f
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            }

            sosBox.addView(fillView)
            sosBox.addView(sosText)

            container.addView(statusBox)
            container.addView(sosBox)

            val overlayLp = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.START
            ).apply {
                leftMargin = dp(ctx, 8)
                bottomMargin = dp(ctx, 8)
            }

            hostRoot.addView(container, overlayLp)
            container.bringToFront()

            rootContainer = container
            statusDot = dot
            statusLabel = label
            statusContainer = statusBox
            sosContainer = sosBox
            sosFillView = fillView
            sosLabel = sosText
        }
    }

    fun detach() {
        mainHandler.post {
            cancelSosHold()
            val container = rootContainer ?: return@post
            (container.parent as? ViewGroup)?.removeView(container)
            rootContainer = null
            statusDot = null
            statusLabel = null
            statusContainer = null
            sosContainer = null
            sosFillView = null
            sosLabel = null
        }
    }

    fun render(snapshot: DispatchSnapshot) {
        mainHandler.post {
            val label = statusLabel ?: return@post
            val dot = statusDot ?: return@post
            val box = statusContainer ?: return@post
            val ctx = label.context
            val radius = dp(ctx, 6).toFloat()

            when (snapshot.myStatus) {
                UnitStatus.INACTIVE -> {
                    label.text = StringsL10n.t("НЕАКТИВЕН", "INACTIVE")
                    dot.background = circleBg(Color.parseColor("#6E7681"))
                    box.background = roundedBg(Color.parseColor("#161B22"), radius, Color.parseColor("#30363D"), dp(ctx, 1))
                }
                UnitStatus.PATROL -> {
                    label.text = StringsL10n.t("ПАТРУЛЬ", "PATROL")
                    dot.background = circleBg(Color.parseColor("#3FB950"))
                    box.background = roundedBg(Color.parseColor("#132018"), radius, Color.parseColor("#2EA043"), dp(ctx, 1))
                }
                UnitStatus.ASSIGNED -> {
                    val incLabel = snapshot.activeIncidentId ?: StringsL10n.t("ВЫЗОВ", "CALL")
                    label.text = incLabel
                    dot.background = circleBg(Color.parseColor("#D29922"))
                    box.background = roundedBg(Color.parseColor("#241C0F"), radius, Color.parseColor("#9E6A03"), dp(ctx, 1))
                }
            }
        }
    }

    private fun updateSosFill(fraction: Float) {
        val box = sosContainer ?: return
        val fill = sosFillView ?: return
        val totalWidth = if (box.width > 0) box.width else dp(box.context, 76)
        val lp = fill.layoutParams
        lp.width = (totalWidth * fraction).toInt()
        fill.layoutParams = lp
    }

    private fun cancelSosHold() {
        sosHolding = false
        mainHandler.removeCallbacks(sosTicker)
        updateSosFill(0f)
    }

    private fun unwrapActivity(ctx: Context?): Activity? {
        var c = ctx
        while (c is ContextWrapper) {
            if (c is Activity) return c
            c = c.baseContext
        }
        return c as? Activity
    }

    private fun dp(ctx: Context, value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), ctx.resources.displayMetrics).toInt()

    private fun roundedBg(fillColor: Int, radiusPx: Float, strokeColor: Int? = null, strokeWidthPx: Int = 2): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fillColor)
            if (strokeColor != null) setStroke(strokeWidthPx, strokeColor)
        }
    }

    private fun circleBg(fillColor: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fillColor)
        }
    }
}
