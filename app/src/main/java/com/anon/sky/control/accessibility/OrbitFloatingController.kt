package com.anon.sky.control.accessibility

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.abs

/**
 * Minimal ORBIT CORE floating controller. Uses the accessibility overlay window,
 * so it is available only while the user has explicitly enabled ANON SKY's
 * accessibility service in Android settings.
 */
internal class OrbitFloatingController(
    context: Context,
    private val onMicToggle: () -> Unit,
    private val onStop: () -> Unit,
    private val onRun: () -> Unit
) {
    private val appContext = context.applicationContext
    private val windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val prefs = appContext.getSharedPreferences("anon_sky_orbit", Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private val density = appContext.resources.displayMetrics.density
    private val buttonSize = dp(64)
    private val menuWidth = dp(228)
    private val menuHeight = dp(246)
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

    private fun dp(value: Int) = (value * density).toInt()

    fun show() {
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
            contentDescription = "ANON SKY ORBIT CORE"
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

    fun destroy() {
        idleTask?.let(handler::removeCallbacks)
        idleTask = null
        closeMenu()
        buttonView?.let { runCatching { windowManager.removeView(it) } }
        buttonView = null
    }

    fun setMicEnabled(enabled: Boolean) {
        micEnabled = enabled
        refreshMenu()
    }

    private fun buttonParams() = WindowManager.LayoutParams(
        buttonSize, buttonSize,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        this@OrbitFloatingController.x.let { x = it }
        this@OrbitFloatingController.y.let { y = it }
    }

    private fun toggleMenu() {
        if (menuOpen) closeMenu() else openMenu()
        buttonView?.alpha = if (menuOpen) 1f else opacity / 100f
        scheduleIdle()
    }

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
            micEnabled = !micEnabled
            onMicToggle()
            refreshMenu()
        })
        menu.addView(menuAction("Durdur") {
            onStop()
            closeMenu()
        })
        menu.addView(menuAction("Çalıştır") {
            onRun()
            closeMenu()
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
            this.x = if (showOnLeft) (x - menuWidth + buttonSize).coerceAtLeast(0)
                else (x + buttonSize).coerceAtMost(screenWidth - menuWidth)
            this.y = y.coerceIn(dp(8), screenHeight - menuHeight - dp(8))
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
        handler.postDelayed(task, 2800)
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
