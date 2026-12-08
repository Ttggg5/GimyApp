package app.gimy.tv.ui

import android.app.Dialog
import android.content.Context
import android.content.res.Configuration
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import app.gimy.tv.GimyApplication
import app.gimy.tv.R

/**
 * The app's menus and choices: a bottom sheet on phones, a side panel on TV,
 * rows with an icon, a label, an optional value on the right and a check
 * mark for the current choice. Replaces the stock AlertDialogs.
 */
object OptionSheet {

    data class Option(
        val label: String,
        val icon: Int? = null,
        val detail: String? = null,
        val selected: Boolean = false,
        val enabled: Boolean = true,
        val action: () -> Unit = {},
    )

    /** [forceDark]: the web view's screens are always dark. */
    fun show(
        context: Context,
        title: String? = null,
        message: String? = null,
        options: List<Option>,
        forceDark: Boolean = false,
    ): Dialog {
        val tv = GimyApplication.isTv(context)
        val ctx = ContextThemeWrapper(context, R.style.SheetDialog)
        if (forceDark) {
            ctx.applyOverrideConfiguration(Configuration().apply {
                uiMode = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    Configuration.UI_MODE_NIGHT_YES
            })
        }
        val dialog = Dialog(ctx, R.style.SheetDialog)
        var focusTarget: View? = null
        val root = buildView(ctx, tv, title, message, options, onPick = { dialog.dismiss() }) { focusTarget = it }
        dialog.setContentView(root)
        dialog.setCanceledOnTouchOutside(true)
        dialog.window?.apply {
            if (tv) {
                val w = (380 * context.resources.displayMetrics.density).toInt()
                setLayout(w, ViewGroup.LayoutParams.MATCH_PARENT)
                setGravity(Gravity.END)
                setWindowAnimations(R.style.SheetAnimSide)
                root.gravity = Gravity.CENTER_VERTICAL
                root.layoutParams = root.layoutParams?.apply { height = ViewGroup.LayoutParams.MATCH_PARENT }
                val pad = (24 * context.resources.displayMetrics.density).toInt()
                root.setPadding(pad / 2, pad, pad / 2, pad)
            } else {
                setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                setGravity(Gravity.BOTTOM)
                setWindowAnimations(R.style.SheetAnimBottom)
            }
        }
        dialog.show()
        if (tv) focusTarget?.post { focusTarget?.requestFocus() }
        return dialog
    }

    /**
     * The sheet's content. [onPick] runs before the option's action;
     * [onFocusTarget] gets the row to focus first (selected or first row).
     */
    fun buildView(
        ctx: Context,
        tv: Boolean,
        title: String?,
        message: String?,
        options: List<Option>,
        onPick: () -> Unit = {},
        onFocusTarget: (View) -> Unit = {},
    ): LinearLayout {
        val inflater = LayoutInflater.from(ctx)
        val root = inflater.inflate(R.layout.sheet_options, null) as LinearLayout
        root.background = ctx.getDrawable(if (tv) R.drawable.sheet_bg_side else R.drawable.sheet_bg_bottom)
        root.findViewById<View>(R.id.sheetHandle).visibility = if (tv) View.GONE else View.VISIBLE
        root.findViewById<TextView>(R.id.sheetTitle).apply {
            text = title
            visibility = if (title.isNullOrBlank()) View.GONE else View.VISIBLE
        }
        root.findViewById<TextView>(R.id.sheetMessage).apply {
            text = message
            visibility = if (message.isNullOrBlank()) View.GONE else View.VISIBLE
        }
        val items = root.findViewById<LinearLayout>(R.id.sheetItems)
        var first: View? = null
        var selected: View? = null
        for (o in options) {
            val row = inflater.inflate(R.layout.item_sheet_option, items, false)
            row.findViewById<ImageView>(R.id.optionIcon).apply {
                if (o.icon != null) setImageResource(o.icon) else visibility = View.GONE
            }
            row.findViewById<TextView>(R.id.optionLabel).text = o.label
            row.findViewById<TextView>(R.id.optionDetail).apply {
                text = o.detail
                visibility = if (o.detail.isNullOrBlank()) View.GONE else View.VISIBLE
            }
            row.findViewById<View>(R.id.optionCheck).visibility = if (o.selected) View.VISIBLE else View.GONE
            row.isEnabled = o.enabled
            row.alpha = if (o.enabled) 1f else 0.45f
            row.contentDescription = listOfNotNull(o.label, o.detail).joinToString("，")
            row.setOnClickListener {
                if (!o.enabled) return@setOnClickListener
                onPick()
                o.action()
            }
            items.addView(row)
            if (first == null) first = row
            if (o.selected && selected == null) selected = row
        }
        (selected ?: first)?.let(onFocusTarget)
        return root
    }

    /** A message with an "OK" button (help texts, notices). */
    fun message(context: Context, title: String, text: String, forceDark: Boolean = false) =
        show(context, title, text, listOf(Option("知道了", R.drawable.ic_check)), forceDark)
}
