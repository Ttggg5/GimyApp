package app.gimy.tv

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import app.gimy.tv.ui.OptionSheet
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * In-app updates from the GitHub Releases of this repository.
 *
 * CI publishes a release with a signed APK for every `v*` tag. The app asks
 * the GitHub API for the latest release, compares its version with its own,
 * downloads the APK and hands it to the system package installer. Updates
 * only install when the new APK is signed with the same (fixed) key.
 */
class UpdateManager(private val activity: Activity) {

    companion object {
        const val GITHUB_REPO = "Ttggg5/GimyApp"
        private const val LATEST_API = "https://api.github.com/repos/$GITHUB_REPO/releases/latest"
        private const val PREF_LAST_CHECK = "update_last_check"
        private const val PREF_SKIP_VERSION = "update_skip_version"
        private const val AUTO_CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L

        /** "v1.2.3", "1.2.3-beta" -> [1, 2, 3]; anything non-numeric (dev builds) -> [0]. */
        fun parseVersion(v: String): List<Int> =
            v.trim().removePrefix("v").removePrefix("V").substringBefore('-').substringBefore('+')
                .split('.').map { it.toIntOrNull() ?: 0 }

        fun isNewer(candidate: String, current: String): Boolean {
            val a = parseVersion(candidate)
            val b = parseVersion(current)
            for (i in 0 until maxOf(a.size, b.size)) {
                val x = a.getOrElse(i) { 0 }
                val y = b.getOrElse(i) { 0 }
                if (x != y) return x > y
            }
            return false
        }
    }

    data class Release(
        val version: String,
        val notes: String,
        val apkUrl: String,
        val apkSize: Long,
    )

    private val prefs = activity.getSharedPreferences("gimy", Context.MODE_PRIVATE)
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var pendingInstall: Release? = null
    @Volatile private var cancelDownload = false

    val currentVersion: String = try {
        activity.packageManager.getPackageInfo(activity.packageName, 0).versionName ?: "0"
    } catch (e: Exception) {
        "0"
    }

    private val currentVersionCode: Long = try {
        PackageInfoCompat.getLongVersionCode(activity.packageManager.getPackageInfo(activity.packageName, 0))
    } catch (e: Exception) {
        0L
    }

    /** Quiet check (at most every few hours); only speaks up when there is an update. */
    fun checkAutomatically() {
        val last = prefs.getLong(PREF_LAST_CHECK, 0L)
        if (System.currentTimeMillis() - last < AUTO_CHECK_INTERVAL_MS) return
        check(manual = false)
    }

    /** Check started by the user from the menu. */
    fun checkNow() {
        toast("正在檢查更新…")
        check(manual = true)
    }

    /** Call from Activity.onResume: continue after the user allowed installing apps. */
    fun onResume() {
        val r = pendingInstall ?: return
        if (canInstallPackages()) {
            pendingInstall = null
            download(r)
        }
    }

    private fun check(manual: Boolean) {
        executor.execute {
            val result = try {
                Result.success(fetchLatest())
            } catch (e: Exception) {
                Result.failure(e)
            }
            main.post {
                if (activity.isFinishing || activity.isDestroyed) return@post
                prefs.edit().putLong(PREF_LAST_CHECK, System.currentTimeMillis()).apply()
                result.fold(
                    onSuccess = { onChecked(it, manual) },
                    onFailure = { if (manual) message("檢查更新失敗", "無法連線到 GitHub：${it.message ?: it.javaClass.simpleName}") },
                )
            }
        }
    }

    private fun fetchLatest(): Release? {
        val conn = (URL(LATEST_API).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "GimyTV-Android")
        }
        try {
            if (conn.responseCode == 404) return null // no release yet
            if (conn.responseCode !in 200..299) throw IllegalStateException("HTTP ${conn.responseCode}")
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val assets = json.optJSONArray("assets") ?: return null
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name").endsWith(".apk", ignoreCase = true)) {
                    return Release(
                        version = json.optString("tag_name").removePrefix("v"),
                        notes = json.optString("body").trim(),
                        apkUrl = a.getString("browser_download_url"),
                        apkSize = a.optLong("size", -1L),
                    )
                }
            }
            return null
        } finally {
            conn.disconnect()
        }
    }

    private fun onChecked(r: Release?, manual: Boolean) {
        if (r == null || !isNewer(r.version, currentVersion)) {
            if (manual) message("已是最新版本", "目前版本：v$currentVersion")
            return
        }
        if (!manual && prefs.getString(PREF_SKIP_VERSION, null) == r.version) return

        val notes = r.notes.take(1200).ifBlank { "（沒有更新說明）" }
        val size = if (r.apkSize > 0) "　大小 %.1f MB".format(r.apkSize / 1048576.0) else ""
        val options = arrayListOf(
            OptionSheet.Option("立即更新", R.drawable.ic_update) { startUpdate(r) },
            OptionSheet.Option("稍後", R.drawable.ic_close),
        )
        if (!manual) {
            options += OptionSheet.Option("略過此版本", R.drawable.ic_arrow_forward) {
                prefs.edit().putString(PREF_SKIP_VERSION, r.version).apply()
            }
        }
        OptionSheet.show(activity, "有新版本 v${r.version}", "目前 v$currentVersion$size\n\n$notes", options, forceDark)
    }

    private fun canInstallPackages(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || activity.packageManager.canRequestPackageInstalls()

    private fun startUpdate(r: Release) {
        if (canInstallPackages()) {
            download(r)
            return
        }
        OptionSheet.show(
            activity, "需要安裝權限",
            "請允許「${activity.getString(R.string.app_name)}」安裝不明應用程式，然後返回這裡，更新會自動繼續。",
            listOf(
                OptionSheet.Option("前往設定", R.drawable.ic_arrow_forward) {
                    pendingInstall = r
                    try {
                        activity.startActivity(
                            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))
                        )
                    } catch (e: ActivityNotFoundException) {
                        // Some TV builds do not have this screen.
                        pendingInstall = null
                        message(
                            "請手動開啟權限",
                            "請到「設定 → 應用程式 → 安全性與限制 → 不明來源」允許「${activity.getString(R.string.app_name)}」，然後再從選單檢查更新。"
                        )
                    }
                },
                OptionSheet.Option("取消", R.drawable.ic_close),
            ),
            forceDark,
        )
    }

    private fun updateDir(): File {
        // The package installer reads content:// URIs from API 24; before that it
        // needs a file it can read, i.e. on external storage.
        val base = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) activity.cacheDir
        else activity.externalCacheDir ?: activity.cacheDir
        return File(base, "updates").apply {
            mkdirs()
            listFiles()?.forEach { it.delete() }
        }
    }

    private fun download(r: Release) {
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            isIndeterminate = r.apkSize <= 0
        }
        val label = TextView(activity).apply { text = "準備下載…" }
        val pad = (24 * activity.resources.displayMetrics.density).toInt()
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(label)
            addView(bar)
        }
        cancelDownload = false
        val dialog = AlertDialog.Builder(activity)
            .setTitle("下載 v${r.version}")
            .setView(box)
            .setCancelable(false)
            .setNegativeButton("取消") { _, _ -> cancelDownload = true }
            .show()

        Thread {
            val file = File(updateDir(), "gimy-tv-${r.version}.apk")
            val error: String? = try {
                downloadTo(r, file) { done, total ->
                    main.post {
                        label.text = if (total > 0) "%.1f / %.1f MB".format(done / 1048576.0, total / 1048576.0)
                        else "%.1f MB".format(done / 1048576.0)
                        if (total > 0) bar.progress = (done * 1000 / total).toInt()
                    }
                }
                verify(file)
            } catch (e: Exception) {
                file.delete()
                if (cancelDownload) "" else (e.message ?: e.javaClass.simpleName)
            }
            main.post {
                if (dialog.isShowing) dialog.dismiss()
                when {
                    error == null -> install(file)
                    error.isEmpty() -> toast("已取消更新")
                    else -> message("更新失敗", error)
                }
            }
        }.start()
    }

    private fun downloadTo(r: Release, file: File, progress: (Long, Long) -> Unit) {
        var url = URL(r.apkUrl)
        var conn: HttpURLConnection
        var redirects = 0
        while (true) {
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "GimyTV-Android")
                setRequestProperty("Accept", "application/octet-stream")
            }
            val code = conn.responseCode
            if (code in 300..399 && redirects++ < 5) {
                val loc = conn.getHeaderField("Location") ?: throw IllegalStateException("下載重新導向失敗")
                conn.disconnect()
                url = URL(url, loc)
                continue
            }
            if (code !in 200..299) throw IllegalStateException("下載失敗（HTTP $code）")
            break
        }
        try {
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: r.apkSize
            var done = 0L
            var lastPost = 0L
            conn.inputStream.use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelDownload) throw InterruptedException("cancelled")
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        val now = System.currentTimeMillis()
                        if (now - lastPost > 150) {
                            lastPost = now
                            progress(done, total)
                        }
                    }
                }
            }
            progress(done, total)
            if (total > 0 && done != total) throw IllegalStateException("下載不完整")
        } finally {
            conn.disconnect()
        }
    }

    /** Returns null when the APK is a newer build of this app, else an error message. */
    private fun verify(file: File): String? {
        val info = activity.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
            ?: return "下載的檔案不是有效的 APK"
        if (info.packageName != activity.packageName) return "APK 的套件名稱不符（${info.packageName}）"
        if (PackageInfoCompat.getLongVersionCode(info) <= currentVersionCode) {
            return "下載的版本不比目前的新（versionCode ${PackageInfoCompat.getLongVersionCode(info)}）"
        }
        return null
    }

    private fun install(file: File) {
        val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
        } else {
            file.setReadable(true, false)
            Uri.fromFile(file)
        }
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            activity.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            message("無法安裝", "找不到系統的安裝程式。")
        }
    }

    private fun message(title: String, msg: String) {
        if (activity.isFinishing) return
        OptionSheet.message(activity, title, msg, forceDark)
    }

    /** The web view screen is always dark; the native screens follow the app theme. */
    private val forceDark: Boolean get() = activity is MainActivity

    private fun toast(msg: String) {
        Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
    }
}
