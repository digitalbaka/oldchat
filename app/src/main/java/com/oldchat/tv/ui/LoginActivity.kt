package com.oldchat.tv.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.oldchat.tv.BuildConfig
import com.oldchat.tv.data.Api
import com.oldchat.tv.data.ApiException
import com.oldchat.tv.data.Session
import com.oldchat.tv.data.SyncEngine
import com.oldchat.tv.databinding.ActivityLoginBinding
import com.oldchat.tv.databinding.DialogQrBinding
import com.oldchat.tv.qr.QrBridge
import com.oldchat.tv.qr.QrUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LoginActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLoginBinding

    /** 扫码登录用：弹窗与服务 key，关闭弹窗即注销 */
    private var qrDialog: AlertDialog? = null
    private var qrKey: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Session.isLoggedIn) {
            openMain()
            return
        }
        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.tvVersion.text = "v${BuildConfig.VERSION_NAME}"
        binding.ivLogo.setImageResource(com.oldchat.tv.R.drawable.logo)

        binding.etUsername.requestFocus()
        binding.btnLogin.setOnClickListener { doLogin() }
        binding.btnQrLogin.setOnClickListener { showQrLogin() }
        binding.etPassword.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                doLogin()
                true
            } else {
                false
            }
        }
    }

    override fun onDestroy() {
        qrKey?.let { QrBridge.unregister(it) }
        qrKey = null
        qrDialog?.dismiss()
        qrDialog = null
        QrBridge.stopAll()
        super.onDestroy()
    }

    /** 电视上展示二维码，手机同 Wi-Fi 扫码填写账号密码，回传后自动登录 */
    private fun showQrLogin() {
        if (qrDialog != null) return
        val session = QrBridge.register(
            QrBridge.Target.Login { username, password ->
                closeQrDialog()
                binding.etUsername.setText(username)
                binding.etPassword.setText(password)
                toast("手机已提交账号，正在登录…")
                if (binding.btnLogin.isEnabled) doLogin()
            }
        )
        if (session == null) {
            toast(QrBridge.lastError ?: "扫码服务启动失败，请检查电视网络")
            return
        }
        qrKey = session.key
        lifecycleScope.launch {
            val view = DialogQrBinding.inflate(layoutInflater)
            view.tvQrTip.text = "手机与电视连同一 Wi-Fi\n用手机相机或浏览器扫码，填写账号密码后提交"
            view.tvQrUrl.text = session.url
            val bitmap = try {
                withContext(Dispatchers.Default) { QrUtils.makeQr(session.url, dp(360)) }
            } catch (e: Exception) {
                closeQrDialog()
                toast("二维码生成失败：${e.message ?: "未知错误"}")
                return@launch
            }
            if (isFinishing || isDestroyed) return@launch
            view.ivQr.setImageBitmap(bitmap)
            qrDialog = AlertDialog.Builder(this@LoginActivity)
                .setTitle("手机扫码登录")
                .setView(view.root)
                .setPositiveButton("关闭", null)
                .setOnDismissListener {
                    qrDialog = null
                    qrKey?.let { QrBridge.unregister(it) }
                    qrKey = null
                }
                .show()
        }
    }

    private fun closeQrDialog() {
        qrDialog?.dismiss()
        qrDialog = null
        qrKey?.let { QrBridge.unregister(it) }
        qrKey = null
    }

    private fun doLogin() {
        val username = binding.etUsername.text.toString().trim()
        val password = binding.etPassword.text.toString()
        if (username.isEmpty() || password.isEmpty()) {
            binding.tvStatus.text = "请输入账号和密码"
            return
        }
        setLoading(true, "登录中…")
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { Api.login(username, password) }
                Session.saveLogin(result)
                // 首次登录顺手拉一轮会话（落盘后主页直接复用）
                runCatching { withContext(Dispatchers.IO) { com.oldchat.tv.data.ChatRepo.refreshDialogs(full = true) } }
                SyncEngine.start()
                openMain()
            } catch (e: ApiException) {
                val text = when (e.code) {
                    "INVALID_CREDENTIALS" -> "账号或密码错误"
                    "ACCOUNT_BANNED" -> "账号已被封禁"
                    "RATE_LIMITED", "FLOOD_WAIT" -> "尝试过于频繁，请稍后再试"
                    else -> e.message.ifBlank { "登录失败" }
                }
                setLoading(false, text)
            } catch (_: Exception) {
                setLoading(false, "网络错误，请检查电视网络连接")
            }
        }
    }

    private fun setLoading(loading: Boolean, status: String) {
        binding.btnLogin.isEnabled = !loading
        binding.btnQrLogin.isEnabled = !loading
        binding.etUsername.isEnabled = !loading
        binding.etPassword.isEnabled = !loading
        binding.tvStatus.text = status
        binding.tvStatus.setTextColor(
            androidx.core.content.ContextCompat.getColor(
                this,
                if (loading) com.oldchat.tv.R.color.text_secondary else com.oldchat.tv.R.color.danger
            )
        )
    }

    private fun openMain() {
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }
}
