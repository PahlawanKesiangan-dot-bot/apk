package com.catatan.floating

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import java.io.File
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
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
        private const val KEY_URL = "last_url"

        /** JS: ambil judul, alamat, dan semua teks yang terlihat di halaman. */
        private const val EXTRACT_JS = """
            (function() {
              var t = document.body ? document.body.innerText : '';
              return JSON.stringify({title: document.title || '', url: location.href, text: t || ''});
            })();
        """
    }

    private data class PageText(val title: String, val url: String, val text: String)

    private lateinit var wm: WindowManager
    private lateinit var prefs: SharedPreferences
    private val handler = Handler(Looper.getMainLooper())

    private var bubble: View? = null
    private var panel: PanelLayout? = null
    private lateinit var bubbleParams: WindowManager.LayoutParams
    private lateinit var panelParams: WindowManager.LayoutParams
    private lateinit var noteText: EditText
    private lateinit var status: TextView

    // Tab web
    private lateinit var webContainer: View
    private lateinit var webView: WebView
    private lateinit var urlField: EditText
    private lateinit var progress: ProgressBar
    private lateinit var tabNote: View
    private lateinit var tabWeb: View
    private lateinit var tabDefault: View
    private lateinit var defaultContainer: View
    private lateinit var defaultPages: LinearLayout
    private var defaultLoaded = false
    private var webLoaded = false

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
        if (::webView.isInitialized) webView.destroy()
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

        // Ketuk kolom teks -> baru panel boleh menerima keyboard
        noteText.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_UP && !typing) enterTypingMode(noteText)
            false
        }

        // Ketuk di luar / tombol Back -> fokus kembali ke aplikasi di bawah (mis. Brave)
        p.onOutsideTouch = { if (typing) exitTypingMode() }
        p.onBackPressed = {
            if (webContainer.visibility == View.VISIBLE && webView.canGoBack()) webView.goBack()
            else exitTypingMode()
        }

        p.findViewById<View>(R.id.header).setOnTouchListener(
            DragListener(panelParams, onClick = null) { savePanelGeometry() }
        )
        p.findViewById<View>(R.id.btnMinimize).setOnClickListener { showBubble() }
        p.findViewById<View>(R.id.btnClose).setOnClickListener { stopSelf() }
        p.findViewById<View>(R.id.resizeHandle).setOnTouchListener(ResizeListener())

        tabNote = p.findViewById(R.id.tabNote)
        tabWeb = p.findViewById(R.id.tabWeb)
        tabNote.setOnClickListener { showNoteTab() }
        tabWeb.setOnClickListener { showWebTab() }
        tabDefault = p.findViewById(R.id.tabDefault)
        defaultContainer = p.findViewById(R.id.defaultContainer)
        defaultPages = p.findViewById(R.id.defaultPages)
        tabDefault.setOnClickListener { showDefaultTab() }

        setupWeb(p)
        panel = p
        showNoteTab()
    }

    // ---------------- Tab Web ----------------

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun setupWeb(p: View) {
        webContainer = p.findViewById(R.id.webContainer)
        webView = p.findViewById(R.id.webView)
        urlField = p.findViewById(R.id.urlField)
        progress = p.findViewById(R.id.progress)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val scheme = request.url.scheme ?: return false
                return scheme != "http" && scheme != "https"   // abaikan intent://, tel:, dll.
            }
            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                urlField.setText(url)
            }
            override fun onPageFinished(view: WebView, url: String) {
                urlField.setText(url)
                prefs.edit().putString(KEY_URL, url).apply()
                status.text = view.title ?: url
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                progress.progress = newProgress
                progress.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
            }
        }
        // Menyentuh halaman web membuat panel bisa difokus (untuk kolom isian di situs)
        webView.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_UP && !typing) enterTypingMode(null)
            false
        }

        urlField.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_UP && !typing) enterTypingMode(urlField)
            false
        }
        urlField.setOnEditorActionListener { _, actionId, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_GO || enter) { openUrl(); true } else false
        }
        p.findViewById<View>(R.id.btnGo).setOnClickListener { openUrl() }
        p.findViewById<View>(R.id.btnBack).setOnClickListener {
            if (webView.canGoBack()) webView.goBack()
        }

        p.findViewById<View>(R.id.exNote).setOnClickListener { extract { exportToNote(it) } }
        p.findViewById<View>(R.id.exCopy).setOnClickListener { extract { exportToClipboard(it) } }
        p.findViewById<View>(R.id.exSave).setOnClickListener { extract { exportToFile(it) } }
        p.findViewById<View>(R.id.exShare).setOnClickListener { extract { exportShare(it) } }
    }

    private fun selectTab(tab: View, content: View) {
        if (typing) exitTypingMode()
        for (t in listOf(tabNote, tabWeb, tabDefault)) t.isSelected = t === tab
        for (c in listOf(noteText, webContainer, defaultContainer))
            c.visibility = if (c === content) View.VISIBLE else View.GONE
    }

    private fun showNoteTab() {
        selectTab(tabNote, noteText)
        status.text = "Tersimpan otomatis"
    }

    private fun showDefaultTab() {
        selectTab(tabDefault, defaultContainer)
        ensureBigPanel()
        status.text = "Daftar Soal · Topik 9 BJW 1"
        if (defaultLoaded) return
        defaultLoaded = true
        val files = (assets.list("default") ?: emptyArray())
            .sortedBy { it.substringAfter("hal_").substringBefore(".").toIntOrNull() ?: 0 }
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
        for (f in files) {
            val bmp = assets.open("default/$f").use { BitmapFactory.decodeStream(it, null, opts) } ?: continue
            val iv = ImageView(this).apply {
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageBitmap(bmp)
            }
            defaultPages.addView(iv, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) })
        }
    }

    private fun showWebTab() {
        selectTab(tabWeb, webContainer)
        ensureBigPanel()
        if (!webLoaded) {
            webLoaded = true
            val last = prefs.getString(KEY_URL, null)
            if (last != null) webView.loadUrl(last) else status.text = "Ketik alamat website lalu ketuk Buka"
        }
    }

    /** Halaman web / soal butuh ruang lebih: perbesar panel jika masih kecil */
    private fun ensureBigPanel() {
        val minW = dp(320); val minH = dp(460)
        if (panelParams.width < minW || panelParams.height < minH) {
            panelParams.width = max(panelParams.width, minW)
            panelParams.height = max(panelParams.height, minH)
            panel?.let { if (it.isAttachedToWindow) wm.updateViewLayout(it, panelParams) }
            savePanelGeometry()
        }
    }

    private fun openUrl() {
        val input = urlField.text.toString().trim()
        if (input.isEmpty()) return
        val url = when {
            input.startsWith("http://") || input.startsWith("https://") -> input
            !input.contains(' ') && input.contains('.') -> "https://$input"
            else -> "https://www.google.com/search?q=" + URLEncoder.encode(input, "UTF-8")
        }
        webView.loadUrl(url)
        webView.requestFocus()
        hideKeyboard()
    }

    /** Jalankan JS untuk mengambil semua teks halaman, lalu teruskan hasilnya. */
    private fun extract(then: (PageText) -> Unit) {
        if (webView.url.isNullOrEmpty()) {
            toast("Buka sebuah website dulu"); return
        }
        status.text = "Mengambil teks…"
        webView.evaluateJavascript(EXTRACT_JS) { raw ->
            try {
                // Hasil evaluateJavascript berupa string JSON; buka dua lapis
                val json = JSONArray("[$raw]").getString(0)
                val o = org.json.JSONObject(json)
                val page = PageText(
                    o.optString("title"), o.optString("url"),
                    o.optString("text").replace(Regex("\n{3,}"), "\n\n").trim()
                )
                if (page.text.isEmpty()) { toast("Tidak ada teks di halaman ini"); status.text = ""; return@evaluateJavascript }
                then(page)
            } catch (e: Exception) {
                toast("Gagal mengambil teks: ${e.message}")
                status.text = ""
            }
        }
    }

    private fun formatPage(p: PageText) = buildString {
        if (p.title.isNotEmpty()) append(p.title).append('\n')
        append(p.url).append("\n\n")
        append(p.text)
    }

    private fun exportToNote(p: PageText) {
        val current = noteText.text.toString()
        val block = "──── ${p.title.ifEmpty { p.url }} ────\n${formatPage(p)}\n"
        noteText.setText(if (current.isBlank()) block else "$current\n\n$block")
        saveNote()
        showNoteTab()
        noteText.setSelection(noteText.text.length)
        toast("Teks halaman ditambahkan ke catatan (${p.text.length} karakter)")
    }

    private fun exportToClipboard(p: PageText) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(p.title, formatPage(p)))
        status.text = "Disalin ke clipboard (${p.text.length} karakter)"
        if (Build.VERSION.SDK_INT < 33) toast("Teks disalin")
    }

    private fun exportToFile(p: PageText) {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val base = p.title.ifEmpty { Uri.parse(p.url).host ?: "halaman" }
            .replace(Regex("[^\\p{L}\\p{N} ._-]"), "").trim().take(60).ifEmpty { "halaman" }
        val name = "$base $stamp.txt"
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/CatatanMelayang")
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("tidak bisa membuat file")
                contentResolver.openOutputStream(uri)!!.use { it.write(formatPage(p).toByteArray()) }
                toast("Tersimpan: Download/CatatanMelayang/$name")
            } else {
                val dir = File(getExternalFilesDir(null), "ekspor").apply { mkdirs() }
                val f = File(dir, name)
                f.writeText(formatPage(p))
                toast("Tersimpan: ${f.absolutePath}")
            }
            status.text = "File .txt tersimpan"
        } catch (e: Exception) {
            toast("Gagal menyimpan: ${e.message}")
        }
    }

    private fun exportShare(p: PageText) {
        if (typing) exitTypingMode()
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, p.title)
            putExtra(Intent.EXTRA_TEXT, formatPage(p))
        }
        startActivity(Intent.createChooser(send, "Bagikan teks halaman")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        showBubble()   // kecilkan panel supaya layar berbagi terlihat
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    // ---------------- Fokus & keyboard ----------------

    private fun enterTypingMode(field: EditText?) {
        typing = true
        panelParams.flags = panelParams.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        panel?.let { if (it.isAttachedToWindow) wm.updateViewLayout(it, panelParams) }
        if (field != null) {
            handler.postDelayed({
                field.requestFocus()
                (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                    .showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
            }, 80)
        }
    }

    private fun hideKeyboard() {
        val token = panel?.windowToken ?: return
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(token, 0)
    }

    private fun exitTypingMode() {
        typing = false
        hideKeyboard()
        noteText.clearFocus()
        if (::urlField.isInitialized) urlField.clearFocus()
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
        if (noteText.visibility == View.VISIBLE) status.text = "Tersimpan otomatis"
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
