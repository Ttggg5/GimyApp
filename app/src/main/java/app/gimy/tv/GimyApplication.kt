package app.gimy.tv

import android.app.Application
import android.content.Context
import android.webkit.WebSettings
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import okhttp3.OkHttpClient

class GimyApplication : Application(), ImageLoaderFactory {

    /** Posters: same User-Agent as everything else, with memory and disk caches. */
    override fun newImageLoader(): ImageLoader {
        val ua = AppUa.get(this)
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().header("User-Agent", ua).build())
            }
            .build()
        return ImageLoader.Builder(this)
            .okHttpClient(http)
            .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.2).build() }
            .diskCache { DiskCache.Builder().directory(cacheDir.resolve("posters")).maxSizeBytes(150L shl 20).build() }
            .crossfade(true)
            .respectCacheHeaders(false)
            .build()
    }
}

/** The browser-like User-Agent used for the WebView, page requests, video and images. */
object AppUa {
    @Volatile private var cached: String? = null

    fun get(context: Context): String = cached ?: clean(
        try {
            WebSettings.getDefaultUserAgent(context)
        } catch (e: Exception) {
            System.getProperty("http.agent").orEmpty()
        }
    ).ifBlank { "Mozilla/5.0" }.also { cached = it }

    /** Look like the normal Chrome browser rather than an in-app WebView. */
    fun clean(ua: String): String = ua.replace("; wv)", ")").replace(Regex("Version/\\S+\\s"), "")
}
