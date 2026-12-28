package app.gimy.tv.sync

import android.app.Activity
import android.content.Context
import app.gimy.tv.R
import app.gimy.tv.ui.OptionSheet
import org.json.JSONObject

/**
 * TV side. A phone that was not allowed yet gets nothing: the TV asks first
 * ("允許" on the screen); after that the phone's random key is remembered.
 */
object SyncHost {
    private const val PREFS = "sync_allowed"
    private val asking = HashSet<String>()
    private val denied = HashSet<String>()

    /** Called after a phone's data changed something here (main thread). */
    var onChanged: (() -> Unit)? = null

    fun phones(context: Context): Map<String, String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }.toMap()

    fun forgetAll(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
        denied.clear()
    }

    /** Handles POST /sync (main thread). [screen]: where the question can be shown, if anywhere. */
    fun handle(context: Context, request: JSONObject, screen: Activity?): Pair<Int, JSONObject> {
        val key = request.optString("key")
        if (key.length < 16) return 400 to JSONObject().put("error", "key")
        if (key !in phones(context)) {
            val error = when {
                key in denied && !request.optBoolean("again") -> "denied"
                !request.optBoolean("ask") -> "pairing"
                else -> {
                    denied.remove(key)
                    ask(context, key, request.optString("name").take(40).ifBlank { "手機" }, screen)
                    "pairing"
                }
            }
            return 403 to JSONObject().put("error", error)
        }
        val data = request.optJSONObject("data") ?: return 400 to JSONObject().put("error", "data")
        if (SyncData.merge(context, data)) onChanged?.invoke()
        return 200 to JSONObject().put("data", SyncData.export(context))
    }

    private fun ask(context: Context, key: String, name: String, screen: Activity?) {
        if (screen == null || screen.isFinishing || !asking.add(key)) return
        var answered = false
        val dialog = OptionSheet.show(
            screen, "同步最愛和觀看紀錄",
            "「$name」想和這台電視同步我的最愛、觀看紀錄和播放進度。\n只有自己的手機才按允許。",
            listOf(
                OptionSheet.Option("允許", R.drawable.ic_check) {
                    answered = true
                    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(key, name).apply()
                },
                OptionSheet.Option("不允許", R.drawable.ic_close) {
                    answered = true
                    denied.add(key)
                },
            ),
            forceDark = true,
        )
        dialog.setOnDismissListener {
            asking.remove(key)
            if (!answered) denied.add(key)
        }
    }
}
