package com.catatan.floating

import android.content.Context
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.FrameLayout

/**
 * Root view panel catatan. Menangkap:
 *  - sentuhan di luar panel (ACTION_OUTSIDE) -> kembalikan fokus ke aplikasi di bawah
 *  - tombol Back saat sedang mengetik -> sama
 */
class PanelLayout @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    var onOutsideTouch: (() -> Unit)? = null
    var onBackPressed: (() -> Unit)? = null

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            onOutsideTouch?.invoke()
            return false
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP) onBackPressed?.invoke()
            return true
        }
        return super.dispatchKeyEvent(event)
    }
}
