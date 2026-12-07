package app.gimy.tv.browse

import android.app.AlertDialog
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
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.gimy.tv.AppUa
import app.gimy.tv.R
import app.gimy.tv.player.PlaybackStore
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** What the screens need from the activity hosting them. */
interface BrowseHost {
    fun openCard(card: Card)
    fun openListing(title: String, url: String)

    /** Shows the Cloudflare check for [url]; [done] gets true once it passed. */
    fun verify(url: String, done: (Boolean) -> Unit)
    fun startVoice(done: (String) -> Unit)
    fun voiceAvailable(): Boolean
}

/** A list screen: optional header, a RecyclerView and a loading / error / empty state. */
abstract class ListFragment : Fragment(R.layout.fragment_list) {
    protected lateinit var list: RecyclerView
    protected lateinit var header: LinearLayout
    private lateinit var state: View
    private lateinit var stateProgress: View
    private lateinit var stateText: TextView
    private lateinit var stateRetry: Button

    protected val host: BrowseHost get() = requireActivity() as BrowseHost
    protected val client: BrowseClient by lazy { BrowseClient(AppUa.get(requireContext())) }
    protected val main = Handler(Looper.getMainLooper())
    private var io: ExecutorService = Executors.newSingleThreadExecutor()
    private var generation = 0

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        list = view.findViewById(R.id.list)
        header = view.findViewById(R.id.header)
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

    /**
     * Runs [work] in the background. With [replace], results of earlier
     * replacing calls are dropped (a newer load superseded them).
     */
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

    /** First focusable item of the list, for the remote. */
    fun focusContent(): Boolean {
        if (!::list.isInitialized) return false
        val first = list.getChildAt(0) ?: return false
        return findFocusable(first)?.requestFocus() ?: false
    }

    private fun findFocusable(v: View): View? {
        if (v.isFocusable && v.visibility == View.VISIBLE) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findFocusable(v.getChildAt(i))?.let { return it }
        return null
    }
}

/** Rows of posters: the home page (with "continue watching") and the ranking. */
class RowsFragment : ListFragment() {
    companion object {
        fun of(url: String, withHistory: Boolean) = RowsFragment().apply {
            arguments = bundleOf("url" to url, "history" to withHistory)
        }
    }

    private val url get() = requireArguments().getString("url")!!
    private val withHistory get() = requireArguments().getBoolean("history")
    private var sections: List<Section>? = null
    private var historyKey = ""
    private lateinit var adapter: RowsAdapter

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        adapter = RowsAdapter(
            onClick = { host.openCard(it) },
            onMore = { s -> s.moreUrl?.let { host.openListing(s.title, BrowseParser.listingUrl(it)) } },
        )
        list.layoutManager = LinearLayoutManager(requireContext())
        list.adapter = adapter
        if (sections == null) load() else render()
    }

    override fun onResume() {
        super.onResume()
        // Coming back from the player: the "continue watching" row may have changed.
        if (withHistory && sections != null && historyKey != currentHistoryKey()) render()
    }

    private fun load() {
        showLoading()
        background(true, { client.load(url) }) { r ->
            r.fold(
                onSuccess = { page ->
                    sections = page.sections.filter { it.items.isNotEmpty() }
                    render()
                    if (sections!!.isEmpty()) showMessage("沒有內容", ::load)
                },
                onFailure = { showMessage("無法載入：${errorText(it)}", ::load) },
            )
        }
    }

    private fun currentHistoryKey() =
        if (withHistory) PlaybackStore(requireContext()).history().take(20).joinToString { "${it.vodId}:${it.episodeUrl}" } else ""

    private fun render() {
        val rows = ArrayList<Section>()
        if (withHistory) {
            historyKey = currentHistoryKey()
            val cards = PlaybackStore(requireContext()).history().take(20).map {
                Card(it.title, it.episodeUrl, it.poster, it.episodeName, "")
            }
            if (cards.isNotEmpty()) rows += Section("繼續觀看", null, cards)
        }
        rows += sections.orEmpty()
        hideState()
        adapter.submit(rows)
    }
}

/** A pageable grid of posters with the site's filters (category tabs, "more" pages). */
open class GridFragment : ListFragment() {
    companion object {
        fun of(url: String) = GridFragment().apply { arguments = bundleOf("url" to url) }
    }

    protected lateinit var adapter: CardAdapter
    private lateinit var layout: GridLayoutManager
    protected var currentUrl: String? = null
    private var nextUrl: String? = null
    private var loadingMore = false
    private var filters: List<FilterRow> = emptyList()
    private val seen = HashSet<String>()

    open val showFilters = true

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        adapter = CardAdapter(grid = true, onClick = { host.openCard(it) })
        layout = GridLayoutManager(requireContext(), 3)
        list.layoutManager = layout
        list.adapter = adapter
        val pad = resources.getDimensionPixelSize(R.dimen.row_padding)
        list.setPadding(pad, list.paddingTop, pad, list.paddingBottom)
        list.addOnLayoutChangeListener { v, l, _, r, _, ol, _, or, _ ->
            if (r - l != or - ol) v.post { updateSpans() }
        }
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) = maybeLoadMore()
        })
        val start = currentUrl ?: arguments?.getString("url")
        if (start != null && adapter.size == 0) load(start) else if (filters.isNotEmpty()) renderFilters()
    }

    private fun updateSpans() {
        val cardW = resources.getDimensionPixelSize(R.dimen.card_w)
        val avail = list.width - list.paddingLeft - list.paddingRight
        layout.spanCount = (avail / cardW).coerceIn(2, 10)
    }

    private fun maybeLoadMore() {
        if (loadingMore || nextUrl == null) return
        val last = layout.findLastVisibleItemPosition()
        if (last >= adapter.itemCount - layout.spanCount * 2) loadMore()
    }

    /** Starts over at [url] (first page). */
    fun load(url: String) {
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
        background(first, { client.load(url) }) { r ->
            r.fold(onSuccess = { onPage(it, first) }, onFailure = { onError(it, url, first) })
        }
    }

    protected open fun onError(e: Throwable, url: String, first: Boolean) {
        loadingMore = false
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

    private fun renderFilters() {
        header.removeAllViews()
        header.visibility = if (filters.isEmpty()) View.GONE else View.VISIBLE
        for (row in filters) {
            val b = layoutInflater.inflate(R.layout.item_tab, header, false) as TextView
            b.text = "${row.label}：${row.selected?.name ?: "全部"} ▾"
            b.setOnClickListener { chooseFilter(row) }
            header.addView(b)
        }
    }

    private fun chooseFilter(row: FilterRow) {
        val names = row.options.map { it.name }.toTypedArray()
        AlertDialog.Builder(requireContext())
            .setTitle(row.label)
            .setSingleChoiceItems(names, row.options.indexOfFirst { it.active }) { d, i ->
                d.dismiss()
                load(row.options[i].url)
            }
            .show()
    }
}

/** Search box + results grid. Search pages are behind a Cloudflare check and a 5 s limit. */
class SearchFragment : GridFragment() {
    companion object {
        private const val MIN_INTERVAL_MS = 5_500L
        private var lastRequestAt = 0L
    }

    override val showFilters = false
    private lateinit var input: EditText
    private var retriedRateLimit = false

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        header.visibility = View.VISIBLE
        header.removeAllViews()
        val d = resources.displayMetrics.density
        input = EditText(requireContext()).apply {
            hint = "片名、演員…"
            setHintTextColor(0x99FFFFFF.toInt())
            setTextColor(0xFFFFFFFF.toInt())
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
        fun button(label: String, onClick: () -> Unit) {
            val b = layoutInflater.inflate(R.layout.item_tab, header, false) as TextView
            b.text = label
            b.setOnClickListener { onClick() }
            (b.layoutParams as ViewGroup.MarginLayoutParams).marginStart = (8 * d).toInt()
            header.addView(b)
        }
        button("搜尋") { submit() }
        if (host.voiceAvailable()) button("🎤 語音") { host.startVoice { text -> input.setText(text); submit() } }
        if (currentUrl == null) showMessage("輸入片名或演員，按「搜尋」")
    }

    fun focusInput() {
        input.requestFocus()
    }

    private fun submit() {
        val q = input.text.toString().trim()
        if (q.isEmpty()) return
        (requireContext().getSystemService(InputMethodManager::class.java))?.hideSoftInputFromWindow(input.windowToken, 0)
        retriedRateLimit = false
        load(BrowseParser.searchUrl(q))
    }

    override fun emptyText() = "找不到「${input.text.toString().trim()}」相關的影片"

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

/** Everything watched in this app (local). */
class HistoryFragment : ListFragment() {
    private lateinit var adapter: CardAdapter

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        adapter = CardAdapter(grid = true, onClick = { host.openCard(it) })
        val layout = GridLayoutManager(requireContext(), 3)
        list.layoutManager = layout
        list.adapter = adapter
        val pad = resources.getDimensionPixelSize(R.dimen.row_padding)
        list.setPadding(pad, list.paddingTop, pad, list.paddingBottom)
        list.addOnLayoutChangeListener { v, l, _, r, _, ol, _, or, _ ->
            if (r - l != or - ol) v.post {
                layout.spanCount = ((v.width - v.paddingLeft - v.paddingRight) /
                    resources.getDimensionPixelSize(R.dimen.card_w)).coerceIn(2, 10)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val items = PlaybackStore(requireContext()).history().map {
            Card(it.title, it.episodeUrl, it.poster, it.episodeName, "")
        }
        adapter.submit(items)
        if (items.isEmpty()) showMessage("還沒有觀看紀錄") else hideState()
    }
}
