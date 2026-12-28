package app.gimy.tv

import android.app.Application
import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.appcompat.app.AppCompatDelegate
import android.webkit.WebSettings
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import okhttp3.OkHttpClient

class GimyApplication : Application(), ImageLoaderFactory {

    companion object {
        const val PREF_THEME = "theme" // "system" | "light" | "dark" (phones)

        fun isTv(context: Context): Boolean {
            // Same signal as the "television" resource qualifier (layout-television).
            val type = context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
            if (type == Configuration.UI_MODE_TYPE_TELEVISION) return true
            val ui = context.getSystemService(UI_MODE_SERVICE) as? UiModeManager
            if (ui?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION) return true
            val pm = context.packageManager
            return pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
                !pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
        }

        /** TV is always dark; phones follow the system unless the user picked a theme. */
        fun applyTheme(context: Context) {
            val mode = if (isTv(context)) AppCompatDelegate.MODE_NIGHT_YES
            else when (context.getSharedPreferences("gimy", MODE_PRIVATE).getString(PREF_THEME, "system")) {
                "light" -> AppCompatDelegate.MODE_NIGHT_NO
                "dark" -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
            AppCompatDelegate.setDefaultNightMode(mode)
        }
    }

    /** "Play on another device": TVs receive while the app is on screen. */
    var castServer: app.gimy.tv.cast.CastServer? = null
        private set
    /** Activities on screen (a set, not a counter: robust to unbalanced callbacks). */
    private val visible = java.util.Collections.newSetFromMap(java.util.WeakHashMap<android.app.Activity, Boolean>())
    /** The screen in front (for the sync question). */
    private var front = java.lang.ref.WeakReference<android.app.Activity>(null)

    override fun onCreate() {
        super.onCreate()
        applyTheme(this)
        if (isTv(this)) registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: android.app.Activity) {
                visible.add(a)
                if (castServer == null) startCastServer()
            }

            override fun onActivityStopped(a: android.app.Activity) = gone(a)

            override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) = Unit
            override fun onActivityResumed(a: android.app.Activity) {
                front = java.lang.ref.WeakReference(a)
            }
            override fun onActivityPaused(a: android.app.Activity) = Unit
            override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) = Unit
            override fun onActivityDestroyed(a: android.app.Activity) = gone(a)
        })
    }

    private fun gone(a: android.app.Activity) {
        visible.remove(a)
        if (visible.isEmpty()) {
            castServer?.stop()
            castServer = null
        }
    }

    private fun startCastServer() {
        val server = app.gimy.tv.cast.CastServer(this) { url, pos, source ->
            // The app is on screen, so it may open the player.
            startActivity(
                app.gimy.tv.player.PlayerActivity.intent(this, url, AppUa.get(this))
                    .putExtra(app.gimy.tv.player.PlayerActivity.EXTRA_START_MS, pos)
                    .putExtra(app.gimy.tv.player.PlayerActivity.EXTRA_SOURCE, source)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        server.onSync = { app.gimy.tv.sync.SyncHost.handle(this, it, front.get()) }
        runCatching { server.start() }.onSuccess { castServer = server }
    }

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
