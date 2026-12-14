package com.oldchat.tv.qr

import android.os.Handler
import android.os.Looper
import fi.iki.elonen.NanoHTTPD
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.URLDecoder
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * 电视端局域网扫码桥。
 *
 * 不依赖任何第三方服务器：电视在本地起一个极小的 HTTP 服务，二维码里放的是
 * http://<电视局域网IP>:<端口>/login?k=随机key 或 /chat?k=随机key。
 * 手机与电视在同一 Wi-Fi 下扫码即可打开表单；登录/输入内容通过 POST 回传电视。
 * 页面带随机 key 校验，关闭二维码弹窗即停止服务。
 */
object QrBridge {

    sealed class Target {
        class Login(val onLogin: (String, String) -> Unit) : Target()
        class ChatInput(val chatTitle: String, val onText: (String) -> Unit) : Target()
    }

    data class Session(val key: String, val url: String)

    @Volatile
    var lastError: String? = null
        private set

    private val sessions = ConcurrentHashMap<String, Target>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var server: BridgeServer? = null

    @Synchronized
    fun register(target: Target): Session? {
        lastError = null
        val ip = localIp()
        if (ip == null) {
            lastError = "电视未连接局域网，请先连接同一 Wi-Fi"
            return null
        }
        var s = server
        if (s == null) {
            s = startServer()
            if (s == null) {
                lastError = "无法启动扫码服务，请检查网络"
                return null
            }
            server = s
        }
        val key = randomKey()
        sessions[key] = target
        val path = if (target is Target.Login) "login" else "chat"
        return Session(key, "http://$ip:${s.listeningPort}/$path?k=$key")
    }

    @Synchronized
    fun unregister(key: String) {
        sessions.remove(key)
        if (sessions.isEmpty()) {
            runCatching { server?.stop() }
            server = null
        }
    }

    @Synchronized
    fun stopAll() {
        sessions.clear()
        runCatching { server?.stop() }
        server = null
    }

    private fun startServer(): BridgeServer? {
        // 端口 0 由系统分配，避免与其它应用冲突。
        val s = BridgeServer(0)
        return try {
            s.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
            s
        } catch (_: Exception) {
            runCatching { s.stop() }
            null
        }
    }

    private fun randomKey(): String {
        val chars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        return buildString {
            repeat(20) { append(chars[Random.nextInt(chars.length)]) }
        }
    }

    private fun localIp(): String? {
        return try {
            val en = NetworkInterface.getNetworkInterfaces() ?: return null
            var best: Pair<Int, String>? = null
            for (nif in Collections.list(en)) {
                if (!nif.isUp || nif.isLoopback) continue
                val name = nif.name.lowercase(Locale.US)
                val score = when {
                    name.startsWith("wlan") -> 0
                    name.startsWith("eth") -> 1
                    name.startsWith("ap") -> 2
                    else -> 3
                }
                for (addr in Collections.list(nif.inetAddresses)) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        val host = addr.hostAddress ?: continue
                        if (best == null || score < best!!.first) best = score to host
                    }
                }
            }
            best?.second
        } catch (_: Exception) {
            null
        }
    }

    private fun decodeForm(body: String): Map<String, String> {
        val map = HashMap<String, String>()
        body.split('&').forEach { pair ->
            if (pair.isBlank()) return@forEach
            val idx = pair.indexOf('=')
            try {
                if (idx < 0) {
                    map[URLDecoder.decode(pair, "UTF-8")] = ""
                } else {
                    val k = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
                    val v = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                    map[k] = v
                }
            } catch (_: Exception) {
            }
        }
        return map
    }

    private fun esc(text: String): String {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    }

    private fun html(status: NanoHTTPD.Response.Status, body: String): NanoHTTPD.Response {
        return NanoHTTPD.newFixedLengthResponse(status, "text/html; charset=utf-8", body).apply {
            addHeader("Cache-Control", "no-store")
            addHeader("X-Content-Type-Options", "nosniff")
        }
    }

    private fun shell(title: String, inner: String): String {
        return """<!doctype html>
<html lang="zh-CN"><head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1">
<meta name="theme-color" content="#121418">
<title>${esc(title)}</title>
<style>
*{box-sizing:border-box}
body{background:#121418;color:#f2f4f7;font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,"PingFang SC","Microsoft YaHei",sans-serif;margin:0;padding:22px}
h1{font-size:24px;margin:10px 0 6px}
p{color:#9aa3ad;font-size:14px;line-height:1.6}
.card{background:#1c2026;border:1px solid #2a3038;border-radius:14px;padding:18px;margin-top:18px}
label{display:block;color:#9aa3ad;font-size:13px;margin:14px 0 6px}
input,textarea{width:100%;background:#121418;border:1px solid #39414b;border-radius:10px;color:#f2f4f7;font-size:18px;padding:14px;outline:none}
input:focus,textarea:focus{border-color:#4fc3f7}
textarea{min-height:160px;resize:vertical;font-size:17px;line-height:1.5}
button{width:100%;margin-top:20px;background:#4fc3f7;color:#08222e;border:0;border-radius:10px;font-size:18px;font-weight:700;padding:15px}
button:active{background:#2ea8dc}
.tip{font-size:12px;color:#6b747e;margin-top:14px}
.err{background:#3a1f22;color:#ffb4b4;border-radius:10px;padding:10px 12px;font-size:14px;margin-top:12px}
.ok{background:#173326;color:#9be7b0;border-radius:10px;padding:10px 12px;font-size:14px;margin-top:12px}
a{color:#4fc3f7}
</style></head><body>$inner</body></html>"""
    }

    private fun loginPage(key: String, error: String?, username: String = ""): String {
        val err = if (error.isNullOrBlank()) "" else "<div class=\"err\">${esc(error)}</div>"
        return shell(
            "旧聊TV 扫码登录",
            """<h1>旧聊TV 登录</h1>
<p>请在手机上填写旧聊账号，提交后电视会自动完成登录。</p>
$err
<form method="post" action="/login?k=${esc(key)}">
<div class="card">
<label for="username">账号 / 邮箱</label>
<input id="username" name="username" value="${esc(username)}" autocomplete="username" required maxlength="128" placeholder="请输入账号">
<label for="password">密码</label>
<input id="password" name="password" type="password" autocomplete="current-password" required maxlength="128" placeholder="请输入密码">
<button type="submit">提交并登录</button>
</div>
</form>
<p class="tip">仅限电视与手机处于同一 Wi-Fi 时使用；关闭电视上的二维码弹窗后此页面立即失效。</p>"""
        )
    }

    private fun chatPage(key: String, title: String, error: String?, text: String = ""): String {
        val err = if (error.isNullOrBlank()) "" else "<div class=\"err\">${esc(error)}</div>"
        return shell(
            "旧聊TV 扫码输入",
            """<h1>${esc(title.ifBlank { "聊天" })}</h1>
<p>在手机上输入文字，点“发送到电视”后内容会回填到电视的聊天输入框。</p>
$err
<form method="post" action="/chat?k=${esc(key)}">
<div class="card">
<label for="text">输入内容</label>
<textarea id="text" name="text" maxlength="2000" required autofocus placeholder="输入要发送到电视的文字…">${esc(text)}</textarea>
<button type="submit">发送到电视</button>
</div>
</form>
<p class="tip">电视端不会自动发送，回填后请在电视上确认内容并按发送。</p>"""
        )
    }

    private fun successPage(title: String, message: String): String {
        return shell(
            "旧聊TV",
            """<h1>${esc(title)}</h1>
<div class="ok">${esc(message)}</div>
<p class="tip">可以关闭此页面，回到电视继续操作。</p>"""
        )
    }

    private fun errorPage(message: String): String {
        return shell(
            "旧聊TV",
            """<h1>无法访问</h1>
<div class="err">${esc(message)}</div>
<p class="tip">请在电视上重新打开二维码后再扫码。</p>"""
        )
    }

    private class BridgeServer(port: Int) : NanoHTTPD(port) {

        override fun serve(session: IHTTPSession): Response {
            val path = session.uri
            val params = HashMap<String, String>()
            session.parameters.forEach { (k, values) ->
                values.firstOrNull()?.let { params[k] = it }
            }
            if (session.method == Method.POST) {
                val length = session.headers["content-length"]?.toIntOrNull() ?: 0
                if (length > 64 * 1024) {
                    return QrBridge.html(Response.Status.BAD_REQUEST, QrBridge.errorPage("提交内容过长"))
                }
                val files = HashMap<String, String>()
                val merged = HashMap(params)
                try {
                    session.parseBody(files)
                } catch (_: Exception) {
                    return QrBridge.html(Response.Status.BAD_REQUEST, QrBridge.errorPage("提交失败，请返回重试"))
                }
                // NanoHTTPD 的 parseBody() 在解析完 body 后才把表单字段写进 session.parameters，
                // 之前拿到的快照只有 query 参数（k），所以这里必须重新合并一次，否则账号密码永远为空。
                session.parameters.forEach { (name, values) ->
                    values.firstOrNull()?.let { merged[name] = it }
                }
                files["postData"]?.let { body ->
                    QrBridge.decodeForm(body).forEach { (name, value) -> merged[name] = value }
                }
                params.clear()
                params.putAll(merged)
            }

            val key = params["k"].orEmpty()
            val target = QrBridge.sessions[key]
                ?: return QrBridge.html(Response.Status.FORBIDDEN, QrBridge.errorPage("二维码已失效，请在电视上重新打开"))

            return when {
                path == "/login" && target is Target.Login -> {
                    if (session.method == Method.POST) {
                        val username = params["username"].orEmpty().trim()
                        val password = params["password"].orEmpty()
                        if (username.isBlank() || password.isBlank()) {
                            QrBridge.html(Response.Status.OK, QrBridge.loginPage(key, "请输入账号和密码", username))
                        } else {
                            QrBridge.mainHandler.post {
                                runCatching { target.onLogin(username.take(128), password.take(128)) }
                            }
                            QrBridge.html(Response.Status.OK, QrBridge.successPage("已提交登录", "电视正在登录，请稍候…"))
                        }
                    } else {
                        QrBridge.html(Response.Status.OK, QrBridge.loginPage(key, null))
                    }
                }
                path == "/chat" && target is Target.ChatInput -> {
                    if (session.method == Method.POST) {
                        val text = params["text"].orEmpty().trim()
                        if (text.isBlank()) {
                            QrBridge.html(Response.Status.OK, QrBridge.chatPage(key, target.chatTitle, "请输入文字", text))
                        } else if (text.length > 2000) {
                            QrBridge.html(Response.Status.OK, QrBridge.chatPage(key, target.chatTitle, "最多输入 2000 字", text))
                        } else {
                            QrBridge.mainHandler.post {
                                runCatching { target.onText(text) }
                            }
                            QrBridge.html(Response.Status.OK, QrBridge.successPage("已发送到电视", "内容已回填到电视输入框。"))
                        }
                    } else {
                        QrBridge.html(Response.Status.OK, QrBridge.chatPage(key, target.chatTitle, null))
                    }
                }
                path == "/" -> QrBridge.html(Response.Status.OK, QrBridge.successPage("旧聊TV", "请扫描电视上的二维码"))
                else -> QrBridge.html(Response.Status.NOT_FOUND, QrBridge.errorPage("页面不存在"))
            }
        }
    }
}
