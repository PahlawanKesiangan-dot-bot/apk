package com.catatan.floating

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max

class FloatingNoteService : Service() {

    companion object {
        const val ACTION_STOP = "com.catatan.floating.STOP"
        const val ACTION_TOGGLE = "com.catatan.floating.TOGGLE"
        private const val CHANNEL_ID = "floating_note"
        private const val NOTIF_ID = 1
        private const val PREFS = "notes"
        private const val KEY_NOTE = "note"
    }

    private lateinit var wm: WindowManager
    private lateinit var prefs: android.content.SharedPreferences
    private val handler = Handler(Looper.getMainLooper())

    private var bubble: View? = null
    private var panel: PanelLayout? = null
    private lateinit var bubbleParams: WindowManager.LayoutParams
    private lateinit var panelParams: WindowManager.LayoutParams
    private lateinit var noteText: EditText
    private lateinit var status: TextView

    /** true = panel sedang bisa menerima keyboard (aplikasi di bawah kehilangan fokus sementara) */
    private var typing = false

    private val saveRunnable = Runnable { saveNote() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        startInForeground()
        if (!Settings.canDrawOverlays(this)) { stopSelf(); return }
        createBubble()
        createPanel()
        showBubble()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopSelf()
            ACTION_TOGGLE -> if (panel?.isAttachedToWindow == true) showBubble() else showPanel()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        saveNote()
        bubble?.let { if (it.isAttachedToWindow) wm.removeView(it) }
        panel?.let { if (it.isAttachedToWindow) wm.removeView(it) }
        super.onDestroy()
    }

    // ---------------- Notification ----------------

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Catatan melayang", NotificationManager.IMPORTANCE_LOW)
        )
        val piFlags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val toggle = PendingIntent.getService(
            this, 1, Intent(this, FloatingNoteService::class.java).setAction(ACTION_TOGGLE), piFlags
        )
        val stop = PendingIntent.getService(
            this, 2, Intent(this, FloatingNoteService::class.java).setAction(ACTION_STOP), piFlags
        )
        val n: Notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_note)
            .setContentTitle("Catatan melayang aktif")
            .setContentText("Ketuk untuk buka/tutup catatan")
            .setContentIntent(toggle)
            .addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?, "Tutup", stop).build())
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    // ---------------- Bubble ----------------

    private fun baseFlags() =
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or          // jangan ambil fokus/keyboard
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or    // sentuhan di luar diteruskan ke app bawah
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    @SuppressLint("ClickableViewAccessibility", "InflateParams")
    private fun createBubble() {
        val v = LayoutInflater.from(this).inflate(R.layout.bubble, null)
        bubbleParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            baseFlags(),
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt("bx", resources.displayMetrics.widthPixels - dp(72))
            y = prefs.getInt("by", dp(200))
        }
        v.setOnTouchListener(DragListener(bubbleParams, onClick = { showPanel() }) {
            prefs.edit().putInt("bx", bubbleParams.x).putInt("by", bubbleParams.y).apply()
        })
        bubble = v
    }

    // ---------------- Panel ----------------

    @SuppressLint("ClickableViewAccessibility", "InflateParams")
    private fun createPanel() {
        val p = LayoutInflater.from(this).inflate(R.layout.panel, null) as PanelLayout
        val dm = resources.displayMetrics
        panelParams = WindowManager.LayoutParams(
            prefs.getInt("pw", dp(290)),
            prefs.getInt("ph", dp(320)),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            baseFlags(),
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt("px", (dm.widthPixels - dp(290)) / 2)
            y = prefs.getInt("py", dp(120))
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }

        noteText = p.findViewById(R.id.noteText)
        status = p.findViewById(R.id.status)
        noteText.setText(prefs.getString(KEY_NOTE, ""))
        status.text = "Tersimpan otomatis"

        noteText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                status.text = "Menyimpan…"
                handler.removeCallbacks(saveRunnable)
                handler.postDelayed(saveRunnable, 500)
            }
        })

        // Ketuk area teks -> baru panel boleh menerima keyboard
        noteText.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_UP && !typing) enterTypingMode()
            false
        }

        // Ketuk di luar / tombol Back -> fokus kembali ke aplikasi di bawah (mis. Brave)
        p.onOutsideTouch = { if (typing) exitTypingMode() }
        p.onBackPressed = { exitTypingMode() }

        p.findViewById<View>(R.id.header).setOnTouchListener(
            DragListener(panelParams, onClick = null) { savePanelGeometry() }
        )
        p.findViewById<View>(R.id.btnMinimize).setOnClickListener { showBubble() }
        p.findViewById<View>(R.id.btnClose).setOnClickListener { stopSelf() }
        p.findViewById<View>(R.id.resizeHandle).setOnTouchListener(ResizeListener())

        panel = p
    }

    private fun enterTypingMode() {
        typing = true
        panelParams.flags = panelParams.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        panel?.let { wm.updateViewLayout(it, panelParams) }
        handler.postDelayed({
            noteText.requestFocus()
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .showSoftInput(noteText, InputMethodManager.SHOW_IMPLICIT)
        }, 80)
    }

    private fun exitTypingMode() {
        typing = false
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(noteText.windowToken, 0)
        noteText.clearFocus()
        panelParams.flags = panelParams.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        panel?.let { if (it.isAttachedToWindow) wm.updateViewLayout(it, panelParams) }
        saveNote()
    }

    private fun showPanel() {
        bubble?.let { if (it.isAttachedToWindow) wm.removeView(it) }
        panel?.let { if (!it.isAttachedToWindow) wm.addView(it, panelParams) }
    }

    private fun showBubble() {
        panel?.let {
            if (it.isAttachedToWindow) {
                if (typing) exitTypingMode()
                wm.removeView(it)
            }
        }
        bubble?.let { if (!it.isAttachedToWindow) wm.addView(it, bubbleParams) }
    }

    private fun saveNote() {
        if (!::noteText.isInitialized) return
        prefs.edit().putString(KEY_NOTE, noteText.text.toString()).apply()
        status.text = "Tersimpan otomatis"
    }

    private fun savePanelGeometry() {
        prefs.edit()
            .putInt("px", panelParams.x).putInt("py", panelParams.y)
            .putInt("pw", panelParams.width).putInt("ph", panelParams.height)
            .apply()
    }

    // ---------------- Touch helpers ----------------

    /** Geser jendela overlay; jika tidak digeser dianggap klik. */
    private inner class DragListener(
        private val params: WindowManager.LayoutParams,
        private val onClick: (() -> Unit)?,
        private val onDragEnd: () -> Unit
    ) : View.OnTouchListener {
        private var startX = 0; private var startY = 0
        private var touchX = 0f; private var touchY = 0f
        private var moved = false
        private val slop = ViewConfiguration.get(this@FloatingNoteService).scaledTouchSlop

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            val target = if (v === bubble) v else panel ?: return false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x; startY = params.y
                    touchX = e.rawX; touchY = e.rawY; moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - touchX; val dy = e.rawY - touchY
                    if (!moved && (abs(dx) > slop || abs(dy) > slop)) moved = true
                    if (moved) {
                        params.x = startX + dx.toInt()
                        params.y = startY + dy.toInt()
                        if (target.isAttachedToWindow) wm.updateViewLayout(target, params)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) onDragEnd() else onClick?.invoke()
                }
            }
            return true
        }
    }

    /** Ubah ukuran panel dari pojok kanan bawah. */
    private inner class ResizeListener : View.OnTouchListener {
        private var startW = 0; private var startH = 0
        private var touchX = 0f; private var touchY = 0f

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startW = panelParams.width; startH = panelParams.height
                    touchX = e.rawX; touchY = e.rawY
                }
                MotionEvent.ACTION_MOVE -> {
                    panelParams.width = max(dp(180), startW + (e.rawX - touchX).toInt())
                    panelParams.height = max(dp(140), startH + (e.rawY - touchY).toInt())
                    panel?.let { if (it.isAttachedToWindow) wm.updateViewLayout(it, panelParams) }
                }
                MotionEvent.ACTION_UP -> savePanelGeometry()
            }
            return true
        }
    }
}
