package app.gimy.tv.browse

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.gimy.tv.R
import app.gimy.tv.player.Episode
import app.gimy.tv.player.HistoryEntry
import app.gimy.tv.player.WatchPage
import coil.load

/** Binds a [WatchPage] to the views of `activity_detail.xml` (also used by screenshot tests). */
class DetailView(
    root: View,
    loadImages: Boolean = true,
    onRelated: (Card) -> Unit = {},
    onEpisode: (Episode) -> Unit,
) {
    private val backdrop: ImageView = root.findViewById(R.id.backdrop)
    private val poster: ImageView = root.findViewById(R.id.poster)
    private val title: TextView = root.findViewById(R.id.title)
    private val meta: TextView = root.findViewById(R.id.meta)
    private val updated: TextView = root.findViewById(R.id.updated)
    private val relatedTitle: View = root.findViewById(R.id.relatedTitle)
    private val related: RecyclerView = root.findViewById(R.id.related)
    private val relatedAdapter = CardAdapter(CardStyle.ROW, loadImages, onRelated)
    private val people: TextView = root.findViewById(R.id.people)
    private val description: TextView = root.findViewById(R.id.description)
    private val episodesTitle: View = root.findViewById(R.id.episodesTitle)
    private val episodes: RecyclerView = root.findViewById(R.id.episodes)
    private val images = loadImages
    val play: Button = root.findViewById(R.id.play)
    /** Favourite: a text button on TV, a heart beside the title on phones. */
    private val favorite: Button = root.findViewById(R.id.favorite)
    private val favoriteIcon: ImageView = root.findViewById(R.id.favoriteIcon)
    private val adapter = EpisodeAdapter(onEpisode)

    private val root = root
    private val actions: LinearLayout = root.findViewById(R.id.actions)
    private val textColumn = actions.parent as ViewGroup
    private val content: LinearLayout = root.findViewById(R.id.content)
    private val tv = app.gimy.tv.GimyApplication.isTv(root.context)
    private var narrow: Boolean? = null

    init {
        applyWidth(root.resources.configuration.screenWidthDp.toFloat())
        // Foldables, split screen, rotation: the screen is not recreated, follow the width.
        if (!tv) app.gimy.tv.ui.Adaptive.onWidth(root) { applyWidth(it) }
        related.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(root.context, androidx.recyclerview.widget.LinearLayoutManager.HORIZONTAL, false)
        related.adapter = relatedAdapter
        related.itemAnimator = null
        episodes.adapter = adapter
        episodes.itemAnimator = null
        episodes.layoutManager = GridLayoutManager(root.context, 4)
        episodes.addOnLayoutChangeListener { v, l, _, r, _, ol, _, or, _ ->
            if (r - l != or - ol) v.post { updateSpanCount(v.width) }
        }
    }

    /**
     * Narrow (phone): the text column is too narrow for the buttons, so they get
     * their own full-width row under the poster, with "網頁版" as an icon.
     * Wide (unfolded, tablet, TV): buttons under the text, bigger poster on phones.
     */
    fun applyWidth(widthDp: Float) {
        val isNarrow = widthDp < app.gimy.tv.ui.Adaptive.WIDE_DP
        if (narrow == isNarrow) return
        narrow = isNarrow
        val d = root.resources.displayMetrics.density
        (actions.parent as? ViewGroup)?.removeView(actions)
        if (isNarrow) {
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = (16 * d).toInt()
            content.addView(actions, content.indexOfChild(root.findViewById(R.id.header)) + 1, lp)
        } else {
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = (16 * d).toInt()
            textColumn.addView(actions, lp)
        }
        play.layoutParams = (play.layoutParams as LinearLayout.LayoutParams).apply {
            width = if (isNarrow) 0 else ViewGroup.LayoutParams.WRAP_CONTENT
            weight = if (isNarrow) 1f else 0f
        }
        root.findViewById<View>(R.id.web).visibility = if (isNarrow) View.GONE else View.VISIBLE
        root.findViewById<View>(R.id.webIcon).visibility = if (isNarrow) View.VISIBLE else View.GONE
        if (!tv) {
            // Phone sizes come from the default resources; make use of an unfolded screen.
            val res = root.resources
            val posterW = if (isNarrow) res.getDimensionPixelSize(R.dimen.detail_poster_w) else (176 * d).toInt()
            val posterH = if (isNarrow) res.getDimensionPixelSize(R.dimen.detail_poster_h) else (264 * d).toInt()
            poster.layoutParams = poster.layoutParams.apply { width = posterW; height = posterH }
            val pad = if (isNarrow) res.getDimensionPixelSize(R.dimen.detail_padding) else (32 * d).toInt()
            content.setPadding(pad, pad, pad, pad)
            title.textSize = if (isNarrow) 22f else 28f
        }
    }

    /** Sets what both favourite controls do. */
    fun onFavorite(action: () -> Unit) {
        favorite.setOnClickListener { action() }
        favoriteIcon.setOnClickListener { action() }
    }

    fun bindFavorite(on: Boolean) {
        favorite.visibility = if (tv) View.VISIBLE else View.GONE
        favoriteIcon.visibility = if (tv) View.GONE else View.VISIBLE
        favorite.text = if (on) "♥  已加入最愛" else "♡  加入最愛"
        favoriteIcon.setImageResource(if (on) R.drawable.ic_favorite else R.drawable.ic_favorite_border)
        favoriteIcon.contentDescription = if (on) "從最愛移除" else "加入最愛"
    }

    fun updateSpanCount(width: Int) {
        val res = episodes.resources
        val min = res.getDimensionPixelSize(R.dimen.episode_min_w) + 8 * res.displayMetrics.density
        (episodes.layoutManager as GridLayoutManager).spanCount = (width / min).toInt().coerceIn(2, 12)
    }

    fun bind(p: WatchPage) {
        title.text = p.title
        meta.text = p.metaLine
        meta.visibility = if (p.metaLine.isBlank()) View.GONE else View.VISIBLE
        updated.text = "更新時間：${p.updatedLabel}"
        updated.visibility = if (p.updatedLabel.isBlank()) View.GONE else View.VISIBLE
        val cards = p.related.map { Card(it.title, it.url, it.poster, "", it.meta) }
        relatedAdapter.submit(cards)
        relatedTitle.visibility = if (cards.isEmpty()) View.GONE else View.VISIBLE
        related.visibility = relatedTitle.visibility
        val who = listOfNotNull(
            p.info("導演")?.let { "導演：$it" },
            (p.info("演員") ?: p.info("主演"))?.let { "演員：$it" },
        ).joinToString("\n")
        people.text = who
        people.visibility = if (who.isBlank()) View.GONE else View.VISIBLE
        description.text = p.description
        description.visibility = if (p.description.isBlank()) View.GONE else View.VISIBLE
        if (images) p.poster?.let { src ->
            poster.load(src)
            backdrop.load(src)
        }
        val many = p.episodes.size > 1
        episodesTitle.visibility = if (many) View.VISIBLE else View.GONE
        episodes.visibility = if (many) View.VISIBLE else View.GONE
        adapter.submit(p.episodes)
        bindProgress(p, null, 0)
    }

    /** Play button text and last-watched mark. [last] must belong to [p]. */
    fun bindProgress(p: WatchPage, last: HistoryEntry?, positionMs: Long) {
        adapter.lastWatchedUrl = last?.episodeUrl
        play.text = if (last != null) {
            val at = if (positionMs > 0) " ${formatTime(positionMs)}" else ""
            if (p.episodes.size > 1) "▶  繼續 ${last.episodeName}$at" else "▶  繼續播放$at"
        } else {
            "▶  播放"
        }
    }

    private class EpisodeAdapter(private val onClick: (Episode) -> Unit) : RecyclerView.Adapter<EpisodeAdapter.Holder>() {
        private var items: List<Episode> = emptyList()
        var lastWatchedUrl: String? = null
            set(value) {
                if (field == value) return
                field = value
                notifyDataSetChanged()
            }

        class Holder(val text: TextView) : RecyclerView.ViewHolder(text)

        fun submit(list: List<Episode>) {
            items = list
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_episode, parent, false) as TextView)

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val ep = items[position]
            holder.text.text = ep.name
            holder.text.isSelected = ep.url == lastWatchedUrl // outlined: watched last
            holder.text.setOnClickListener { onClick(ep) }
        }
    }
}

fun formatTime(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) String.format("%d:%02d:%02d", s / 3600, s % 3600 / 60, s % 60)
    else String.format("%02d:%02d", s / 60, s % 60)
}
