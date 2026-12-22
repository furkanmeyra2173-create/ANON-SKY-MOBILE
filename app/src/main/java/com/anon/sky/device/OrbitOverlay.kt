package com.anon.sky.device

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextPaint
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.abs

/** State shown by the live on-screen task HUD while ORBIT executes a task. */
data class OrbitHudState(
    val step: Int,
    val maxSteps: Int,
    val headline: String,
    val detail: String = "",
    val recent: String = "",
    val listening: Boolean = false,
    val transcript: String = "",
    val approval: String? = null
)

/**
 * ORBIT floating overlay (accessibility overlay window):
 *  - draggable bubble with a four-item quick menu (opacity, microphone, stop, run)
 *  - live task HUD (step, action, result, SES + DUR, and ONAYLA/REDDET during approval)
 *  - non-touchable target highlight frame drawn over the node being used
 *
 * The bubble starts hidden; the home screen ORBIT CORE button calls
 * [setBubbleVisible] through the accessibility service.
 */
internal class OrbitOverlay(
    context: Context,
    private val onMicToggle: () -> Unit,
    private val onStop: () -> Unit,
    private val onRun: () -> Unit,
    private val onSteer: () -> Unit,
    private val onApprove: () -> Unit,
    private val onDeny: () -> Unit
) {
    private val appContext = context.applicationContext
    private val windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val prefs = appContext.getSharedPreferences("anon_sky_orbit", Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private val density = appContext.resources.displayMetrics.density
    private val buttonSize = dp(64)
    private val menuWidth = dp(228)
    private val menuHeight = dp(252)
    private var buttonView: TextView? = null
    private var menuView: View? = null
    private var menuOpen = false
    private var micEnabled = false
    private var opacity = prefs.getInt("opacity", 88).coerceIn(30, 100)
    private var x = prefs.getInt("x", -1)
    private var y = prefs.getInt("y", dp(180))
    private var screenWidth = appContext.resources.displayMetrics.widthPixels
    private var screenHeight = appContext.resources.displayMetrics.heightPixels
    private var idleTask: Runnable? = null

    private var hudView: View? = null
    private var hudDot: TextView? = null
    private var hudTitle: TextView? = null
    private var hudDetail: TextView? = null
    private var hudTranscript: TextView? = null
    private var hudRecent: TextView? = null
    private var hudApprovalRow: LinearLayout? = null
    private var hudApprovalText: TextView? = null
    private var hudState: OrbitHudState? = null

    private var highlightView: TargetHighlightView? = null
    private var highlightHideTask: Runnable? = null

    private fun dp(value: Int) = (value * density).toInt()

    private fun statusBarHeight(): Int {
        val resourceId = appContext.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resourceId > 0) appContext.resources.getDimensionPixelSize(resourceId) else dp(28)
    }

    // ------------------------------------------------------------------
    // Floating bubble visibility
    // ------------------------------------------------------------------

    fun setBubbleVisible(visible: Boolean) {
        if (visible) showBubble() else hideBubble()
    }

    private fun showBubble() {
        if (buttonView != null) return
        screenWidth = appContext.resources.displayMetrics.widthPixels
        screenHeight = appContext.resources.displayMetrics.heightPixels
        if (x < 0) x = screenWidth - buttonSize
        x = x.coerceIn(-buttonSize / 2, screenWidth - buttonSize / 2)
        y = y.coerceIn(dp(48), screenHeight - buttonSize - dp(80))
        val button = TextView(appContext).apply {
            text = "A"
            textSize = 25f
            gravity = Gravity.CENTER
            setTextColor(0xFFBDE7FF.toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xEE101722.toInt())
                setStroke(dp(2), 0xFF398DCA.toInt())
            }
            elevation = dp(12).toFloat()
            alpha = opacity / 100f
            contentDescription = "ANON SKY ORBIT"
            setOnTouchListener(DragTouchListener())
            setOnClickListener {
                if (!wasDragged) toggleMenu()
            }
        }
        buttonView = button
        runCatching { windowManager.addView(button, buttonParams()) }
            .onFailure { buttonView = null; return }
        scheduleIdle()
    }

    private fun hideBubble() {
        closeMenu()
        idleTask?.let(handler::removeCallbacks)
        idleTask = null
        buttonView?.let { runCatching { windowManager.removeView(it) } }
        buttonView = null
    }

    fun destroy() {
        hideBubble()
        updateHud(null)
        clearTarget()
    }

    fun setMicEnabled(enabled: Boolean) {
        micEnabled = enabled
        refreshMenu()
    }

    fun applyOpacity(percent: Int) {
        opacity = percent.coerceIn(30, 100)
        prefs.edit().putInt("opacity", opacity).apply()
        if (!menuOpen) buttonView?.alpha = opacity / 100f
    }

    // ------------------------------------------------------------------
    // Live task HUD
    // ------------------------------------------------------------------

    fun updateHud(state: OrbitHudState?) {
        hudState = state
        if (state == null) {
            hudView?.let { runCatching { windowManager.removeView(it) } }
            hudView = null
            hudDot = null
            hudTitle = null
            hudDetail = null
            hudTranscript = null
            hudRecent = null
            hudApprovalRow = null
            hudApprovalText = null
            return
        }
        if (!ensureHudView()) return
        renderHud(state)
    }

    private fun ensureHudView(): Boolean {
        if (hudView != null) return true
        val outer = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), dp(4), dp(12), 0)
        }
        val pill = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(22).toFloat()
                setColor(0xF20C1626.toInt())
                setStroke(dp(1), 0xFF2F6C9E.toInt())
            }
            elevation = dp(14).toFloat()
        }
        val row = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(8), dp(10))
        }
        val dot = TextView(appContext).apply {
            text = "●"
            textSize = 11f
            setTextColor(0xFF38B8FF.toInt())
        }
        val texts = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(9), 0, dp(8), 0)
        }
        val title = TextView(appContext).apply {
            textSize = 10f
            setTextColor(0xFF83BFFF.toInt())
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.08f
            maxLines = 1
        }
        val detail = TextView(appContext).apply {
            textSize = 13f
            setTextColor(0xFFF4F7FC.toInt())
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        val transcript = TextView(appContext).apply {
            textSize = 12f
            setTextColor(0xFF9DD4FF.toInt())
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        val recent = TextView(appContext).apply {
            textSize = 11f
            setTextColor(0xFF9CB1CC.toInt())
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        texts.addView(title)
        texts.addView(detail)
        texts.addView(transcript)
        texts.addView(recent)
        val steer = hudButton("SES") { onSteer() }
        val stop = hudButton("DUR", danger = true) { onStop() }
        row.addView(dot)
        row.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(
            steer,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(4)
            }
        )
        row.addView(
            stop,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(4)
            }
        )

        // Approval row: visible only while a high-impact step waits for the user.
        val approvalRow = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(8), dp(10))
            visibility = View.GONE
        }
        val approvalText = TextView(appContext).apply {
            textSize = 12f
            setTextColor(0xFFF4F7FC.toInt())
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        val approve = hudButton("ONAYLA", success = true) { onApprove() }
        val deny = hudButton("REDDET", danger = true) { onDeny() }
        approvalRow.addView(
            approvalText,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) }
        )
        approvalRow.addView(
            approve,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = dp(4)
            }
        )
        approvalRow.addView(deny, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        pill.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        pill.addView(approvalRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        outer.addView(
            pill,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = statusBarHeight() + dp(4)
        }
        val added = runCatching { windowManager.addView(outer, params) }.isSuccess
        if (!added) return false
        hudView = outer
        hudDot = dot
        hudTitle = title
        hudDetail = detail
        hudTranscript = transcript
        hudRecent = recent
        hudApprovalRow = approvalRow
        hudApprovalText = approvalText
        return true
    }

    private fun renderHud(state: OrbitHudState) {
        val approval = state.approval
        hudApprovalRow?.visibility = if (approval != null) View.VISIBLE else View.GONE
        hudApprovalText?.text = if (approval != null) "Onay: $approval" else ""
        hudDot?.setTextColor(
            when {
                approval != null -> 0xFFFFD166.toInt()
                state.listening -> 0xFFFFD166.toInt()
                else -> 0xFF38B8FF.toInt()
            }
        )
        hudTitle?.text = when {
            approval != null -> "ORBIT · ONAY BEKLİYOR"
            state.listening -> "ORBIT · DİNLİYORUM"
            state.maxSteps > 0 -> "ORBIT · ADIM ${state.step}/${state.maxSteps}"
            else -> "ORBIT"
        }
        hudDetail?.text = state.headline
        hudDetail?.visibility = if (state.headline.isBlank()) View.GONE else View.VISIBLE
        val transcriptText = if (state.listening) {
            state.transcript.ifBlank { "Görevi değiştirmek için konuş…" }
        } else ""
        hudTranscript?.text = transcriptText
        hudTranscript?.visibility = if (transcriptText.isBlank()) View.GONE else View.VISIBLE
        hudTranscript?.setTextColor(if (state.transcript.isBlank()) 0xFF9CB1CC.toInt() else 0xFF9DD4FF.toInt())
        hudRecent?.text = state.recent
        hudRecent?.visibility = if (state.recent.isBlank()) View.GONE else View.VISIBLE
    }

    private fun hudButton(
        label: String,
        danger: Boolean = false,
        success: Boolean = false,
        action: () -> Unit
    ) = TextView(appContext).apply {
        text = label
        textSize = 11f
        setTextColor(
            when {
                danger -> 0xFFFFB4B4.toInt()
                success -> 0xFFB9F6D0.toInt()
                else -> 0xFFBDE7FF.toInt()
            }
        )
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(dp(10), dp(8), dp(10), dp(8))
        background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(
                when {
                    danger -> 0xFF3A1820.toInt()
                    success -> 0xFF123B2A.toInt()
                    else -> 0xFF123253.toInt()
                }
            )
            setStroke(
                dp(1),
                when {
                    danger -> 0xFF8A3A48.toInt()
                    success -> 0xFF2E8B5F.toInt()
                    else -> 0xFF2F6C9E.toInt()
                }
            )
        }
        isClickable = true
        setOnClickListener { action() }
    }

    // ------------------------------------------------------------------
    // Target highlight frame
    // ------------------------------------------------------------------

    fun flashTarget(bounds: Rect, label: String) {
        if (bounds.width() <= 0 || bounds.height() <= 0) return
        val active = highlightView ?: run {
            val created = TargetHighlightView(appContext)
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 0
                y = 0
            }
            val added = runCatching { windowManager.addView(created, params) }.isSuccess
            if (!added) return
            highlightView = created
            created
        }
        highlightHideTask?.let(handler::removeCallbacks)
        val padded = Rect(bounds)
        padded.inset(-dp(4), -dp(4))
        active.show(padded, label.take(40))
        val hide = Runnable { clearTarget() }
        highlightHideTask = hide
        handler.postDelayed(hide, 1400L)
    }

    fun clearTarget() {
        highlightHideTask?.let(handler::removeCallbacks)
        highlightHideTask = null
        highlightView?.let { runCatching { windowManager.removeView(it) } }
        highlightView = null
    }

    private inner class TargetHighlightView(context: Context) : View(context) {
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x3338B8FF
            style = Paint.Style.FILL
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF38B8FF.toInt()
            style = Paint.Style.STROKE
            strokeWidth = dp(3).toFloat()
        }
        private val chipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xF00C1626.toInt()
            style = Paint.Style.FILL
        }
        private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFF4F7FC.toInt()
            textSize = android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics
            )
            typeface = Typeface.DEFAULT_BOLD
        }
        private var target: Rect? = null
        private var label: String = ""

        fun show(bounds: Rect, text: String) {
            target = Rect(bounds)
            label = text
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val rect = target ?: return
            val radius = dp(10).toFloat()
            canvas.drawRoundRect(RectF(rect), radius, radius, fillPaint)
            canvas.drawRoundRect(RectF(rect), radius, radius, strokePaint)
            if (label.isBlank()) return
            val text = "ANON SKY · $label"
            val chipPaddingH = dp(8).toFloat()
            val chipPaddingV = dp(4).toFloat()
            val textWidth = textPaint.measureText(text)
            val textHeight = textPaint.descent() - textPaint.ascent()
            val chipWidth = textWidth + chipPaddingH * 2
            val chipHeight = textHeight + chipPaddingV * 2
            val maxLeft = (width - chipWidth - dp(8)).coerceAtLeast(dp(8).toFloat())
            val left = rect.left.toFloat().coerceIn(dp(8).toFloat(), maxLeft)
            var top = rect.top - chipHeight - dp(6)
            if (top < statusBarHeight() + dp(2)) top = (rect.bottom + dp(6)).toFloat()
            val chip = RectF(left, top, left + chipWidth, top + chipHeight)
            canvas.drawRoundRect(chip, dp(8).toFloat(), dp(8).toFloat(), chipPaint)
            canvas.drawText(text, chip.left + chipPaddingH, chip.top + chipPaddingV - textPaint.ascent(), textPaint)
        }
    }

    private fun buttonParams() = WindowManager.LayoutParams(
        buttonSize, buttonSize,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        this@OrbitOverlay.x.let { x = it }
        this@OrbitOverlay.y.let { y = it }
    }

    private fun toggleMenu() {
        if (menuOpen) closeMenu() else openMenu()
        buttonView?.alpha = if (menuOpen) 1f else opacity / 100f
        scheduleIdle()
    }

    /** The bubble menu has exactly four options: opacity, microphone, stop, run. */
    private fun openMenu() {
        if (menuOpen) return
        val menu = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(0xF018202C.toInt())
                setStroke(dp(1), 0xFF284968.toInt())
            }
            elevation = dp(16).toFloat()
        }
        menu.addView(menuAction("Saydamlık Ayarı"))
        val slider = SeekBar(appContext).apply {
            max = 70
            progress = opacity - 30
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        opacity = progress + 30
                        prefs.edit().putInt("opacity", opacity).apply()
                        buttonView?.alpha = if (menuOpen) 1f else opacity / 100f
                    }
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }
        menu.addView(slider, LinearLayout.LayoutParams(-1, dp(36)))
        menu.addView(menuAction(if (micEnabled) "Mikrofon: Açık" else "Mikrofon Aç/Kapat") {
            // The service flips its armed flag and calls setMicEnabled(), which refreshes this menu.
            onMicToggle()
        })
        menu.addView(menuAction("Durdur") {
            onStop()
            closeMenu()
        })
        menu.addView(menuAction("Çalıştır") {
            closeMenu()
            onRun()
        })
        val params = WindowManager.LayoutParams(
            menuWidth, menuHeight,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            val showOnLeft = x > screenWidth / 2
            val rawX = if (showOnLeft) x - menuWidth + buttonSize else x + buttonSize
            this.x = rawX.coerceIn(0, (screenWidth - menuWidth).coerceAtLeast(0))
            this.y = y.coerceIn(dp(8), (screenHeight - menuHeight - dp(8)).coerceAtLeast(dp(8)))
        }
        menuView = menu
        runCatching { windowManager.addView(menu, params) }
            .onFailure { menuView = null; return }
        menuOpen = true
        buttonView?.alpha = 1f
    }

    private fun menuAction(label: String, action: (() -> Unit)? = null) =
        TextView(appContext).apply {
            text = label
            textSize = 14f
            setTextColor(0xFFF1F6FC.toInt())
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(10), 0)
            minHeight = dp(42)
            isClickable = true
            setOnClickListener { action?.invoke() }
        }

    private fun refreshMenu() {
        if (menuOpen) {
            closeMenu()
            openMenu()
        }
    }

    private fun closeMenu() {
        menuView?.let { runCatching { windowManager.removeView(it) } }
        menuView = null
        menuOpen = false
        buttonView?.alpha = opacity / 100f
    }

    private fun scheduleIdle() {
        idleTask?.let(handler::removeCallbacks)
        val task = Runnable {
            if (!menuOpen) {
                buttonView?.alpha = (opacity / 100f * 0.62f).coerceAtLeast(0.25f)
                val params = buttonView?.layoutParams as? WindowManager.LayoutParams
                if (params != null) {
                    val left = x < screenWidth / 2
                    params.x = if (left) -buttonSize / 2 else screenWidth - buttonSize / 2
                    x = params.x
                    runCatching { windowManager.updateViewLayout(buttonView, params) }
                    prefs.edit().putInt("x", x).putInt("y", y).apply()
                }
            }
        }
        idleTask = task
        handler.postDelayed(task, 2800L)
    }

    private var wasDragged = false
    private inner class DragTouchListener : View.OnTouchListener {
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        override fun onTouch(view: View, event: MotionEvent): Boolean {
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    wasDragged = false
                    downX = event.rawX
                    downY = event.rawY
                    startX = x
                    startY = y
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    if (abs(dx) > dp(5) || abs(dy) > dp(5)) wasDragged = true
                    if (wasDragged) {
                        x = (startX + dx).coerceIn(-buttonSize / 2, screenWidth - buttonSize / 2)
                        y = (startY + dy).coerceIn(dp(8), screenHeight - buttonSize - dp(8))
                        (view.layoutParams as? WindowManager.LayoutParams)?.let { params ->
                            params.x = x
                            params.y = y
                            runCatching { windowManager.updateViewLayout(view, params) }
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (wasDragged) {
                        x = if (x + buttonSize / 2 < screenWidth / 2) 0 else screenWidth - buttonSize
                        val params = view.layoutParams as? WindowManager.LayoutParams
                        params?.let {
                            it.x = x
                            runCatching { windowManager.updateViewLayout(view, it) }
                        }
                        prefs.edit().putInt("x", x).putInt("y", y).apply()
                        scheduleIdle()
                    } else {
                        view.performClick()
                    }
                    return true
                }
                MotionEvent.ACTION_CANCEL -> return true
            }
            return false
        }
    }
}
