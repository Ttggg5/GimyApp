package app.gimy.tv.browse

import android.content.Context
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import app.gimy.tv.R
import app.gimy.tv.download.DownloadsFragment

/** Phone "我的": favourites, watch history and downloads in one place. (TV has them in its rail.) */
class LibraryFragment : Fragment(R.layout.fragment_library) {

    enum class Tab(val label: String) { FAVORITES("最愛"), HISTORY("紀錄"), DOWNLOADS("下載") }

    var tab = Tab.FAVORITES
        private set
    private lateinit var tabs: LinearLayout

    private fun prefs() = requireContext().getSharedPreferences("gimy", Context.MODE_PRIVATE)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        tabs = view.findViewById(R.id.libraryTabs)
        val wanted = arguments?.getString(ARG_TAB) ?: savedInstanceState?.getString(ARG_TAB) ?: prefs().getString(PREF_TAB, null)
        tab = Tab.entries.firstOrNull { it.name == wanted } ?: Tab.FAVORITES
        arguments?.remove(ARG_TAB)
        Tab.entries.forEach { t ->
            val chip = layoutInflater.inflate(R.layout.item_tab, tabs, false) as TextView
            chip.text = t.label
            chip.setOnClickListener { select(t) }
            tabs.addView(chip)
            (chip.layoutParams as ViewGroup.MarginLayoutParams).marginEnd = (8 * resources.displayMetrics.density).toInt()
        }
        view.findViewById<View>(R.id.librarySync).setOnClickListener { (activity as? BrowseActivity)?.openSync() }
        select(tab)
    }

    fun select(t: Tab) {
        tab = t
        if (view == null) {
            arguments?.putString(ARG_TAB, t.name) // not on screen yet (opened from a notification)
            return
        }
        prefs().edit().putString(PREF_TAB, t.name).apply()
        for (i in 0 until tabs.childCount) tabs.getChildAt(i).isSelected = i == t.ordinal
        // Downloads stay on this device: nothing to sync there.
        requireView().findViewById<View>(R.id.librarySync).visibility = if (t == Tab.DOWNLOADS) View.INVISIBLE else View.VISIBLE
        val fm = childFragmentManager
        val tx = fm.beginTransaction()
        Tab.entries.filter { it != t }.forEach { other -> fm.findFragmentByTag(other.name)?.let { tx.hide(it) } }
        val existing = fm.findFragmentByTag(t.name)
        if (existing != null) tx.show(existing) else tx.add(R.id.libraryContent, make(t), t.name)
        tx.commitNow()
        (existing as? ListFragment)?.refresh()
    }

    private fun make(t: Tab): ListFragment = when (t) {
        Tab.FAVORITES -> FavoritesFragment()
        Tab.HISTORY -> HistoryFragment()
        Tab.DOWNLOADS -> DownloadsFragment()
    }

    /** The list on screen. */
    val current: ListFragment? get() = if (isAdded) childFragmentManager.findFragmentByTag(tab.name) as? ListFragment else null

    fun refresh() {
        current?.refresh()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        // The downloads list stops its progress updates while another section is shown.
        current?.onHiddenChanged(hidden)
        if (!hidden) current?.refresh()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(ARG_TAB, tab.name)
    }

    companion object {
        private const val ARG_TAB = "tab"
        private const val PREF_TAB = "library_tab"

        fun of(tab: Tab?) = LibraryFragment().apply { arguments = Bundle().apply { tab?.let { putString(ARG_TAB, it.name) } } }
    }
}
