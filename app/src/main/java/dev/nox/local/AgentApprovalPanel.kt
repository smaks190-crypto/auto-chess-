package dev.nox.local

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** A transient bottom sheet, not part of the assistant caption. All calls on UI thread.
 * This view has no permission authority. The caller interprets the original choice index. */
internal class AgentApprovalPanel private constructor(
    private val wm: WindowManager,
    private val root: ScrollView
) {
    private var attached = false

    /** Remove before releasing the decision to the worker. On removal failure
     * the worker must not proceed as if the confirmation were safely closed. */
    fun dismiss(): Boolean {
        if (!attached) return true
        root.animate().cancel()
        return runCatching {
            wm.removeViewImmediate(root)
            attached = false
            true
        }.getOrDefault(false)
    }

    companion object {
        @android.annotation.SuppressLint("AppCompatCustomView")
        fun show(context: Context, label: String, options: List<String>,
            reduceMotion: Boolean, onChoice: (Int) -> Unit, onFailure: () -> Unit): AgentApprovalPanel {
            require(options.size in 2..4)
            val wm = requireNotNull(context.getSystemService(WindowManager::class.java))
            val metrics = wm.currentWindowMetrics
            fun dp(value: Int): Int = (value * context.resources.displayMetrics.density + 0.5f).toInt()
            val insetTypes = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(insetTypes)
            val availableWidth = (metrics.bounds.width() - insets.left - insets.right - dp(24)).coerceAtLeast(1)
            val availableHeight = (metrics.bounds.height() - insets.top - insets.bottom - dp(24)).coerceAtLeast(1)
            val maxHeight = minOf(dp(580), availableHeight)
            fun rounded(color: Int, radius: Int, border: Int? = null) = GradientDrawable().apply {
                setColor(color)
                cornerRadius = dp(radius).toFloat()
                border?.let { setStroke(dp(1), it) }
            }
            val content = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(10), dp(20), dp(18))
                addView(View(context).apply {
                    background = rounded(0xFF686174.toInt(), 3)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(dp(34), dp(4)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    bottomMargin = dp(16)
                })
                addView(TextView(context).apply {
                    text = "N.O.X.  ·  РАЗРЕШЕНИЕ"
                    setTextColor(0xFFC5B4FF.toInt())
                    textSize = 12f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    letterSpacing = 0.06f
                }, LinearLayout.LayoutParams(-1, -2))
                addView(TextView(context).apply {
                    text = "Подтвердить действие"
                    textSize = 21f
                    setTextColor(Color.WHITE)
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setAccessibilityHeading(true)
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
                addView(TextView(context).apply {
                    text = label
                    textSize = 14f
                    setTextColor(0xFFDED8E9.toInt())
                    setLineSpacing(dp(2).toFloat(), 1f)
                }, LinearLayout.LayoutParams(-1, -2).apply {
                    topMargin = dp(8)
                    bottomMargin = dp(12)
                })
            }
            val root = object : ScrollView(context) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    val limit = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED)
                        maxHeight else minOf(maxHeight, MeasureSpec.getSize(heightMeasureSpec))
                    super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
                }
            }.apply {
                background = rounded(0xFF1C1923.toInt(), 24, 0xFF3B3448.toInt())
                clipToOutline = true
                isFillViewport = false
                isVerticalScrollBarEnabled = true
                addView(content, FrameLayout.LayoutParams(-1, -2))
                accessibilityPaneTitle = "Подтверждение Нокс"
            }
            val sheet = AgentApprovalPanel(wm, root)
            val buttons = mutableListOf<Button>()
            var chosen = false
            options.forEachIndexed { index, option ->
                // Prefer a task-scoped grant visually, without changing any choice index.
                val primary = if (options.size == 4) index == 1 else index == 0
                val permanentDeny = options.size == 4 && index == 2
                val fill = when {
                    primary -> 0xFFC5B4FF.toInt()
                    permanentDeny -> 0xFF382630.toInt()
                    else -> 0xFF2C2737.toInt()
                }
                val textColor = when {
                    primary -> 0xFF25183E.toInt()
                    permanentDeny -> 0xFFFFB8C5.toInt()
                    else -> 0xFFF0EBF8.toInt()
                }
                val button = Button(context).apply {
                    text = option
                    isAllCaps = false
                    textSize = 14f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    minHeight = dp(48)
                    minimumHeight = dp(48)
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                    setTextColor(textColor)
                    background = RippleDrawable(ColorStateList.valueOf(0x225F4D83),
                        rounded(fill, 14), null)
                    filterTouchesWhenObscured = true
                    setOnClickListener {
                        if (!chosen) {
                            chosen = true
                            buttons.forEach { it.isEnabled = false }
                            if (sheet.dismiss()) onChoice(index) else onFailure()
                        }
                    }
                }
                buttons.add(button)
                content.addView(button, LinearLayout.LayoutParams(-1, -2).apply {
                    topMargin = dp(6)
                })
            }
            val params = WindowManager.LayoutParams(
                minOf(dp(560), availableWidth), WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = dp(12)
                setFitInsetsTypes(insetTypes)
                if (!reduceMotion) windowAnimations = R.style.NoxApprovalWindowAnimation
            }
            wm.addView(root, params)
            sheet.attached = true
            return sheet
        }
    }
}
