package app.gimy.tv.browse

import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.gimy.tv.AppUa
import app.gimy.tv.GimyApplication
import app.gimy.tv.R
import app.gimy.tv.player.PlaybackStore
import app.gimy.tv.ui.OptionSheet
import coil.load
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** What the screens need from the activity hosting them. */
interface BrowseHost {
    fun openCard(card: Card)
    fun openListing(title: String, url: String)

    /** Plays an episode page in the native player (offline when it is downloaded). */
    fun openPlayer(url: String)

    /** Shows the Cloudflare check for [url]; [done] gets true once it passed. */
    fun verify(url: String, done: (Boolean) -> Unit)
    fun startVoice(done: (String) -> Unit)
    fun voiceAvailable(): Boolean
}

/** A list screen: optional header and chips, a RecyclerView and a loading / error / empty state. */
abstract class ListFragment : Fragment(R.layout.fragment_list) {
    protected lateinit var list: RecyclerView
    protected lateinit var header: LinearLayout
    protected lateinit var chipsScroll: View
    protected lateinit var chips: LinearLayout
    private lateinit var state: View
    private lateinit var stateProgress: View
    private lateinit var stateText: TextView
    private lateinit var stateRetry: Button

    protected val host: BrowseHost get() = requireActivity() as BrowseHost
    protected val client: BrowseClient by lazy { BrowseClient(AppUa.get(requireContext())) }
    protected val isTv: Boolean get() = GimyApplication.isTv(requireContext())
    protected val main = Handler(Looper.getMainLooper())
    private var io: ExecutorService = Executors.newSingleThreadExecutor()
    private var generation = 0

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        list = view.findViewById(R.id.list)
        header = view.findViewById(R.id.header)
        chipsScroll = view.findViewById(R.id.chipsScroll)
        chips = view.findViewById(R.id.chips)
        state = view.findViewById(R.id.state)
        stateProgress = view.findViewById(R.id.stateProgress)
        stateText = view.findViewById(R.id.stateText)
        stateRetry = view.findViewById(R.id.stateRetry)
        list.itemAnimator = null
        if (io.isShutdown) io = Executors.newSingleThreadExecutor()
    }

    override fun onDestroyView() {
        main.removeCallbacksAndMessages(null)
        generation++
        super.onDestroyView()
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    /** Runs [work] in the background. With [replace], results of earlier replacing calls are dropped. */
    protected fun <T> background(replace: Boolean, work: () -> T, done: (Result<T>) -> Unit) {
        val gen = if (replace) ++generation else generation
        io.execute {
            val r = runCatching(work)
            main.post { if (gen == generation && view != null) done(r) }
        }
    }

    protected fun showLoading(text: String = "載入中…") {
        state.visibility = View.VISIBLE
        stateProgress.visibility = View.VISIBLE
        stateText.text = text
        stateRetry.visibility = View.GONE
    }

    protected fun showMessage(text: String, retry: (() -> Unit)? = null) {
        state.visibility = View.VISIBLE
        stateProgress.visibility = View.GONE
        stateText.text = text
        stateRetry.visibility = if (retry != null) View.VISIBLE else View.GONE
        stateRetry.setOnClickListener { retry?.invoke() }
    }

    protected fun hideState() {
        state.visibility = View.GONE
    }

    protected fun errorText(e: Throwable): String = e.message ?: e.javaClass.simpleName

    /** A chip (filters, categories, buttons). */
    protected fun chip(parent: ViewGroup, label: String, selected: Boolean = false, onClick: () -> Unit): TextView {
        val c = layoutInflater.inflate(R.layout.item_tab, parent, false) as TextView
        c.text = label
        c.isSelected = selected
        c.setOnClickListener { onClick() }
        parent.addView(c)
        return c
    }

    /** Grid columns that fit the list width. */
    protected fun gridSpans(width: Int): Int {
        val cardW = resources.getDimensionPixelSize(R.dimen.card_w)
        val avail = width - list.paddingLeft - list.paddingRight
        return (avail / cardW).coerceIn(2, 10)
    }

    protected fun applyGridPadding() {
        val pad = resources.getDimensionPixelSize(R.dimen.row_padding)
        list.setPadding(pad, list.paddingTop, pad, list.paddingBottom)
    }

    /** History entries as cards (newest first). */
    protected fun historyCards(limit: Int = Int.MAX_VALUE): List<Card> =
        PlaybackStore(requireContext()).history().take(limit).map {
            Card(it.title, it.episodeUrl, it.poster, "看到 ${it.episodeName}".takeIf { _ -> it.episodeName.isNotBlank() } ?: "", "")
        }

    /** "重新整理": loads the screen again from the site (not from the short-lived cache). */
    open fun refresh() {}

    /** Phones: a "與電視同步" button above favourites and history. */
    protected fun addSyncButton() {
        header.visibility = View.VISIBLE
        header.removeAllViews()
        chip(header, "⇄  與電視同步") { (activity as? BrowseActivity)?.openSync() }
    }

    /** First focusable view in the list (for the remote). */
    open fun focusContent(): Boolean {
        if (view == null) return false
        val first = list.getChildAt(0) ?: return false
        return findFocusable(first)?.requestFocus() ?: false
    }

    private fun findFocusable(v: View): View? {
        if (v.isFocusable && v.visibility == View.VISIBLE) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findFocusable(v.getChildAt(i))?.let { return it }
        return null
    }
}

/**
 * Home. TV: a hero with the focused poster's details above rows of posters.
 * Phone: sections as short 3-column grids with "更多 ›", like the site's mobile page.
 * Both start with "繼續觀看".
 */
class HomeFragment : ListFragment() {
    private var sections: List<Section>? = null
    private var historyKey = ""
    private var rows: RowsAdapter? = null
    private var grid: SectionGridAdapter? = null
    private var hero: View? = null
    private var pendingHero: Runnable? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val more = { s: Section -> s.moreUrl?.let { host.openListing(s.title, BrowseParser.listingUrl(it)) }; Unit }
        if (isTv) {
            val h = layoutInflater.inflate(R.layout.view_hero, header, false)
            header.setPadding(0, 0, 0, 0)
            header.addView(h, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, resources.getDimensionPixelSize(R.dimen.hero_h)))
            header.visibility = View.VISIBLE
            hero = h
            rows = RowsAdapter(onClick = { host.openCard(it) }, onMore = more, onFocus = { showHero(it) })
            list.layoutManager = LinearLayoutManager(requireContext())
            list.adapter = rows
        } else {
            val g = SectionGridAdapter(3, rowsPerSection = 2, onClick = { host.openCard(it) }, onMore = more)
            grid = g
            val layout = GridLayoutManager(requireContext(), g.columns).apply { spanSizeLookup = g.spanLookup }
            list.layoutManager = layout
            list.adapter = g
            list.addItemDecoration(edgeDecoration { g.columns })
            // Foldables / split screen: more posters per row when there is room.
            app.gimy.tv.ui.Adaptive.onWidth(list) { w ->
                val n = app.gimy.tv.ui.Adaptive.posterColumns(w)
                if (n != g.columns) {
                    layout.spanCount = n
                    g.columns = n
                    list.invalidateItemDecorations()
                }
            }
        }
        if (sections == null) load() else render()
    }

    override fun onResume() {
        super.onResume()
        // Back from the player: "continue watching" may have changed.
        historyChanged()
    }

    /** Re-draws "繼續觀看" when the history is different (player, sync). */
    fun historyChanged() {
        if (view != null && sections != null && historyKey != historyKey()) render()
    }

    private fun historyKey() = PlaybackStore(requireContext()).history().take(20).joinToString { "${it.vodId}:${it.episodeUrl}" }

    override fun refresh() {
        if (view == null) return
        sections = null
        rows?.submit(emptyList())
        grid?.submit(emptyList(), emptyList())
        load(fresh = true)
    }

    private fun load(fresh: Boolean = false) {
        showLoading()
        background(true, { client.load(BrowseParser.SITE + "/", useCache = !fresh) }) { r ->
            r.fold(
                onSuccess = { page ->
                    sections = page.sections.filter { it.items.isNotEmpty() }
                    render()
                    if (sections!!.isEmpty()) showMessage("沒有內容") { load() }
                },
                onFailure = { showMessage("無法載入：${errorText(it)}") { load() } },
            )
        }
    }

    private fun render() {
        historyKey = historyKey()
        val cont = historyCards(20).takeIf { it.isNotEmpty() }?.let { listOf(Section("繼續觀看", null, it)) }.orEmpty()
        hideState()
        rows?.submit(cont + sections.orEmpty())
        grid?.submit(cont, sections.orEmpty())
        if (hero != null) (cont + sections.orEmpty()).firstOrNull()?.items?.firstOrNull()?.let { showHero(it, now = true) }
    }

    /** Updates the TV hero shortly after focus settles (moving fast through a row stays smooth). */
    private fun showHero(card: Card, now: Boolean = false) {
        val h = hero ?: return
        pendingHero?.let { main.removeCallbacks(it) }
        val apply = Runnable {
            h.findViewById<TextView>(R.id.heroTitle).text = card.title
            h.findViewById<TextView>(R.id.heroBadge).apply {
                text = card.badge
                visibility = if (card.badge.isBlank()) View.GONE else View.VISIBLE
            }
            h.findViewById<TextView>(R.id.heroMeta).text = card.meta
            card.poster?.let { h.findViewById<ImageView>(R.id.heroImage).load(it) { crossfade(true) } }
        }
        if (now) apply.run() else {
            pendingHero = apply
            main.postDelayed(apply, 250)
        }
    }

    /**
     * Side margins for the grid posters (posters have their own inner padding),
     * split so that every column keeps the same width.
     */
    private fun edgeDecoration(columnsNow: () -> Int) = object : RecyclerView.ItemDecoration() {
        val edge = resources.getDimensionPixelSize(R.dimen.row_padding)
        override fun getItemOffsets(out: Rect, v: View, parent: RecyclerView, s: RecyclerView.State) {
            val lp = v.layoutParams as? GridLayoutManager.LayoutParams ?: return
            if (lp.spanSize != 1) return
            val columns = columnsNow()
            val i = lp.spanIndex
            out.left = edge - i * 2 * edge / columns
            out.right = (i + 1) * 2 * edge / columns - edge
        }
    }
}

/** TV ranking: one row per category with rank numbers. */
class RowsFragment : ListFragment() {
    companion object {
        fun of(url: String) = RowsFragment().apply { arguments = bundleOf("url" to url) }
    }

    private var sections: List<Section>? = null
    private lateinit var adapter: RowsAdapter

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        adapter = RowsAdapter(onClick = { host.openCard(it) }, onMore = {})
        list.layoutManager = LinearLayoutManager(requireContext())
        list.adapter = adapter
        sections?.let { adapter.submit(it) } ?: load()
    }

    private fun load() {
        showLoading()
        background(true, { client.load(requireArguments().getString("url")!!) }) { r ->
            r.fold(
                onSuccess = { page ->
                    sections = page.sections.filter { it.items.isNotEmpty() }
                    hideState()
                    adapter.submit(sections!!)
                },
                onFailure = { showMessage("無法載入：${errorText(it)}", ::load) },
            )
        }
    }
}

/** Phone ranking: category chips and a ranked list, like the site's ranking page. */
class RankingFragment : ListFragment() {
    private var sections: List<Section>? = null
    private var selected = 0
    private lateinit var adapter: CardAdapter

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        adapter = CardAdapter(CardStyle.LIST, onClick = { host.openCard(it) })
        app.gimy.tv.ui.Adaptive.adaptiveList(list)
        list.adapter = adapter
        if (sections == null) load() else render()
    }

    override fun refresh() {
        if (view == null) return
        sections = null
        adapter.submit(emptyList())
        load(fresh = true)
    }

    private fun load(fresh: Boolean = false) {
        showLoading()
        background(true, { client.load(BrowseParser.SITE + "/label/top.html", useCache = !fresh) }) { r ->
            r.fold(
                onSuccess = { page ->
                    sections = page.sections.filter { it.items.isNotEmpty() }
                    render()
                },
                onFailure = { showMessage("無法載入：${errorText(it)}") { load() } },
            )
        }
    }

    private fun render() {
        val s = sections ?: return
        hideState()
        chips.removeAllViews()
        chipsScroll.visibility = View.VISIBLE
        s.forEachIndexed { i, sec ->
            chip(chips, sec.title, selected = i == selected) {
                selected = i
                render()
                list.scrollToPosition(0)
            }
        }
        adapter.submit(s.getOrNull(selected)?.items.orEmpty())
    }
}

/**
 * A pageable list of posters with the site's filters (categories, "more" pages,
 * search results). Phone categories also get chips to switch category.
 */
open class GridFragment : ListFragment() {
    companion object {
        /** [categories]: show chips to switch between the top-level categories (phone). */
        fun of(url: String, categories: Boolean = false) =
            GridFragment().apply { arguments = bundleOf("url" to url, "categories" to categories) }
    }

    protected lateinit var adapter: CardAdapter
    private lateinit var layout: GridLayoutManager
    protected var currentUrl: String? = null
    private var nextUrl: String? = null
    private var loadingMore = false
    private var filters: List<FilterRow> = emptyList()
    private val seen = HashSet<String>()
    private var category = -1
    private var freshFirst = false // the next first page skips the cache (refresh)

    open val showFilters = true
    open val style: CardStyle get() = CardStyle.GRID

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        adapter = CardAdapter(style, onClick = { host.openCard(it) })
        layout = GridLayoutManager(requireContext(), if (style == CardStyle.LIST) 1 else 3)
        list.layoutManager = layout
        list.adapter = adapter
        if (style == CardStyle.GRID) {
            applyGridPadding()
            list.addOnLayoutChangeListener { v, l, _, r, _, ol, _, or, _ ->
                if (r - l != or - ol) v.post { layout.spanCount = gridSpans(v.width) }
            }
        } else {
            app.gimy.tv.ui.Adaptive.onWidth(list) { w ->
                val n = app.gimy.tv.ui.Adaptive.listColumns(w)
                if (layout.spanCount != n) layout.spanCount = n
            }
        }
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) = maybeLoadMore()
        })
        if (arguments?.getBoolean("categories") == true) renderCategories()
        val start = currentUrl ?: arguments?.getString("url")
        if (start != null && adapter.size == 0) load(start) else renderFilters()
    }

    private fun renderCategories() {
        header.removeAllViews()
        header.visibility = View.VISIBLE
        if (category < 0) category = 0
        BrowseParser.CATEGORIES.forEachIndexed { i, (id, name) ->
            chip(header, name, selected = i == category) {
                category = i
                renderCategories()
                load(BrowseParser.allUrl(id))
            }.also { (it.layoutParams as ViewGroup.MarginLayoutParams).marginEnd = (8 * resources.displayMetrics.density).toInt() }
        }
    }

    private fun maybeLoadMore() {
        if (loadingMore || nextUrl == null) return
        val last = layout.findLastVisibleItemPosition()
        if (last >= adapter.itemCount - layout.spanCount * 2 - 2) loadMore()
    }

    override fun refresh() {
        if (view == null) return
        currentUrl?.let { load(it, fresh = true) }
    }

    /** Starts over at [url] (first page); [fresh]: not from the cache. */
    fun load(url: String, fresh: Boolean = false) {
        freshFirst = fresh
        currentUrl = url
        nextUrl = null
        loadingMore = false
        seen.clear()
        adapter.submit(emptyList())
        showLoading()
        fetch(url, first = true)
    }

    private fun loadMore() {
        val url = nextUrl ?: return
        loadingMore = true
        fetch(url, first = false)
    }

    protected open fun fetch(url: String, first: Boolean) {
        val useCache = !(first && freshFirst)
        background(first, { client.load(url, useCache) }) { r ->
            r.fold(onSuccess = { onPage(it, first) }, onFailure = { onError(it, url, first) })
        }
    }

    protected open fun onError(e: Throwable, url: String, first: Boolean) {
        loadingMore = false
        if (!first && e is NotFoundException) {
            nextUrl = null // past the last page: there is nothing more
            return
        }
        if (first) showMessage("無法載入：${errorText(e)}") { load(url) }
        else Toast.makeText(requireContext(), "下一頁載入失敗：${errorText(e)}", Toast.LENGTH_SHORT).show()
    }

    protected fun onPage(page: ListPage, first: Boolean) {
        loadingMore = false
        nextUrl = page.nextUrl
        val fresh = page.items.filter { seen.add(it.url) }
        if (first) {
            adapter.submit(fresh)
            if (showFilters) {
                filters = page.filters
                renderFilters()
            }
            if (fresh.isEmpty()) showMessage(emptyText()) else hideState()
            list.scrollToPosition(0)
        } else {
            adapter.append(fresh)
        }
        list.post { maybeLoadMore() } // a short page may not fill the screen
    }

    protected open fun emptyText() = "沒有影片"

    /** Filter chips: "地區 ▾" while unset, the chosen value (highlighted) once set. */
    private fun renderFilters() {
        if (!showFilters || view == null) return
        chips.removeAllViews()
        val rows = filters
        chipsScroll.visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
        for (row in rows) {
            val sel = row.selected?.takeIf { it.name != "全部" && it != row.options.firstOrNull() }
            chip(chips, "${sel?.name ?: row.label} ▾", selected = sel != null) { chooseFilter(row) }
                .also { (it.layoutParams as ViewGroup.MarginLayoutParams).marginEnd = (8 * resources.displayMetrics.density).toInt() }
        }
    }

    private fun chooseFilter(row: FilterRow) {
        OptionSheet.show(requireContext(), row.label, options = row.options.map { opt ->
            OptionSheet.Option(opt.name, selected = opt.active) { load(opt.url) }
        })
    }
}

/** Search box + results (list on phones, grid on TV). Search pages are behind a Cloudflare check and a 5 s limit. */
class SearchFragment : GridFragment() {
    companion object {
        private const val MIN_INTERVAL_MS = 5_500L
        private var lastRequestAt = 0L

        fun of(query: String? = null) = SearchFragment().apply { arguments = bundleOf("q" to query) }
    }

    override val showFilters = false
    override val style: CardStyle get() = if (isTv) CardStyle.GRID else CardStyle.LIST
    private lateinit var input: EditText
    private var retriedRateLimit = false
    private var lastQuery = ""

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        header.visibility = View.VISIBLE
        header.removeAllViews()
        val d = resources.displayMetrics.density
        input = EditText(requireContext()).apply {
            hint = "搜尋影片、演員…"
            setHintTextColor(requireContext().getColor(R.color.text_secondary))
            setTextColor(requireContext().getColor(R.color.text_primary))
            textSize = 17f
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            background = requireContext().getDrawable(R.drawable.search_field_bg)
            setPadding((18 * d).toInt(), (10 * d).toInt(), (18 * d).toInt(), (10 * d).toInt())
            setOnEditorActionListener { _, actionId, event ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH || event?.keyCode == KeyEvent.KEYCODE_ENTER) {
                    submit()
                    true
                } else false
            }
        }
        header.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        fun iconButton(icon: Int, label: String, onClick: () -> Unit) {
            val b = ImageButton(requireContext()).apply {
                setImageResource(icon)
                imageTintList = requireContext().getColorStateList(R.color.on_focus_text)
                background = requireContext().getDrawable(R.drawable.icon_btn_bg)
                contentDescription = label
                setOnClickListener { onClick() }
            }
            header.addView(b, LinearLayout.LayoutParams((48 * d).toInt(), (48 * d).toInt()).apply { marginStart = (6 * d).toInt() })
        }
        iconButton(R.drawable.ic_search, "搜尋") { submit() }
        if (host.voiceAvailable()) iconButton(R.drawable.ic_mic, "語音搜尋") { host.startVoice { text -> input.setText(text); submit() } }
        val q = arguments?.getString("q")
        if (!q.isNullOrBlank() && currentUrl == null) {
            input.setText(q)
            submit()
        } else if (currentUrl == null) {
            showMessage("輸入片名或演員搜尋")
        }
    }

    /** TV: entering the search screen starts in the search box. */
    override fun focusContent(): Boolean {
        if (!::input.isInitialized || view == null) return false
        return input.requestFocus()
    }

    fun isInput(v: View?): Boolean = ::input.isInitialized && v === input

    fun focusInput(showKeyboard: Boolean) {
        if (!::input.isInitialized) return
        input.requestFocus()
        if (showKeyboard) input.post {
            requireContext().getSystemService(InputMethodManager::class.java)?.showSoftInput(input, 0)
        }
    }

    private fun submit() {
        val q = input.text.toString().trim()
        if (q.isEmpty()) return
        requireContext().getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(input.windowToken, 0)
        retriedRateLimit = false
        lastQuery = q
        if (isTv) {
            // TV: typing with the remote is slow; start the next search from an empty box.
            input.setText("")
            input.hint = "「$q」的搜尋結果　·　輸入新的關鍵字"
        }
        load(BrowseParser.searchUrl(q))
    }

    override fun emptyText() = "找不到「$lastQuery」相關的影片"

    override fun fetch(url: String, first: Boolean) {
        // One search request every 5 s (site rule): wait if needed.
        val wait = lastRequestAt + MIN_INTERVAL_MS - SystemClock.elapsedRealtime()
        if (wait > 0) {
            if (first) showLoading("搜尋中…")
            // A newer search may have started meanwhile: then skip this one.
            main.postDelayed({ if (view != null && (!first || url == currentUrl)) doFetch(url, first) }, wait)
        } else {
            doFetch(url, first)
        }
    }

    private fun doFetch(url: String, first: Boolean) {
        lastRequestAt = SystemClock.elapsedRealtime()
        if (first) showLoading("搜尋中…")
        super.fetch(url, first)
    }

    override fun onError(e: Throwable, url: String, first: Boolean) {
        when (e) {
            is ChallengeException -> {
                showLoading("正在進行安全驗證…")
                host.verify(url) { ok ->
                    if (view == null) return@verify
                    if (!ok) {
                        showMessage("需要通過安全驗證才能搜尋") { load(url) }
                        return@verify
                    }
                    // The verification page already holds the results.
                    val html = VerifyActivity.takeHtml(url)
                    if (html != null) {
                        runCatching { client.parseHtml(html, url) }.fold(
                            onSuccess = { onPage(it, first) },
                            onFailure = { super.onError(it, url, first) },
                        )
                    } else {
                        fetch(url, first)
                    }
                }
            }

            is RateLimitedException -> {
                if (!retriedRateLimit) {
                    retriedRateLimit = true
                    lastRequestAt = SystemClock.elapsedRealtime()
                    fetch(url, first)
                } else {
                    super.onError(e, url, first)
                }
            }

            else -> super.onError(e, url, first)
        }
    }
}

/** Everything watched on this device. Phone: list with a remove button; TV: grid (long-press to remove). */
class HistoryFragment : ListFragment() {
    private lateinit var adapter: CardAdapter

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val style = if (isTv) CardStyle.GRID else CardStyle.LIST
        adapter = CardAdapter(style, onClick = { host.openCard(it) }, onRemove = { confirmRemove(it) })
        if (style == CardStyle.GRID) {
            val layout = GridLayoutManager(requireContext(), 3)
            list.layoutManager = layout
            applyGridPadding()
            list.addOnLayoutChangeListener { v, l, _, r, _, ol, _, or, _ ->
                if (r - l != or - ol) v.post { layout.spanCount = gridSpans(v.width) }
            }
        } else {
            app.gimy.tv.ui.Adaptive.adaptiveList(list)
        }
        list.adapter = adapter
        if (!isTv) addSyncButton()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun refresh() {
        if (view == null) return
        val items = historyCards()
        adapter.submit(items)
        if (items.isEmpty()) showMessage("還沒有觀看紀錄\n看過的影片會出現在這裡") else hideState()
    }

    private fun confirmRemove(card: Card) {
        val store = PlaybackStore(requireContext())
        val entry = store.history().firstOrNull { it.episodeUrl == card.url } ?: return
        OptionSheet.show(
            requireContext(), "移除觀看紀錄", "從觀看紀錄移除「${card.title}」？",
            listOf(
                OptionSheet.Option("移除", R.drawable.ic_delete) {
                    store.removeHistory(entry.vodId)
                    refresh()
                },
                OptionSheet.Option("取消", R.drawable.ic_close),
            ),
        )
    }
}

/** "我的最愛". Phone: list with a remove button; TV: grid (long-press to remove). */
class FavoritesFragment : ListFragment() {
    private lateinit var adapter: CardAdapter

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val style = if (isTv) CardStyle.GRID else CardStyle.LIST
        adapter = CardAdapter(style, onClick = { host.openCard(it) }, onRemove = { confirmRemove(it) })
        if (style == CardStyle.GRID) {
            val layout = GridLayoutManager(requireContext(), 3)
            list.layoutManager = layout
            applyGridPadding()
            list.addOnLayoutChangeListener { v, l, _, r, _, ol, _, or, _ ->
                if (r - l != or - ol) v.post { layout.spanCount = gridSpans(v.width) }
            }
        } else {
            app.gimy.tv.ui.Adaptive.adaptiveList(list)
        }
        list.adapter = adapter
        if (!isTv) addSyncButton()
    }

    override fun onResume() {
        super.onResume()
        refresh() // back from a show page: it may have been added or removed
    }

    override fun refresh() {
        if (view == null) return
        val history = PlaybackStore(requireContext()).history()
        val items = FavoriteStore(requireContext()).list().map { f ->
            val seen = history.firstOrNull { it.vodId.toString() == f.key }?.episodeName.orEmpty()
            Card(f.title, f.url, f.poster, if (seen.isBlank()) "" else "看到 $seen", f.meta)
        }
        adapter.submit(items)
        if (items.isEmpty()) showMessage("還沒有最愛的影片\n在影片介紹頁按愛心就能加入") else hideState()
    }

    private fun confirmRemove(card: Card) {
        val store = FavoriteStore(requireContext())
        val entry = store.list().firstOrNull { it.url == card.url } ?: return
        OptionSheet.show(
            requireContext(), "移除最愛", "從我的最愛移除「${card.title}」？",
            listOf(
                OptionSheet.Option("移除", R.drawable.ic_delete) {
                    store.remove(entry.key)
                    refresh()
                },
                OptionSheet.Option("取消", R.drawable.ic_close),
            ),
        )
    }
}
