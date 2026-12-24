package com.oldchat.tv

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import androidx.emoji2.bundled.BundledEmojiCompatConfig
import androidx.emoji2.text.EmojiCompat
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import com.oldchat.tv.data.Api
import com.oldchat.tv.data.Db
import com.oldchat.tv.data.DownloadStore
import com.oldchat.tv.data.MediaRepo
import com.oldchat.tv.data.Session
import com.oldchat.tv.data.SyncEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

class App : Application(), ImageLoaderFactory {

    companion object {
        lateinit var instance: App
            private set
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        Db.init(this)
        Session.init()
        MediaRepo.init(this)
        DownloadStore.init(this)
        try {
            EmojiCompat.init(BundledEmojiCompatConfig(this))
        } catch (_: Throwable) {
        }
        observeNetwork()
        scope.launch {
            cleanTempPicks()
            if (Session.isLoggedIn) SyncEngine.start()
        }
    }

    /**
     * 网络切换 / 断网恢复：立刻唤醒长轮询并补拉增量，避免按退避间隔干等。
     * 仅使用已声明的 ACCESS_NETWORK_STATE，不新增权限。
     */
    private fun observeNetwork() {
        runCatching {
            val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    SyncEngine.wake()
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                manager.registerDefaultNetworkCallback(callback)
            } else {
                manager.registerNetworkCallback(
                    NetworkRequest.Builder()
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .build(),
                    callback
                )
            }
        }
    }

    /** 关闭 Coil 自带磁盘缓存，避免与自建 (media_id, kind) 缓存重复占用空间。 */
    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .okHttpClient(Api.ioClient)
            .components {
                if (Build.VERSION.SDK_INT >= 28) {
                    add(ImageDecoderDecoder.Factory())
                } else {
                    add(GifDecoder.Factory())
                }
            }
            .allowRgb565(true)
            .crossfade(false)
            .diskCache(null)
            .build()
    }

    private fun cleanTempPicks() {
        runCatching {
            File(cacheDir, "pick").listFiles()?.forEach { it.delete() }
            File(cacheDir, "record").listFiles()?.forEach { it.delete() }
            File(cacheDir, "qrbg").listFiles()?.forEach { it.delete() }
        }
    }
}
