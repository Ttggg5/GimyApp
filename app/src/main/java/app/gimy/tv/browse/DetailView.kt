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
class DetailView(root: View, loadImages: Boolean = true, onEpisode: (Episode) -> Unit) {
    private val backdrop: ImageView = root.findViewById(R.id.backdrop)
    private val poster: ImageView = root.findViewById(R.id.poster)
    private val title: TextView = root.findViewById(R.id.title)
    private val meta: TextView = root.findViewById(R.id.meta)
    private val people: TextView = root.findViewById(R.id.people)
    private val description: TextView = root.findViewById(R.id.description)
    private val episodesTitle: View = root.findViewById(R.id.episodesTitle)
    private val episodes: RecyclerView = root.findViewById(R.id.episodes)
    private val images = loadImages
    val play: Button = root.findViewById(R.id.play)
    private val adapter = EpisodeAdapter(onEpisode)

    init {
        // Phones: the text column is too narrow for the buttons; put them on
        // their own full-width row under the poster.
        if (root.resources.configuration.screenWidthDp < 600) {
            val actions: LinearLayout = root.findViewById(R.id.actions)
            val content: LinearLayout = root.findViewById(R.id.content)
            (actions.parent as ViewGroup).removeView(actions)
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = (16 * root.resources.displayMetrics.density).toInt()
            content.addView(actions, content.indexOfChild(root.findViewById(R.id.header)) + 1, lp)
            play.layoutParams = (play.layoutParams as LinearLayout.LayoutParams).apply {
                width = 0
                weight = 1f
            }
            root.findViewById<View>(R.id.web).visibility = View.GONE
            root.findViewById<View>(R.id.webIcon).visibility = View.VISIBLE
        }
        episodes.adapter = adapter
        episodes.itemAnimator = null
        episodes.layoutManager = GridLayoutManager(root.context, 4)
        episodes.addOnLayoutChangeListener { v, l, _, r, _, ol, _, or, _ ->
            if (r - l != or - ol) v.post { updateSpanCount(v.width) }
        }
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
