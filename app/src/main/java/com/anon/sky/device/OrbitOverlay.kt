package com.anon.sky.device

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextPaint
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.SeekBar
import android.content.res.ColorStateList
import android.widget.TextView
import com.anon.sky.core.MicrophoneState
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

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
 * ORBIT floating overlay:
 *  - draggable bubble that snaps to the left/right screen edge, with a four-item
 *    quick menu (opacity, microphone, stop, run)
 *  - live task HUD (step, action, result, SES + DUR, and ONAYLA/REDDET during approval)
 *  - non-touchable target highlight frame drawn over the node being used
 *
 * All windows are added through the [AccessibilityService]'s own WindowManager with
 * TYPE_ACCESSIBILITY_OVERLAY, so they work above every app (including WhatsApp) and
 * keep working while ANON SKY is in the background. If an OEM blocks that window
 * type and the user granted "Display over other apps", the code retries with
 * TYPE_APPLICATION_OVERLAY. [lastError] holds the real failure reason.
 */
internal class OrbitOverlay(
    private val service: AccessibilityService,
    private val onMicToggle: () -> Unit,
    private val onStop: () -> Unit,
    private val onRun: () -> Unit,
    private val onSteer: () -> Unit,
    private val onApprove: () -> Unit,
    private val onDeny: () -> Unit
) {
    /** A window backend: the context its views are built with, its WindowManager and window type. */
    private data class OverlayBackend(val context: Context, val windowManager: WindowManager, val type: Int)

    private val appContext = service.applicationContext
    private val prefs = appContext.getSharedPreferences("anon_sky_orbit", Context.MODE_PRIVATE)
    private val appWindowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    // Android 11+ (incl. Android 16): TYPE_ACCESSIBILITY_OVERLAY windows MUST be added through a
    // window context created by the AccessibilityService. That context's WindowManager carries
    // the real accessibility overlay token from the service connection; the plain service or
    // application WindowManager has no token and addView() fails with BadTokenException.
    // API 26-29: the service's own WindowManager is the documented path.
    private val a11yBackend: OverlayBackend? = createA11yBackend()
    private var activeBackend: OverlayBackend? = null
    private var viewContext: Context = appContext
    private val windowRecords = java.util.IdentityHashMap<View, OverlayBackend>()

    private fun createA11yBackend(): OverlayBackend? {
        val type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val windowContext = runCatching { service.createWindowContext(type, null) }.getOrNull()
            val wm = windowContext?.let {
                runCatching { it.getSystemService(Context.WINDOW_SERVICE) as WindowManager }.getOrNull()
            }
            if (windowContext != null && wm != null) return OverlayBackend(windowContext, wm, type)
        }
        val wm = runCatching { service.getSystemService(Context.WINDOW_SERVICE) as WindowManager }.getOrNull()
        return wm?.let { OverlayBackend(service, it, type) }
    }

    private fun fallbackBackend(): OverlayBackend? =
        if (canDrawOverlays()) {
            OverlayBackend(appContext, appWindowManager, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        } else null

    private fun candidateBackends(): List<OverlayBackend> {
        val result = ArrayList<OverlayBackend>(2)
        activeBackend?.let { result.add(it) }
        a11yBackend?.let { backend -> if (result.none { it.type == backend.type }) result.add(backend) }
        fallbackBackend()?.let { backend -> if (result.none { it.type == backend.type }) result.add(backend) }
        return result
    }

    /** Builds a window with the active backend first (accessibility overlay, then app overlay). */
    private fun <T> withBackend(block: (OverlayBackend) -> T?): T? {
        for (backend in candidateBackends()) {
            viewContext = backend.context
            val result = block(backend)
            if (result != null) {
                activeBackend = backend
                return result
            }
        }
        viewContext = appContext
        return null
    }

    private fun metricsWindowManager(): WindowManager =
        activeBackend?.windowManager ?: a11yBackend?.windowManager ?: appWindowManager

    private fun backendFor(view: View): OverlayBackend? = windowRecords[view] ?: activeBackend

    private fun updateLayout(view: View) {
        val backend = backendFor(view) ?: return
        val params = view.layoutParams as? WindowManager.LayoutParams ?: return
        runCatching { backend.windowManager.updateViewLayout(view, params) }
    }

    private fun removeWindow(view: View) {
        val backend = windowRecords.remove(view) ?: activeBackend ?: a11yBackend
        runCatching { backend?.windowManager?.removeView(view) }
    }
    private val handler = Handler(Looper.getMainLooper())
    private val density = appContext.resources.displayMetrics.density
    private val buttonSize = dp(64)
    private val menuWidth = dp(232)
    private var buttonView: View? = null
    private var menuView: View? = null
    private var menuOpen = false
    private var micEnabled = false
    private var micBadge = "KAPALI"
    private var bubbleActive = false
    private var opacity = prefs.getInt("opacity", 88).coerceIn(30, 100)
    private var x = prefs.getInt("x", Int.MIN_VALUE)
    private var y = prefs.getInt("y", -1)
    private var screenWidth = appContext.resources.displayMetrics.widthPixels.coerceAtLeast(1)
    private var screenHeight = appContext.resources.displayMetrics.heightPixels.coerceAtLeast(1)

    /** Real reason of the last failed window add; null after a successful show. */
    var lastError: String? = null
        private set

    private var hudView: View? = null
    private var hudDot: TextView? = null
    private var hudTitle: TextView? = null
    private var hudDetail: TextView? = null
    private var hudTranscript: TextView? = null
    private var hudRecent: TextView? = null
    private var hudApprovalRow: LinearLayout? = null
    private var hudApprovalText: TextView? = null

    private var highlightView: TargetHighlightView? = null
    private var highlightHideTask: Runnable? = null

    private fun dp(value: Int) = (value * density).toInt()

    private fun statusBarHeight(): Int {
        val resourceId = appContext.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resourceId > 0) appContext.resources.getDimensionPixelSize(resourceId) else dp(28)
    }

    private fun refreshBounds() {
        val bounds = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            metricsWindowManager().currentWindowMetrics.bounds
        } else {
            val metrics = appContext.resources.displayMetrics
            Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
        }
        screenWidth = bounds.width().coerceAtLeast(1)
        screenHeight = bounds.height().coerceAtLeast(1)
    }

    private fun clampX(value: Int): Int = value.coerceIn(0, (screenWidth - buttonSize).coerceAtLeast(0))

    private fun clampY(value: Int): Int {
        val top = statusBarHeight() + dp(4)
        val bottom = (screenHeight - buttonSize - dp(8)).coerceAtLeast(top)
        return value.coerceIn(top, bottom)
    }

    private fun canDrawOverlays(): Boolean =
        runCatching { Settings.canDrawOverlays(appContext) }.getOrDefault(false)

    // ------------------------------------------------------------------
    // Floating bubble visibility and movement
    // ------------------------------------------------------------------

    /** True while the bubble window is attached. */
    val isBubbleVisible: Boolean get() = buttonView != null

    /** Adds or removes the bubble. Returns true only when the requested state is real. */
    fun setBubbleVisible(visible: Boolean): Boolean =
        if (visible) showBubble() else { hideBubble(); true }

    private fun showBubble(): Boolean {
        lastError = null
        if (buttonView != null) return true
        refreshBounds()
        if (x < 0) x = (screenWidth - buttonSize - dp(8)).coerceAtLeast(0)
        x = clampX(x)
        y = clampY(if (y < 0) dp(180) else y)
        val created = withBackend<View> { backend ->
            val button = OrbitBubbleView(backend.context).apply {
                setActive(bubbleActive)
                elevation = dp(12).toFloat()
                alpha = opacity / 100f
                contentDescription = "ANON SKY ORBIT"
                setOnTouchListener(DragTouchListener())
                setOnClickListener { toggleMenu() }
            }
            val params = buttonParams(backend.type)
            params.x = x
            params.y = y
            if (addOverlay(button, params, backend)) button else null
        }
        if (created == null) {
            if (lastError.isNullOrBlank()) lastError = "Yüzen pencere eklenemedi."
            return false
        }
        buttonView = created
        created.alpha = opacity / 100f
        return true
    }

    private fun hideBubble() {
        closeMenu()
        buttonView?.let { view -> removeWindow(view) }
        buttonView = null
    }

    fun destroy() {
        hideBubble()
        updateHud(null)
        clearTarget()
        handler.removeCallbacksAndMessages(null)
        lastError = null
    }

    /** Re-clamps the bubble and HUD after rotation / screen size changes. */
    fun onConfigurationChanged() {
        val oldWidth = screenWidth
        refreshBounds()
        closeMenu()
        val view = buttonView ?: return
        val params = view.layoutParams as? WindowManager.LayoutParams ?: return
        val wasOnLeft = x + buttonSize / 2 < oldWidth / 2
        x = if (wasOnLeft) 0 else (screenWidth - buttonSize).coerceAtLeast(0)
        y = clampY(y)
        params.x = x
        params.y = y
        updateLayout(view)
        prefs.edit().putInt("x", x).putInt("y", y).apply()
    }

    /** Reflects the real persistent microphone session in the menu (AÇIK / KAPALI / KESİLDİ / HATA). */
    fun setMicState(state: MicrophoneState) {
        micEnabled = state == MicrophoneState.STARTING || state == MicrophoneState.LISTENING || state == MicrophoneState.INTERRUPTED
        micBadge = when (state) {
            MicrophoneState.OFF -> "KAPALI"
            MicrophoneState.REQUESTING_PERMISSION -> "İZİN"
            MicrophoneState.STARTING -> "AÇILIYOR"
            MicrophoneState.LISTENING -> "AÇIK"
            MicrophoneState.INTERRUPTED -> "KESİLDİ"
            MicrophoneState.ERROR -> "HATA"
        }
        refreshMenu()
    }

    /** Active state = white treatment; passive state = subdued gray treatment. */
    fun setActive(active: Boolean) {
        if (bubbleActive == active) return
        bubbleActive = active
        (buttonView as? OrbitBubbleView)?.setActive(active)
    }

    fun applyOpacity(percent: Int) {
        opacity = percent.coerceIn(30, 100)
        prefs.edit().putInt("opacity", opacity).apply()
        buttonView?.alpha = opacity / 100f
    }

    // ------------------------------------------------------------------
    // Window helpers
    // ------------------------------------------------------------------

    private fun overlayFlags(): Int =
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN

    private fun buttonParams(type: Int) = WindowManager.LayoutParams(
        buttonSize, buttonSize,
        type,
        overlayFlags(),
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
    }

    /**
     * Adds [view] with [backend]'s WindowManager. TYPE_ACCESSIBILITY_OVERLAY needs a window
     * context from the AccessibilityService; TYPE_APPLICATION_OVERLAY (fallback) uses the app context.
     */
    private fun addOverlay(view: View, params: WindowManager.LayoutParams, backend: OverlayBackend): Boolean {
        params.type = backend.type
        return try {
            backend.windowManager.addView(view, params)
            windowRecords[view] = backend
            true
        } catch (error: Exception) {
            lastError = "${error.javaClass.simpleName}: ${error.message.orEmpty().take(140)}"
            Log.w(TAG, "Overlay window could not be added (type=${params.type})", error)
            false
        }
    }

    // ------------------------------------------------------------------
    // Live task HUD
    // ------------------------------------------------------------------

    fun updateHud(state: OrbitHudState?) {
        if (state == null) {
            hudView?.let { removeWindow(it) }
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

    private fun hudWidth(): Int =
        (screenWidth - dp(12)).coerceAtMost(dp(560)).coerceAtLeast(dp(240))

    private fun ensureHudView(): Boolean {
        if (hudView != null) return true
        refreshBounds()
        val built = withBackend<View> { backend ->
        val outer = LinearLayout(viewContext).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val pill = LinearLayout(viewContext).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(22).toFloat()
                setColor(0xF2111111.toInt())
                setStroke(dp(1), 0xFF333333.toInt())
            }
            elevation = dp(14).toFloat()
        }
        val row = LinearLayout(viewContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(8), dp(10))
        }
        val dot = TextView(viewContext).apply {
            text = "●"
            textSize = 11f
            setTextColor(0xFFFFFFFF.toInt())
        }
        val texts = LinearLayout(viewContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(9), 0, dp(8), 0)
        }
        val title = TextView(viewContext).apply {
            textSize = 10f
            setTextColor(0xFFA0A0A0.toInt())
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.08f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val detail = TextView(viewContext).apply {
            textSize = 13f
            setTextColor(0xFFFFFFFF.toInt())
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        val transcript = TextView(viewContext).apply {
            textSize = 12f
            setTextColor(0xFFFFFFFF.toInt())
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        val recent = TextView(viewContext).apply {
            textSize = 11f
            setTextColor(0xFFA0A0A0.toInt())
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
        val approvalRow = LinearLayout(viewContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(8), dp(10))
            visibility = View.GONE
        }
        val approvalText = TextView(viewContext).apply {
            textSize = 12f
            setTextColor(0xFFFFFFFF.toInt())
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
            hudWidth(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            backend.type,
            overlayFlags(),
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = statusBarHeight() + dp(4)
        }
        if (!addOverlay(outer, params, backend)) null else {
            hudView = outer
            hudDot = dot
            hudTitle = title
            hudDetail = detail
            hudTranscript = transcript
            hudRecent = recent
            hudApprovalRow = approvalRow
            hudApprovalText = approvalText
            outer
        }
        }
        return built != null
    }

    private fun renderHud(state: OrbitHudState) {
        val approval = state.approval
        hudApprovalRow?.visibility = if (approval != null) View.VISIBLE else View.GONE
        hudApprovalText?.text = if (approval != null) "Onay: $approval" else ""
        hudDot?.setTextColor(
            when {
                approval != null -> 0xFFA0A0A0.toInt()
                state.listening -> 0xFFA0A0A0.toInt()
                else -> 0xFFFFFFFF.toInt()
            }
        )
        // Natural live status only: no numbered step plan is shown in the UI.
        hudTitle?.text = when {
            approval != null -> "ORBIT · ONAY BEKLİYOR"
            state.listening -> "ORBIT · DİNLİYORUM"
            else -> "ORBIT"
        }
        hudDetail?.text = state.headline
        hudDetail?.visibility = if (state.headline.isBlank()) View.GONE else View.VISIBLE
        val transcriptText = if (state.listening) {
            state.transcript.ifBlank { "Görevi değiştirmek için konuş…" }
        } else ""
        hudTranscript?.text = transcriptText
        hudTranscript?.visibility = if (transcriptText.isBlank()) View.GONE else View.VISIBLE
        hudTranscript?.setTextColor(if (state.transcript.isBlank()) 0xFFA0A0A0.toInt() else 0xFFFFFFFF.toInt())
        hudRecent?.text = state.recent
        hudRecent?.visibility = if (state.recent.isBlank()) View.GONE else View.VISIBLE
    }

    private fun hudButton(
        label: String,
        danger: Boolean = false,
        success: Boolean = false,
        action: () -> Unit
    ) = TextView(viewContext).apply {
        text = label
        textSize = 11f
        setTextColor(if (danger) 0xFFCCCCCC.toInt() else 0xFFFFFFFF.toInt())
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(dp(10), dp(8), dp(10), dp(8))
        background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(if (success) 0xFF222222.toInt() else 0xFF1A1A1A.toInt())
            setStroke(
                dp(1),
                when {
                    danger -> 0xFF555555.toInt()
                    success -> 0xFFFFFFFF.toInt()
                    else -> 0xFF444444.toInt()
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
        val active = highlightView ?: withBackend<TargetHighlightView> { backend ->
            val created = TargetHighlightView(backend.context)
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                backend.type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 0
                y = 0
            }
            if (addOverlay(created, params, backend)) created else null
        } ?: return
        highlightView = active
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
        highlightView?.let { removeWindow(it) }
        highlightView = null
    }

    private inner class TargetHighlightView(context: Context) : View(context) {
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x22FFFFFF
            style = Paint.Style.FILL
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            style = Paint.Style.STROKE
            strokeWidth = dp(3).toFloat()
        }
        private val chipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xF0111111.toInt()
            style = Paint.Style.FILL
        }
        private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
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

    // ------------------------------------------------------------------
    // Bubble menu (exactly four options)
    // ------------------------------------------------------------------

    private fun toggleMenu() {
        if (menuOpen) closeMenu() else openMenu()
    }

    /** The bubble menu has exactly four options: opacity, microphone, stop, run. */
    private fun openMenu() {
        if (menuOpen) return
        refreshBounds()
        val created = withBackend<View> { backend ->
        val menu = LinearLayout(viewContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(0xF2181818.toInt())
                setStroke(dp(1), 0xFF333333.toInt())
            }
            elevation = dp(16).toFloat()
        }
        menu.addView(menuAction("Saydamlık Ayarı"))
        val slider = SeekBar(viewContext).apply {
            max = 70
            progress = opacity - 30
            // Monochrome slider: the platform theme accent would otherwise be colored.
            progressTintList = ColorStateList.valueOf(0xFFFFFFFF.toInt())
            thumbTintList = ColorStateList.valueOf(0xFFFFFFFF.toInt())
            progressBackgroundTintList = ColorStateList.valueOf(0xFF444444.toInt())
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        opacity = (progress + 30).coerceIn(30, 100)
                        prefs.edit().putInt("opacity", opacity).apply()
                        buttonView?.alpha = opacity / 100f
                    }
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }
        menu.addView(slider, LinearLayout.LayoutParams(-1, dp(36)))
        menu.addView(menuAction("Mikrofon Aç/Kapat", badge = micBadge) {
            // The service toggles the persistent microphone session and calls setMicState(), which refreshes this menu.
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
        val top = statusBarHeight() + dp(4)
        val estimatedHeight = dp(264)
        val params = WindowManager.LayoutParams(
            menuWidth, WindowManager.LayoutParams.WRAP_CONTENT,
            backend.type,
            overlayFlags(),
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            val showOnLeft = x + buttonSize / 2 > screenWidth / 2
            val rawX = if (showOnLeft) x - menuWidth + buttonSize else x
            this.x = rawX.coerceIn(0, (screenWidth - menuWidth).coerceAtLeast(0))
            this.y = y.coerceIn(top, (screenHeight - estimatedHeight - dp(8)).coerceAtLeast(top))
        }
        if (addOverlay(menu, params, backend)) menu else null
        }
        if (created != null) {
            menuView = created
            menuOpen = true
        }
    }

    private fun menuAction(label: String, badge: String? = null, action: (() -> Unit)? = null): View {
        val row = LinearLayout(viewContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(10), 0)
            minimumHeight = dp(44)
            isClickable = true
            setOnClickListener { action?.invoke() }
        }
        val title = TextView(viewContext).apply {
            text = label
            textSize = 14f
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (!badge.isNullOrBlank()) {
            val state = TextView(viewContext).apply {
                text = badge
                textSize = 10f
                setTextColor(0xFFA0A0A0.toInt())
                setTypeface(typeface, Typeface.BOLD)
                letterSpacing = 0.08f
            }
            row.addView(state, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        return row
    }

    private fun refreshMenu() {
        if (menuOpen) {
            closeMenu()
            openMenu()
        }
    }

    private fun closeMenu() {
        menuView?.let { removeWindow(it) }
        menuView = null
        menuOpen = false
    }

    private inner class DragTouchListener : View.OnTouchListener {
        private var downRawX = 0f
        private var downRawY = 0f
        private var startX = 0
        private var startY = 0
        private var dragging = false
        private val touchSlop = dp(6).coerceAtLeast(1).toFloat()

        override fun onTouch(view: View, event: MotionEvent): Boolean {
            val params = view.layoutParams as? WindowManager.LayoutParams ?: return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = x
                    startY = y
                    dragging = false
                    view.isPressed = true
                    refreshBounds()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                        if (menuOpen) closeMenu()
                    }
                    if (dragging) {
                        refreshBounds()
                        x = clampX(startX + dx.toInt())
                        y = clampY(startY + dy.toInt())
                        params.x = x
                        params.y = y
                        updateLayout(view)
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.isPressed = false
                    if (dragging) {
                        refreshBounds()
                        // Snap to the nearest screen edge so the bubble can dock on either side.
                        val center = x + buttonSize / 2
                        x = if (center < screenWidth / 2) 0 else (screenWidth - buttonSize).coerceAtLeast(0)
                        y = clampY(y)
                        params.x = x
                        params.y = y
                        updateLayout(view)
                        prefs.edit().putInt("x", x).putInt("y", y).apply()
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                        view.performClick()
                    }
                    return true
                }
            }
            return false
        }
    }

    /**
     * Original ANON SKY mark on the floating bubble: a crescent sky body on a tilted orbit,
     * a planet on the trail and a star point. White when active, subdued gray when passive.
     */
    private inner class OrbitBubbleView(context: Context) : View(context) {
        private var active = false
        private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF0D0D0D.toInt()
            style = Paint.Style.FILL
        }
        private val cutPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF0D0D0D.toInt()
            style = Paint.Style.FILL
        }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(2).toFloat()
        }
        private val orbitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(2).toFloat() * 0.75f
        }
        private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        fun setActive(value: Boolean) {
            if (active == value) return
            active = value
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val cx = w / 2f
            val cy = h / 2f
            val r = minOf(w, h) / 2f - dp(3)
            if (r <= 0f) return

            canvas.drawCircle(cx, cy, r, bodyPaint)
            val ink = if (active) 0xFFFFFFFF.toInt() else 0xFF7A7A7A.toInt()
            ringPaint.color = if (active) 0xFFFFFFFF.toInt() else 0xFF555555.toInt()
            canvas.drawCircle(cx, cy, r, ringPaint)

            // Orbit trail behind the sky body.
            orbitPaint.color = if (active) 0xCCFFFFFF.toInt() else 0x997A7A7A.toInt()
            val tilt = -24f
            val orbitRect = RectF(cx - r * 0.64f, cy - r * 0.34f, cx + r * 0.64f, cy + r * 0.34f)
            canvas.save()
            canvas.rotate(tilt, cx, cy)
            canvas.drawArc(orbitRect, 20f, 200f, false, orbitPaint)
            canvas.restore()

            // Crescent sky body.
            markPaint.color = ink
            canvas.drawCircle(cx - r * 0.03f, cy + r * 0.03f, r * 0.31f, markPaint)
            canvas.drawCircle(cx + r * 0.10f, cy - r * 0.10f, r * 0.27f, cutPaint)

            // Planet on the orbit trail.
            val orbitAngle = Math.toRadians(38.0)
            val ex = r * 0.64f * cos(orbitAngle).toFloat()
            val ey = r * 0.34f * sin(orbitAngle).toFloat()
            val rot = Math.toRadians(tilt.toDouble())
            val px = cx + (ex * cos(rot) - ey * sin(rot)).toFloat()
            val py = cy + (ex * sin(rot) + ey * cos(rot)).toFloat()
            canvas.drawCircle(px, py, r * 0.075f, markPaint)

            // Star point.
            canvas.drawCircle(cx - r * 0.42f, cy - r * 0.42f, r * 0.05f, markPaint)
        }
    }

    private companion object {
        const val TAG = "AnonSkyOverlay"
    }
}
