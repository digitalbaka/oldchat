package com.oldchat.tv.ui

import android.content.Context
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog

/**
 * ProgressDialog 的等价替代（ProgressDialog 自 API 26 起废弃，且没有非废弃的同类控件）。
 * 用 AlertDialog + 文案 + 进度条实现，保留原用法：不可取消、可更新文案、可显示横向进度。
 */
class ProgressDialogCompat(context: Context) {

    private val messageView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
    }

    private val progressBar = ProgressBar(
        context,
        null,
        android.R.attr.progressBarStyleHorizontal
    ).apply {
        isIndeterminate = true
    }

    private val dialog: AlertDialog = AlertDialog.Builder(context)
        .setView(
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                val pad = (context.resources.displayMetrics.density * 24).toInt()
                setPadding(pad, pad, pad, pad)
                addView(
                    messageView,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
                addView(
                    progressBar,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        topMargin = (context.resources.displayMetrics.density * 12).toInt()
                    }
                )
            }
        )
        .setCancelable(false)
        .create()

    fun setMessage(message: CharSequence) {
        messageView.text = message
    }

    /** true 为横向进度条，false（默认）为转圈等待。 */
    fun setHorizontal(horizontal: Boolean) {
        progressBar.isIndeterminate = !horizontal
    }

    fun setMax(max: Int) {
        progressBar.max = max
    }

    var progress: Int
        get() = progressBar.progress
        set(value) {
            progressBar.progress = value
        }

    fun show() {
        if (!dialog.isShowing) dialog.show()
    }

    fun dismiss() {
        if (dialog.isShowing) dialog.dismiss()
    }
}
