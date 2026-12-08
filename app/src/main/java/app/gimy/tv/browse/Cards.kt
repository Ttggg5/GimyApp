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
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.gimy.tv.R
import coil.load

/** Poster with a fixed 2:3 aspect ratio and rounded corners (from its background). */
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

/** How a list of cards is laid out. */
enum class CardStyle { ROW, GRID, LIST }

/** Grows the focused card a little (TV remote). */
private fun zoomOnFocus(v: View, has: Boolean) {
    val s = if (has) 1.07f else 1f
    v.animate().scaleX(s).scaleY(s).setDuration(120).start()
    v.translationZ = if (has) 8f else 0f
}

/** Shows a [Card] in item_card.xml / item_list_card.xml. Set [loadImages] false in screenshot tests. */
fun bindCard(
    view: View,
    card: Card,
    loadImages: Boolean,
    onClick: (Card) -> Unit,
    onFocus: ((Card) -> Unit)? = null,
    onLongClick: ((Card) -> Unit)? = null,
    zoom: Boolean = true,
) {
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
    view.findViewById<TextView?>(R.id.meta)?.apply {
        val list = view.findViewById<View?>(R.id.remove) != null // item_list_card always shows it
        val show = card.meta.isNotBlank() && (list || resources.getBoolean(R.bool.card_show_meta))
        text = card.meta
        visibility = if (show) View.VISIBLE else View.GONE
    }
    if (loadImages) {
        if (card.poster != null) poster.load(card.poster) { placeholder(R.drawable.poster_frame) }
        else poster.setImageDrawable(null)
    }
    view.contentDescription = card.title
    view.setOnFocusChangeListener { v, has ->
        if (zoom) zoomOnFocus(v, has)
        if (has) onFocus?.invoke(card)
    }
    view.setOnClickListener { onClick(card) }
    if (onLongClick != null) view.setOnLongClickListener { onLongClick(card); true }
    else view.setOnLongClickListener(null)
}

/** Cards of one row, grid or list. A trailing "more" tile (rows) when [submit] gets one. */
class CardAdapter(
    private val style: CardStyle,
    private val loadImages: Boolean = true,
    private val onClick: (Card) -> Unit,
    private val onFocus: ((Card) -> Unit)? = null,
    private val onRemove: ((Card) -> Unit)? = null,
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
        val layout = when {
            viewType == 1 -> R.layout.item_more
            style == CardStyle.LIST -> R.layout.item_list_card
            else -> R.layout.item_card
        }
        val v = inflater.inflate(layout, parent, false)
        if (style == CardStyle.GRID) v.layoutParams = v.layoutParams.apply { width = ViewGroup.LayoutParams.MATCH_PARENT }
        return Holder(v)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (position < items.size) {
            val card = items[position]
            bindCard(
                holder.itemView, card, loadImages, onClick, onFocus,
                onLongClick = onRemove?.let { { c: Card -> it(c) } },
                zoom = style != CardStyle.LIST,
            )
            holder.itemView.findViewById<View?>(R.id.remove)?.apply {
                visibility = if (onRemove != null) View.VISIBLE else View.GONE
                setOnClickListener { onRemove?.invoke(card) }
            }
        } else {
            holder.itemView.setOnFocusChangeListener { v, has -> zoomOnFocus(v, has) }
            holder.itemView.setOnClickListener { onMore?.invoke() }
        }
    }
}

/** TV: vertical list of [Section]s, each a horizontal row of cards. */
class RowsAdapter(
    private val loadImages: Boolean = true,
    private val onClick: (Card) -> Unit,
    private val onMore: (Section) -> Unit,
    private val onFocus: ((Card) -> Unit)? = null,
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
        h.list.adapter = CardAdapter(CardStyle.ROW, loadImages, onClick, onFocus)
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

/**
 * Phone home: each section is a header ("更多 ›") and a few posters in a
 * 3-column grid, like the site's mobile layout. A "continue watching"
 * section is shown as one horizontal row instead.
 */
class SectionGridAdapter(
    initialColumns: Int,
    /** Rows of posters per section ("更多 ›" shows the rest). */
    private val rowsPerSection: Int,
    private val loadImages: Boolean = true,
    private val onClick: (Card) -> Unit,
    private val onMore: (Section) -> Unit,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private sealed class Item {
        data class Header(val section: Section) : Item()
        data class Poster(val card: Card) : Item()
        data class Row(val section: Section) : Item()
    }

    private var items: List<Item> = emptyList()
    private var lastRows: List<Section> = emptyList()
    private var lastSections: List<Section> = emptyList()

    /** Posters per row; changing it (fold / unfold) re-lays the sections out. */
    var columns: Int = initialColumns
        set(value) {
            if (field == value) return
            field = value
            submit(lastRows, lastSections)
        }

    class Holder(v: View) : RecyclerView.ViewHolder(v)

    /** [rowSections] are shown as horizontal rows (e.g. continue watching). */
    fun submit(rowSections: List<Section>, sections: List<Section>) {
        lastRows = rowSections
        lastSections = sections
        val out = ArrayList<Item>()
        rowSections.filter { it.items.isNotEmpty() }.forEach { out += Item.Row(it) }
        sections.filter { it.items.isNotEmpty() }.forEach { s ->
            out += Item.Header(s)
            s.items.take(columns * rowsPerSection).forEach { out += Item.Poster(it) }
        }
        items = out
        notifyDataSetChanged()
    }

    /** Full-width items span all columns. */
    val spanLookup = object : GridLayoutManager.SpanSizeLookup() {
        // The current column count (not the constructor's): headers and rows span the full width.
        override fun getSpanSize(position: Int) = if (items.getOrNull(position) is Item.Poster) 1 else this@SectionGridAdapter.columns
    }

    override fun getItemCount() = items.size

    override fun getItemViewType(position: Int) = when (items[position]) {
        is Item.Header -> 0
        is Item.Poster -> 1
        is Item.Row -> 2
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inf = LayoutInflater.from(parent.context)
        val v = when (viewType) {
            0 -> inf.inflate(R.layout.item_section_header, parent, false)
            1 -> inf.inflate(R.layout.item_card, parent, false).also {
                it.layoutParams = it.layoutParams.apply { width = ViewGroup.LayoutParams.MATCH_PARENT }
            }
            else -> inf.inflate(R.layout.item_row, parent, false).also { row ->
                val list = row.findViewById<RecyclerView>(R.id.rowList)
                list.layoutManager = LinearLayoutManager(parent.context, LinearLayoutManager.HORIZONTAL, false)
                list.itemAnimator = null
                list.adapter = CardAdapter(CardStyle.ROW, loadImages, onClick)
            }
        }
        return Holder(v)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val v = holder.itemView
        when (val item = items[position]) {
            is Item.Header -> {
                v.findViewById<TextView>(R.id.sectionTitle).text = item.section.title
                v.findViewById<View>(R.id.sectionMore).apply {
                    visibility = if (item.section.moreUrl != null) View.VISIBLE else View.GONE
                    setOnClickListener { onMore(item.section) }
                }
            }
            is Item.Poster -> bindCard(v, item.card, loadImages, onClick, zoom = false)
            is Item.Row -> {
                v.findViewById<TextView>(R.id.rowTitle).text = item.section.title
                (v.findViewById<RecyclerView>(R.id.rowList).adapter as CardAdapter).submit(item.section.items)
            }
        }
    }
}
