package app.gimy.tv.browse

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.widget.AppCompatImageView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.gimy.tv.R
import coil.load

/** Poster with a fixed 2:3 aspect ratio. */
class PosterImageView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    AppCompatImageView(context, attrs) {
    init {
        scaleType = ScaleType.CENTER_CROP
        outlineProvider = ViewOutlineProvider.BACKGROUND
        clipToOutline = true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, w * 3 / 2)
    }
}

/** Grows the focused card a little (TV remote). */
private val focusZoom = View.OnFocusChangeListener { v, has ->
    val s = if (has) 1.08f else 1f
    v.animate().scaleX(s).scaleY(s).setDuration(120).start()
    v.translationZ = if (has) 8f else 0f
}

/** Shows a [Card] in item_card.xml. Set [loadImages] false in screenshot tests. */
fun bindCard(view: View, card: Card, loadImages: Boolean, onClick: (Card) -> Unit) {
    val poster: ImageView = view.findViewById(R.id.poster)
    view.findViewById<TextView>(R.id.title).text = card.title
    view.findViewById<TextView>(R.id.badge).apply {
        text = card.badge
        visibility = if (card.badge.isBlank()) View.GONE else View.VISIBLE
    }
    view.findViewById<TextView>(R.id.rank).apply {
        text = card.rank?.toString().orEmpty()
        visibility = if (card.rank == null) View.GONE else View.VISIBLE
    }
    if (loadImages) {
        if (card.poster != null) poster.load(card.poster) { placeholder(R.drawable.poster_frame) }
        else poster.setImageDrawable(null)
    }
    view.contentDescription = card.title
    view.onFocusChangeListener = focusZoom
    view.setOnClickListener { onClick(card) }
}

/** Cards of one row (horizontal) or of a grid. A trailing "more" tile when [onMore] is set. */
class CardAdapter(
    private val grid: Boolean,
    private val loadImages: Boolean = true,
    private val onClick: (Card) -> Unit,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var items: List<Card> = emptyList()
    private var onMore: (() -> Unit)? = null

    class Holder(v: View) : RecyclerView.ViewHolder(v)

    fun submit(list: List<Card>, more: (() -> Unit)? = null) {
        items = list
        onMore = more
        notifyDataSetChanged()
    }

    fun append(list: List<Card>) {
        val start = items.size
        items = items + list
        notifyItemRangeInserted(start, list.size)
    }

    val size: Int get() = items.size

    override fun getItemCount() = items.size + if (onMore != null) 1 else 0

    override fun getItemViewType(position: Int) = if (position < items.size) 0 else 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        val v = inflater.inflate(if (viewType == 0) R.layout.item_card else R.layout.item_more, parent, false)
        if (grid) v.layoutParams = v.layoutParams.apply { width = ViewGroup.LayoutParams.MATCH_PARENT }
        return Holder(v)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (position < items.size) {
            bindCard(holder.itemView, items[position], loadImages, onClick)
        } else {
            holder.itemView.onFocusChangeListener = focusZoom
            holder.itemView.setOnClickListener { onMore?.invoke() }
        }
    }
}

/** Vertical list of [Section]s, each a horizontal row of cards. */
class RowsAdapter(
    private val loadImages: Boolean = true,
    private val onClick: (Card) -> Unit,
    private val onMore: (Section) -> Unit,
) : RecyclerView.Adapter<RowsAdapter.Holder>() {

    private var sections: List<Section> = emptyList()
    private val pool = RecyclerView.RecycledViewPool()

    class Holder(v: View) : RecyclerView.ViewHolder(v) {
        val title: TextView = v.findViewById(R.id.rowTitle)
        val list: RecyclerView = v.findViewById(R.id.rowList)
    }

    fun submit(list: List<Section>) {
        sections = list
        notifyDataSetChanged()
    }

    override fun getItemCount() = sections.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_row, parent, false)
        val h = Holder(v)
        h.list.layoutManager = LinearLayoutManager(parent.context, LinearLayoutManager.HORIZONTAL, false)
        h.list.setRecycledViewPool(pool)
        h.list.itemAnimator = null
        h.list.adapter = CardAdapter(grid = false, loadImages = loadImages, onClick = onClick)
        return h
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val s = sections[position]
        holder.title.text = s.title
        holder.title.visibility = if (s.title.isBlank()) View.GONE else View.VISIBLE
        (holder.list.adapter as CardAdapter).submit(s.items, s.moreUrl?.let { { onMore(s) } })
        holder.list.scrollToPosition(0)
    }
}
