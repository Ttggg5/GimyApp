package app.gimy.tv.download

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.gimy.tv.R
import app.gimy.tv.browse.Card
import app.gimy.tv.browse.ListFragment
import app.gimy.tv.ui.OptionSheet
import coil.load

/** Phone tab "下載": downloaded and downloading episodes, grouped by show. */
@OptIn(UnstableApi::class)
class DownloadsFragment : ListFragment() {

    private sealed class Row {
        data class Show(val info: DownloadInfo, val items: List<Pair<Download, DownloadInfo>>) : Row()
        data class Item(val download: Download, val info: DownloadInfo) : Row()
    }

    private val adapter = Adapter()
    private lateinit var storage: TextView
    private lateinit var wifiChip: TextView
    private var running = false

    private val listener = object : DownloadManager.Listener {
        override fun onDownloadChanged(dm: DownloadManager, download: Download, finalException: Exception?) = refresh()
        override fun onDownloadRemoved(dm: DownloadManager, download: Download) = refresh()
        override fun onRequirementsStateChanged(dm: DownloadManager, requirements: androidx.media3.exoplayer.scheduler.Requirements, notMetRequirements: Int) = refresh()
    }

    private val ticker = object : Runnable {
        override fun run() {
            refresh()
            main.postDelayed(this, 1000)
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        list.layoutManager = LinearLayoutManager(requireContext())
        list.adapter = adapter
        // Grouped by show: one column, centred on wide windows.
        app.gimy.tv.ui.Adaptive.limitWidth(list, 720f)
        app.gimy.tv.ui.Adaptive.limitWidth(header, 720f)

        header.visibility = View.VISIBLE
        storage = TextView(requireContext()).apply {
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            textSize = 13f
        }
        header.addView(storage, android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        wifiChip = chip(header, "只用 Wi‑Fi 下載") {
            val on = !Downloads.wifiOnly(requireContext())
            Downloads.setWifiOnly(requireContext(), on)
            Toast.makeText(requireContext(), if (on) "只在連上 Wi‑Fi 時下載" else "使用行動數據也會下載（注意流量）", Toast.LENGTH_SHORT).show()
            refresh()
        }
        (wifiChip.layoutParams as ViewGroup.MarginLayoutParams).marginEnd = 0
    }

    override fun onResume() {
        super.onResume()
        if (!isHidden) start()
    }

    override fun onPause() {
        stop()
        super.onPause()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (hidden) stop() else if (isResumed) start()
    }

    private fun start() {
        if (running) return
        running = true
        Downloads.manager(requireContext()).addListener(listener)
        main.post(ticker)
    }

    private fun stop() {
        if (!running) return
        running = false
        Downloads.manager(requireContext()).removeListener(listener)
        main.removeCallbacks(ticker)
    }

    override fun refresh() {
        val ctx = context ?: return
        if (view == null) return
        val items = Downloads.all(ctx).mapNotNull { d -> Downloads.info(d)?.let { d to it } }
        val rows = ArrayList<Row>()
        items.groupBy { it.second.showKey }.values
            .sortedByDescending { g -> g.maxOf { it.second.addedAt } }
            .forEach { g ->
                val sorted = g.sortedWith(compareBy({ it.second.order }, { it.second.addedAt }))
                rows += Row.Show(sorted.first().second, sorted)
                sorted.forEach { rows += Row.Item(it.first, it.second) }
            }
        adapter.submit(rows)
        storage.text = "已使用 ${Downloads.formatSize(Downloads.usedBytes(ctx))}　可用 ${Downloads.formatSize(Downloads.freeBytes(ctx))}"
        wifiChip.isSelected = Downloads.wifiOnly(ctx)
        if (rows.isEmpty()) showMessage("還沒有下載的影片\n在影片頁或播放器按「下載」，就能離線觀看") else hideState()
    }

    // ---------------------------------------------------------------------
    // Actions
    // ---------------------------------------------------------------------

    private fun toast(msg: String) {
        context?.let { Toast.makeText(it, msg, Toast.LENGTH_SHORT).show() }
    }

    private fun onItem(d: Download, info: DownloadInfo) {
        if (d.state == Download.STATE_COMPLETED) host.openPlayer(info.url) else itemMenu(d, info)
    }

    private fun itemMenu(d: Download, info: DownloadInfo) {
        val ctx = requireContext()
        val o = ArrayList<OptionSheet.Option>()
        when (d.state) {
            Download.STATE_COMPLETED -> {
                o += OptionSheet.Option("播放", R.drawable.ic_play) { host.openPlayer(info.url) }
                // The TV plays this phone's copy over Wi-Fi (no internet needed).
                o += OptionSheet.Option("在電視上播放", R.drawable.ic_cast) {
                    app.gimy.tv.cast.CastPicker.show(requireActivity(), info.url, app.gimy.tv.player.PlaybackStore(ctx).position(info.url))
                }
                if (ExportService.progress.containsKey(info.url)) {
                    o += OptionSheet.Option("取消匯出", R.drawable.ic_close) { ExportService.cancel(ctx, info.url) }
                } else {
                    o += OptionSheet.Option("匯出成 MP4", R.drawable.ic_download_done, detail = "存到「影片/${ExportService.FOLDER}」") {
                        export(listOf(info.url))
                    }
                }
            }
            Download.STATE_FAILED -> o += OptionSheet.Option("重試（換一條線路）", R.drawable.ic_refresh) {
                Downloads.retry(ctx, d) { toast(it) }
            }
            Download.STATE_STOPPED -> o += OptionSheet.Option("繼續下載", R.drawable.ic_download) { Downloads.resume(ctx, info.url) }
            Download.STATE_QUEUED, Download.STATE_DOWNLOADING ->
                o += OptionSheet.Option("暫停", R.drawable.ic_pause) { Downloads.pause(ctx, info.url) }
        }
        if (d.state != Download.STATE_COMPLETED) {
            o += OptionSheet.Option("線上播放", R.drawable.ic_play) { host.openPlayer(info.url) }
        }
        o += OptionSheet.Option("刪除下載", R.drawable.ic_delete) { Downloads.remove(ctx, info.url) }
        OptionSheet.show(ctx, "${info.title}　${info.displayName}", Downloads.statusText(ctx, d), o)
    }

    private fun showMenu(show: Row.Show) {
        val ctx = requireContext()
        val first = show.items.first().second
        val completed = show.items.filter { it.first.state == Download.STATE_COMPLETED }.map { it.second.url }
        val o = ArrayList<OptionSheet.Option>()
        o += OptionSheet.Option("前往影片頁", R.drawable.ic_arrow_forward) {
            host.openCard(Card(first.title, first.url, first.poster, "", ""))
        }
        if (completed.isNotEmpty()) {
            o += OptionSheet.Option(
                if (completed.size > 1) "全部匯出成 MP4（${completed.size} 集）" else "匯出成 MP4",
                R.drawable.ic_download_done, detail = "存到「影片/${ExportService.FOLDER}」",
            ) { export(completed) }
        }
        o += OptionSheet.Option("刪除這部的全部下載", R.drawable.ic_delete) { confirmRemoveShow(show) }
        OptionSheet.show(ctx, show.info.title, "已下載 ${completed.size} 集，共 ${show.items.size} 集", o)
    }

    /** Exports downloaded episodes as .mp4 files in Movies/GimyTV. */
    private fun export(ids: List<String>) {
        val activity = requireActivity()
        if (ExportService.needsStoragePermission() &&
            ContextCompat.checkSelfPermission(activity, android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            androidx.core.app.ActivityCompat.requestPermissions(activity, arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE), 42)
            toast("請允許存取儲存空間，再按一次匯出")
            return
        }
        Downloads.askNotificationPermission(activity)
        ExportService.start(activity, ids)
        toast(if (ids.size > 1) "開始匯出 ${ids.size} 集，完成後在「影片/${ExportService.FOLDER}」" else "開始匯出，完成後在「影片/${ExportService.FOLDER}」")
        refresh()
    }

    private fun confirmRemoveShow(show: Row.Show) {
        val ctx = requireContext()
        OptionSheet.show(
            ctx, "刪除下載", "刪除「${show.info.title}」的 ${show.items.size} 集下載？",
            listOf(
                OptionSheet.Option("刪除", R.drawable.ic_delete) { show.items.forEach { Downloads.remove(ctx, it.second.url) } },
                OptionSheet.Option("取消", R.drawable.ic_close),
            ),
        )
    }

    // ---------------------------------------------------------------------
    // List
    // ---------------------------------------------------------------------

    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var rows: List<Row> = emptyList()

        fun submit(list: List<Row>) {
            val sameShape = list.size == rows.size && list.indices.all { list[it].javaClass == rows[it].javaClass }
            rows = list
            if (sameShape) notifyItemRangeChanged(0, list.size) else notifyDataSetChanged()
        }

        override fun getItemCount() = rows.size

        override fun getItemViewType(position: Int) = if (rows[position] is Row.Show) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val layout = if (viewType == 0) R.layout.item_download_show else R.layout.item_download
            return object : RecyclerView.ViewHolder(LayoutInflater.from(parent.context).inflate(layout, parent, false)) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val v = holder.itemView
            when (val r = rows[position]) {
                is Row.Show -> {
                    v.findViewById<TextView>(R.id.title).text = r.info.title
                    val bytes = r.items.sumOf { it.first.bytesDownloaded }
                    v.findViewById<TextView>(R.id.meta).text = "${r.items.size} 集 · ${Downloads.formatSize(bytes)}"
                    val poster = v.findViewById<ImageView>(R.id.poster)
                    if (poster.tag != r.info.poster) {
                        poster.tag = r.info.poster
                        if (r.info.poster != null) poster.load(r.info.poster) { placeholder(R.drawable.poster_frame) }
                        else poster.setImageDrawable(null)
                    }
                    v.setOnClickListener { showMenu(r) }
                    v.findViewById<View>(R.id.more).setOnClickListener { showMenu(r) }
                }

                is Row.Item -> bindItem(v, r.download, r.info)
            }
        }

        private fun bindItem(v: View, d: Download, info: DownloadInfo) {
            val ctx = v.context
            v.findViewById<TextView>(R.id.name).text = info.displayName
            val exporting = if (d.state == Download.STATE_COMPLETED) ExportService.statusText(info.url) else null
            v.findViewById<TextView>(R.id.status).text = exporting ?: Downloads.statusText(ctx, d)
            val icon = when (d.state) {
                Download.STATE_COMPLETED -> R.drawable.ic_play
                Download.STATE_FAILED -> R.drawable.ic_error
                Download.STATE_STOPPED -> R.drawable.ic_pause_circle
                else -> R.drawable.ic_download
            }
            v.findViewById<ImageView>(R.id.state).apply {
                setImageResource(icon)
                setColorFilter(ContextCompat.getColor(ctx, if (d.state == Download.STATE_FAILED) R.color.accent else R.color.text_primary))
            }
            v.findViewById<ProgressBar>(R.id.progress).apply {
                val pct = d.percentDownloaded
                val show = d.state != Download.STATE_COMPLETED && d.state != Download.STATE_FAILED
                visibility = if (show) View.VISIBLE else View.GONE
                isIndeterminate = show && (pct == C.PERCENTAGE_UNSET.toFloat() || pct < 0) && d.state == Download.STATE_DOWNLOADING
                if (!isIndeterminate) progress = (pct.coerceIn(0f, 100f) * 10).toInt()
            }
            v.contentDescription = "${info.displayName}，${Downloads.statusText(ctx, d)}"
            v.setOnClickListener { onItem(d, info) }
            v.findViewById<View>(R.id.more).setOnClickListener { itemMenu(d, info) }
        }
    }
}
