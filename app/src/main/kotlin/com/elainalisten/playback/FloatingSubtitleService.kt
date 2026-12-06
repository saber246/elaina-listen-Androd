package com.elainalisten.playback

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.edit
import com.elainalisten.R
import kotlin.math.roundToInt

class FloatingSubtitleService : Service() {
    private lateinit var windowManager: WindowManager
    private var root: LinearLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var textView: TextView? = null
    private var controls: LinearLayout? = null
    private var drag: DragListener? = null
    private val prefs by lazy { getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    private val subtitlePrefs by lazy { getSharedPreferences(SubtitleSettings.PREFS, Context.MODE_PRIVATE) }
    private var caption: String? = null
    private var readEnd = 0
    private var size = SubtitleSettings.DEFAULT_SIZE
    private var color = SubtitleColor.White
    private var locked = false
    private val handler = Handler(Looper.getMainLooper())
    private val permissionCheck = object : Runnable {
        override fun run() {
            if (!Settings.canDrawOverlays(this@FloatingSubtitleService)) removeOverlay()
            else if (root == null) show()
            handler.postDelayed(this, 900)
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WindowManager::class.java)
        handler.post(permissionCheck)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_UPDATE -> {
                caption = intent.getStringExtra(EXTRA_TEXT)?.takeUnless(String::isBlank)
                readEnd = intent.getIntExtra(EXTRA_READ_END, 0)
                size = intent.getIntExtra(EXTRA_SIZE, SubtitleSettings.DEFAULT_SIZE).coerceIn(SubtitleSettings.sizes)
                color = SubtitleColor.fromName(intent.getStringExtra(EXTRA_COLOR))
                // The tap on the overlay may have locked it after this intent was sent.
                setInteractionLocked(subtitlePrefs.getBoolean(SubtitleSettings.LOCKED, intent.getBooleanExtra(EXTRA_LOCKED, false)))
                show()
            }
            ACTION_SHOW_SETTINGS -> {
                if (!Settings.canDrawOverlays(this)) {
                    Toast.makeText(this, R.string.overlay_permission_hint, Toast.LENGTH_LONG).show()
                    val settingsIntent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(settingsIntent)
                }
            }
            ACTION_ENABLE -> {
                if (!Settings.canDrawOverlays(this)) {
                    Toast.makeText(this, R.string.overlay_permission_hint, Toast.LENGTH_LONG).show()
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            ACTION_CLOSE -> {
                close()
            }
        }
        if (!isEnabled()) stopSelf()
        return START_NOT_STICKY
    }

    private fun show() {
        val text = caption
        if (text == null || !isEnabled() || !Settings.canDrawOverlays(this)) {
            removeOverlay()
            return
        }
        if (root == null) createOverlay()
        val label = textView ?: return
        val highlight = if (color == SubtitleColor.Yellow) SubtitleColor.Cyan else SubtitleColor.Yellow
        label.setTextColor(color.argb)
        label.textSize = size.toFloat()
        label.text = SpannableString(text).apply {
            val end = readEnd.coerceIn(0, length)
            if (end > 0) setSpan(ForegroundColorSpan(highlight.argb), 0, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun createOverlay() {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(6), dp(10), dp(6))
        }
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = if (locked) View.INVISIBLE else View.VISIBLE
            addView(button(android.R.drawable.ic_lock_idle_lock, getString(R.string.player_subtitle_locked)) {
                subtitlePrefs.edit { putBoolean(SubtitleSettings.LOCKED, true) }
                setInteractionLocked(true)
            }, LinearLayout.LayoutParams(dp(34), dp(30)))
            addView(button(android.R.drawable.ic_menu_close_clear_cancel, getString(R.string.player_subtitle_close)) {
                close()
            }, LinearLayout.LayoutParams(dp(34), dp(30)))
        }
        val label = TextView(this).apply {
            typeface = Typeface.DEFAULT
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            setShadowLayer(3.5f, 0f, 1.5f, Color.BLACK)
            setPadding(dp(8), dp(1), dp(8), dp(1))
        }
        column.addView(buttons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(30)))
        column.addView(label, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE
        val screen = resources.displayMetrics
        val legacyPosition = !prefs.contains(KEY_CENTER_X) && prefs.contains(KEY_X)
        val layout = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            windowFlags(),
            android.graphics.PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = if (legacyPosition) prefs.getInt(KEY_X, 0) + (dp(330) - screen.widthPixels) / 2
                else prefs.getInt(KEY_CENTER_X, 0)
            y = prefs.getInt(KEY_Y, (screen.heightPixels * .85f).roundToInt())
        }
        try {
            windowManager.addView(column, layout)
        } catch (_: WindowManager.BadTokenException) {
            return
        } catch (_: SecurityException) {
            return
        }
        root = column
        params = layout
        textView = label
        controls = buttons
        drag = DragListener(column, layout)
        if (!locked) label.setOnTouchListener(drag)
    }

    private fun windowFlags(): Int {
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        return if (locked) flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else flags
    }

    private fun setInteractionLocked(value: Boolean) {
        if (locked == value) return
        locked = value
        drag?.active = false
        controls?.visibility = if (locked) View.INVISIBLE else View.VISIBLE
        textView?.setOnTouchListener(if (locked) null else drag)
        val view = root ?: return
        val layout = checkNotNull(params)
        layout.flags = windowFlags()
        windowManager.updateViewLayout(view, layout)
    }

    private inner class DragListener(private val view: View, private val layout: WindowManager.LayoutParams) : View.OnTouchListener {
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        var active = false
        override fun onTouch(v: View, event: MotionEvent): Boolean {
            if (locked) return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = layout.x
                    startY = layout.y
                    active = true
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!active) return false
                    layout.x = startX + (event.rawX - downX).roundToInt()
                    layout.y = startY + (event.rawY - downY).roundToInt()
                    windowManager.updateViewLayout(view, layout)
                    prefs.edit {
                        putInt(KEY_CENTER_X, layout.x)
                        putInt(KEY_Y, layout.y)
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    active = false
                    return true
                }
            }
            return false
        }
    }

    private fun button(icon: Int, description: String, action: () -> Unit) = ImageButton(this).apply {
        setImageResource(icon)
        contentDescription = description
        setColorFilter(Color.WHITE)
        background = null
        setOnClickListener { action() }
    }

    private fun close() {
        prefs.edit {
            putBoolean(KEY_CLOSED, true)
            putBoolean(KEY_ENABLED, false)
        }
        removeOverlay()
        stopSelf()
    }

    private fun isEnabled() = prefs.getBoolean(KEY_ENABLED, false) && !prefs.getBoolean(KEY_CLOSED, false)
    private fun removeOverlay() {
        root?.let { runCatching { windowManager.removeViewImmediate(it) } }
        root = null
        params = null
        textView = null
        controls = null
        drag = null
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() { handler.removeCallbacks(permissionCheck); removeOverlay(); super.onDestroy() }

    companion object {
        const val ACTION_UPDATE = "com.elainalisten.FLOATING_SUBTITLE_UPDATE"
        const val ACTION_ENABLE = "com.elainalisten.FLOATING_SUBTITLE_ENABLE"
        const val ACTION_SHOW_SETTINGS = "com.elainalisten.FLOATING_SUBTITLE_SETTINGS"
        const val ACTION_CLOSE = "com.elainalisten.FLOATING_SUBTITLE_CLOSE"
        const val EXTRA_LOCKED = "locked"
        const val EXTRA_TEXT = "text"
        const val EXTRA_READ_END = "read_end"
        const val EXTRA_SIZE = "size"
        const val EXTRA_COLOR = "color"
        const val PREFS = "floating_subtitle"
        const val KEY_CLOSED = "closed"
        const val KEY_ENABLED = "enabled"
        const val KEY_X = "x"
        const val KEY_CENTER_X = "center_x"
        const val KEY_Y = "y"

        fun requestEnable(context: Context) {
            context.startOverlayService(Intent(context, FloatingSubtitleService::class.java).setAction(ACTION_ENABLE))
        }
    }
}

internal fun Context.startOverlayService(intent: Intent) {
    startService(intent)
}
