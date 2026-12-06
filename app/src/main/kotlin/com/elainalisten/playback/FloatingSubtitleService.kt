package com.elainalisten.playback

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import com.elainalisten.R
import kotlin.math.hypot
import kotlin.math.roundToInt

class FloatingSubtitleService : Service() {
    private lateinit var windowManager: WindowManager
    private var root: LinearLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var textView: TextView? = null
    private var nextTextView: TextView? = null
    private var captions: LinearLayout? = null
    private var controls: LinearLayout? = null
    private var unlockButton: ImageButton? = null
    private var colorButtons = emptyList<View>()
    private var controlsExpanded = false
    private val prefs by lazy { getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    private val subtitlePrefs by lazy { getSharedPreferences(SubtitleSettings.PREFS, Context.MODE_PRIVATE) }
    private var caption: String? = null
    private var nextCaption: String? = null
    private var readEnd = 0
    private var locked = false
    private val handler = Handler(Looper.getMainLooper())
    private val permissionCheck = object : Runnable {
        override fun run() {
            if (!isEnabled() || !Settings.canDrawOverlays(this@FloatingSubtitleService)) removeOverlay()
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
                nextCaption = intent.getStringExtra(EXTRA_NEXT_TEXT)?.takeUnless(String::isBlank)
                readEnd = intent.getIntExtra(EXTRA_READ_END, 0)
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
                show()
            }
            ACTION_CLOSE -> {
                close()
            }
        }
        if (!isEnabled()) stopSelf()
        return START_NOT_STICKY
    }

    private fun show() {
        if (!isEnabled() || !Settings.canDrawOverlays(this)) {
            removeOverlay()
            return
        }
        val settings = SubtitleSettings.read(subtitlePrefs)
        val lockChanged = locked != settings.locked
        if (lockChanged && !settings.locked) controlsExpanded = true
        locked = settings.locked
        if (root == null) createOverlay()
        val label = textView ?: return
        val highlight = if (settings.color == SubtitleColor.Yellow) SubtitleColor.Cyan else SubtitleColor.Yellow
        label.setTextColor(settings.color.argb)
        label.textSize = settings.size.toFloat()
        label.text = caption?.let { text ->
            SpannableString(text).apply {
                val end = readEnd.coerceIn(0, length)
                if (end > 0) setSpan(ForegroundColorSpan(highlight.argb), 0, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        } ?: "…"
        nextTextView?.apply {
            setTextColor(settings.color.argb)
            textSize = settings.size.toFloat()
            text = nextCaption
            visibility = if (nextCaption == null) View.GONE else View.VISIBLE
        }
        colorButtons.forEachIndexed { index, button ->
            val color = SubtitleColor.entries[index]
            val selected = color == settings.color
            if (button.isSelected != selected) updateSwatch(button, color, selected)
        }
        if (lockChanged) {
            updateControls()
            val layout = checkNotNull(params)
            layout.flags = windowFlags()
            layout.alpha = captionWindowAlpha()
            windowManager.updateViewLayout(checkNotNull(root), layout)
        }
        if (locked) showUnlockButton() else removeUnlockButton()
    }

    private fun createOverlay() {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(4), dp(6), dp(4), dp(6))
            background = roundedBackground(0xE6222222.toInt())
        }
        val label = subtitleLabel()
        val nextLabel = subtitleLabel()
        val captionGroup = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(label, fullWidth())
            addView(nextLabel, fullWidth())
            setOnClickListener {
                if (!locked) {
                    controlsExpanded = !controlsExpanded
                    updateControls()
                }
            }
        }
        column.addView(captionGroup, fullWidth())
        val swatches = SubtitleColor.entries.map { color ->
            View(this).apply {
                contentDescription = getString(color.label)
                updateSwatch(this, color, false)
                setOnClickListener {
                    subtitlePrefs.edit { putString(SubtitleSettings.COLOR, color.name) }
                    show()
                }
            }
        }
        val buttons = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            for (swatch in swatches) addView(swatch, controlWidth())
            addView(sizeButton("1+", R.string.floating_subtitle_increase_size, 1), controlWidth())
            addView(sizeButton("1−", R.string.floating_subtitle_decrease_size, -1), controlWidth())
            addView(button(android.R.drawable.ic_lock_idle_lock, R.string.player_subtitle_locked) {
                setLocked(true)
            }, controlWidth())
            addView(button(android.R.drawable.ic_menu_close_clear_cancel, R.string.player_subtitle_close, ::close),
                controlWidth())
        }
        column.addView(buttons, fullWidth())
        val screenWidth = screenWidth()
        val legacyPosition = !prefs.contains(KEY_CENTER_X) && prefs.contains(KEY_X)
        val layout = overlayLayout((screenWidth * .85f).roundToInt(), LinearLayout.LayoutParams.WRAP_CONTENT,
            windowFlags()).apply {
            alpha = captionWindowAlpha()
            x = if (legacyPosition) prefs.getInt(KEY_X, 0) + (dp(330) - screenWidth) / 2
                else prefs.getInt(KEY_CENTER_X, 0)
            y = prefs.getInt(KEY_Y, (resources.displayMetrics.heightPixels * .85f).roundToInt())
        }
        if (!addOverlay(column, layout)) return
        root = column
        params = layout
        captions = captionGroup
        textView = label
        nextTextView = nextLabel
        controls = buttons
        colorButtons = swatches
        captionGroup.setOnTouchListener(DragListener(column, layout))
        updateControls()
        column.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (locked && root === column) showUnlockButton()
        }
    }

    private fun subtitleLabel() = TextView(this).apply {
        gravity = Gravity.CENTER
        setShadowLayer(3.5f, 0f, 1.5f, Color.BLACK)
        setPadding(dp(8), dp(1), dp(8), dp(1))
    }

    private fun fullWidth() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
    )

    private fun controlWidth() = LinearLayout.LayoutParams(0, dp(40), 1f)

    private fun updateControls() {
        controls?.visibility = if (!locked && controlsExpanded) View.VISIBLE else View.GONE
        val group = captions ?: return
        group.isClickable = !locked
        val description = if (controlsExpanded) R.string.floating_subtitle_collapse_controls
            else R.string.floating_subtitle_expand_controls
        val action = AccessibilityActionCompat.ACTION_CLICK
        if (locked) ViewCompat.removeAccessibilityAction(group, action.id)
        else ViewCompat.replaceAccessibilityAction(group, action, getString(description), null)
    }

    private fun updateSwatch(view: View, color: SubtitleColor, selected: Boolean) {
        view.isSelected = selected
        val circle = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color.argb)
            if (selected) setStroke(dp(2), 0xFF457EFF.toInt())
        }
        view.background = LayerDrawable(arrayOf(circle)).apply {
            setLayerGravity(0, Gravity.CENTER)
            val diameter = dp(if (selected) 22 else 17)
            setLayerSize(0, diameter, diameter)
        }
    }

    private fun sizeButton(label: String, description: Int, delta: Int) = TextView(this).apply {
        text = label
        contentDescription = getString(description)
        textSize = 14f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        setOnClickListener {
            val size = SubtitleSettings.read(subtitlePrefs).size
            val adjusted = (size + delta).coerceIn(SubtitleSettings.sizes)
            if (adjusted != size) {
                subtitlePrefs.edit { putInt(SubtitleSettings.SIZE, adjusted) }
                show()
            }
        }
    }

    private fun setLocked(value: Boolean) {
        subtitlePrefs.edit { putBoolean(SubtitleSettings.LOCKED, value) }
        show()
    }

    private fun screenWidth(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        windowManager.currentWindowMetrics.bounds.width()
    } else resources.displayMetrics.widthPixels

    private fun overlayLayout(width: Int, height: Int, flags: Int) = WindowManager.LayoutParams(
        width, height, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, flags, PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
    }

    private fun addOverlay(view: View, layout: WindowManager.LayoutParams): Boolean = try {
        windowManager.addView(view, layout)
        true
    } catch (_: WindowManager.BadTokenException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private fun windowFlags(): Int {
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        return if (locked) flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else flags
    }

    // Android 12+ limits the opacity of overlays that let touches pass through.
    private fun captionWindowAlpha() = if (locked) .78f else 1f

    private fun showUnlockButton() {
        val column = root ?: return
        val captionLayout = params ?: return
        if (!column.isLaidOut) return
        val size = dp(40)
        val location = IntArray(2)
        column.getLocationOnScreen(location)
        val width = screenWidth()
        val left = (location[0] + column.width - size).coerceIn(0, (width - size).coerceAtLeast(0))
        val x = left - (width - size) / 2
        val y = if (location[1] >= size) location[1] - size else location[1] + column.height
        val existing = unlockButton
        if (existing == null) {
            // A separate touchable window keeps the lock clickable while the caption passes touches through.
            val layout = overlayLayout(size, size, captionLayout.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv())
                .apply {
                    this.x = x
                    this.y = y
                }
            val unlock = button(android.R.drawable.ic_lock_idle_lock, R.string.floating_subtitle_unlock) {
                setLocked(false)
            }.apply { background = roundedBackground(0xE6222222.toInt()) }
            if (addOverlay(unlock, layout)) unlockButton = unlock
        } else {
            val layout = existing.layoutParams as WindowManager.LayoutParams
            if (layout.x != x || layout.y != y) {
                layout.x = x
                layout.y = y
                windowManager.updateViewLayout(existing, layout)
            }
        }
    }

    private fun removeUnlockButton() {
        unlockButton?.let { runCatching { windowManager.removeViewImmediate(it) } }
        unlockButton = null
    }

    private inner class DragListener(private val view: View, private val layout: WindowManager.LayoutParams) : View.OnTouchListener {
        private val touchSlop = ViewConfiguration.get(this@FloatingSubtitleService).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var dragging = false

        override fun onTouch(v: View, event: MotionEvent): Boolean {
            if (locked) return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = layout.x
                    startY = layout.y
                    dragging = false
                }
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (hypot(dx, dy) >= touchSlop) dragging = true
                    if (dragging) {
                        layout.x = startX + dx.roundToInt()
                        layout.y = startY + dy.roundToInt()
                        windowManager.updateViewLayout(view, layout)
                        if (event.actionMasked == MotionEvent.ACTION_UP) savePosition()
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                        v.performClick()
                    }
                }
                MotionEvent.ACTION_CANCEL -> if (dragging) savePosition()
                else -> return false
            }
            return true
        }

        private fun savePosition() {
            prefs.edit {
                putInt(KEY_CENTER_X, layout.x)
                putInt(KEY_Y, layout.y)
            }
        }
    }

    private fun roundedBackground(color: Int) = GradientDrawable().apply {
        cornerRadius = dp(10).toFloat()
        setColor(color)
    }

    private fun button(icon: Int, description: Int, action: () -> Unit) = ImageButton(this).apply {
        setImageResource(icon)
        contentDescription = getString(description)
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
        removeUnlockButton()
        root?.let { runCatching { windowManager.removeViewImmediate(it) } }
        root = null
        params = null
        textView = null
        nextTextView = null
        captions = null
        controls = null
        colorButtons = emptyList()
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        removeOverlay()
        show()
    }

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() { handler.removeCallbacks(permissionCheck); removeOverlay(); super.onDestroy() }

    companion object {
        const val ACTION_UPDATE = "com.elainalisten.FLOATING_SUBTITLE_UPDATE"
        const val ACTION_ENABLE = "com.elainalisten.FLOATING_SUBTITLE_ENABLE"
        const val ACTION_SHOW_SETTINGS = "com.elainalisten.FLOATING_SUBTITLE_SETTINGS"
        const val ACTION_CLOSE = "com.elainalisten.FLOATING_SUBTITLE_CLOSE"
        const val EXTRA_LOCKED = "locked"
        const val EXTRA_TEXT = "text"
        const val EXTRA_NEXT_TEXT = "next_text"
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
