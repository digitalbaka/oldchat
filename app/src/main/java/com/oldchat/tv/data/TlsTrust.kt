package com.oldchat.tv.data

import android.content.Context
import com.oldchat.tv.R
import okhttp3.OkHttpClient
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * 内置根证书的 TLS 客户端，供老电视（minSdk 22）完成 HTTPS 更新检查。
 *
 * 背景：oc.mcl0.cn 使用 Let's Encrypt 证书链（ISRG Root X1/X2）。Android 7.1.1 以下的系统证书库
 * 没有 ISRG Root X1，握手会抛 CertPathValidatorException: Trust anchor for certification path not found。
 * `network_security_config.xml` 里的 @raw 信任锚只在 API 24+ 生效，因此这里用同一份 res/raw 证书
 * 构建自定义 TrustManager，对全版本统一生效。
 *
 * 安全边界：仍然做完整链校验，不改 HostnameVerifier，不信任任意证书；系统 CA 与内置 CA 取并集。
 */
object TlsTrust {

    @Volatile
    private var cachedClient: OkHttpClient? = null

    fun client(context: Context): OkHttpClient {
        cachedClient?.let { return it }
        return synchronized(this) {
            cachedClient ?: build(context.applicationContext).also { cachedClient = it }
        }
    }

    private fun build(context: Context): OkHttpClient {
        val bundled = bundledTrustManager(context)
        val system = defaultTrustManager()
        val composite = CompositeTrustManager(system, bundled)
        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(null, arrayOf<X509TrustManager>(composite), SecureRandom())
        return Api.client.newBuilder()
            .sslSocketFactory(sslContext.socketFactory, composite)
            .build()
    }

    /** 以 res/raw 内置证书为信任锚构建 TrustManager。 */
    private fun bundledTrustManager(context: Context): X509TrustManager {
        val keyStore = KeyStore.getInstance(KeyStore.getDefaultType())
        keyStore.load(null, null)
        val factory = CertificateFactory.getInstance("X.509")
        val resIds = intArrayOf(R.raw.oc_root_isrg_x1, R.raw.oc_root_isrg_x2)
        resIds.forEachIndexed { index, resId ->
            context.resources.openRawResource(resId).use { input ->
                val cert = factory.generateCertificate(input) as X509Certificate
                keyStore.setCertificateEntry("oldchat-root-$index", cert)
            }
        }
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(keyStore)
        return tmf.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
            ?: throw IllegalStateException("内置根证书初始化失败")
    }

    /** 系统默认信任库；个别老 ROM 可能取不到，允许为空。 */
    private fun defaultTrustManager(): X509TrustManager? {
        return try {
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            tmf.init(null as KeyStore?)
            tmf.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
        } catch (_: Exception) {
            null
        }
    }

    /** 先按系统 CA 校验，失败再用内置根证书兜底；两者都失败才抛错。 */
    private class CompositeTrustManager(
        private val system: X509TrustManager?,
        private val bundled: X509TrustManager
    ) : X509TrustManager {

        override fun getAcceptedIssuers(): Array<X509Certificate> {
            val systemIssuers = system?.acceptedIssuers ?: emptyArray()
            return systemIssuers + bundled.acceptedIssuers
        }

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            val manager = system ?: throw CertificateException("当前设备不支持客户端证书校验")
            manager.checkClientTrusted(chain, authType)
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            var systemError: CertificateException? = null
            if (system != null) {
                try {
                    system.checkServerTrusted(chain, authType)
                    return
                } catch (e: CertificateException) {
                    systemError = e
                }
            }
            try {
                bundled.checkServerTrusted(chain, authType)
            } catch (e: CertificateException) {
                throw systemError ?: e
            }
        }
    }
}
