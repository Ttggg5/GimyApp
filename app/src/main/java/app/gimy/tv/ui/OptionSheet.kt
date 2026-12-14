package app.gimy.tv.ui

import android.app.Dialog
import android.content.Context
import android.content.res.Configuration
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.text.InputType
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
        val ctx = themed(context, forceDark)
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
                // Unfolded / tablets: a sheet of readable width at the bottom centre.
                setLayout(Adaptive.sheetWidth(root), ViewGroup.LayoutParams.WRAP_CONTENT)
                setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
                setWindowAnimations(R.style.SheetAnimBottom)
            }
        }
        dialog.show()
        if (tv) focusTarget?.post { focusTarget?.requestFocus() }
        return dialog
    }

    /** A sheet with [content] (e.g. a slider) under the title and message. */
    fun showContent(
        context: Context,
        title: String?,
        message: String?,
        content: (Context) -> View,
        focus: (View) -> View? = { null },
        forceDark: Boolean = false,
    ): Dialog {
        val tv = GimyApplication.isTv(context)
        val ctx = themed(context, forceDark)
        val dialog = Dialog(ctx, R.style.SheetDialog)
        val root = buildView(ctx, tv, title, message, emptyList())
        val view = content(ctx)
        root.findViewById<LinearLayout>(R.id.sheetItems).addView(view)
        dialog.setContentView(root)
        dialog.setCanceledOnTouchOutside(true)
        dialog.window?.apply {
            if (tv) {
                setLayout((380 * context.resources.displayMetrics.density).toInt(), ViewGroup.LayoutParams.MATCH_PARENT)
                setGravity(Gravity.END)
                setWindowAnimations(R.style.SheetAnimSide)
                root.gravity = Gravity.CENTER_VERTICAL
            } else {
                setLayout(Adaptive.sheetWidth(root), ViewGroup.LayoutParams.WRAP_CONTENT)
                setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
                setWindowAnimations(R.style.SheetAnimBottom)
            }
        }
        dialog.show()
        focus(view)?.let { f -> f.post { f.requestFocus() } }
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

    /** A button of an input sheet; it gets the text typed so far. */
    data class InputAction(
        val label: String,
        val icon: Int? = null,
        val primary: Boolean = false,
        val action: (String) -> Unit,
    )

    /**
     * A text field with action buttons (search, filling in a form field).
     * The keyboard's action key runs the primary action.
     */
    fun input(
        context: Context,
        title: String,
        hint: String,
        initial: String = "",
        password: Boolean = false,
        imeAction: Int = EditorInfo.IME_ACTION_DONE,
        actions: List<InputAction>,
        forceDark: Boolean = false,
    ): Dialog {
        val tv = GimyApplication.isTv(context)
        val ctx = themed(context, forceDark)
        val dialog = Dialog(ctx, R.style.SheetDialog)
        val root = LayoutInflater.from(ctx).inflate(R.layout.sheet_input, null) as LinearLayout
        root.background = ctx.getDrawable(if (tv) R.drawable.sheet_bg_side else R.drawable.sheet_bg_bottom)
        root.findViewById<View>(R.id.sheetHandle).visibility = if (tv) View.GONE else View.VISIBLE
        root.findViewById<TextView>(R.id.sheetTitle).text = title
        val field = root.findViewById<EditText>(R.id.sheetInput)
        field.hint = hint
        field.setText(initial)
        field.setSelection(field.text.length)
        field.inputType = if (password) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        else InputType.TYPE_CLASS_TEXT
        field.imeOptions = imeAction
        val row = root.findViewById<LinearLayout>(R.id.sheetActions)
        for (a in actions) {
            val b = LayoutInflater.from(ctx).inflate(
                if (a.primary) R.layout.item_sheet_button_primary else R.layout.item_sheet_button, row, false
            ) as TextView
            b.text = a.label
            a.icon?.let { b.setCompoundDrawablesRelativeWithIntrinsicBounds(it, 0, 0, 0) }
            b.setOnClickListener {
                dialog.dismiss()
                a.action(field.text.toString())
            }
            row.addView(b)
        }
        val primary = actions.firstOrNull { it.primary } ?: actions.firstOrNull()
        field.setOnEditorActionListener { _, _, _ ->
            dialog.dismiss()
            primary?.action?.invoke(field.text.toString())
            true
        }
        dialog.setContentView(root)
        dialog.setCanceledOnTouchOutside(true)
        dialog.window?.apply {
            if (tv) {
                setLayout((420 * context.resources.displayMetrics.density).toInt(), ViewGroup.LayoutParams.MATCH_PARENT)
                setGravity(Gravity.END)
                setWindowAnimations(R.style.SheetAnimSide)
                root.gravity = Gravity.CENTER_VERTICAL
            } else {
                setLayout(Adaptive.sheetWidth(root), ViewGroup.LayoutParams.WRAP_CONTENT)
                setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
                setWindowAnimations(R.style.SheetAnimBottom)
            }
            setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
            )
        }
        dialog.show()
        field.requestFocus()
        return dialog
    }

    /**
     * The sheet theme, optionally forced dark. The override must be applied
     * before anything reads the wrapper's resources, so the current night
     * mode is read from [context], not from the wrapper.
     */
    fun themed(context: Context, forceDark: Boolean): Context {
        val ctx = ContextThemeWrapper(context, R.style.SheetDialog)
        if (forceDark) {
            ctx.applyOverrideConfiguration(Configuration().apply {
                uiMode = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    Configuration.UI_MODE_NIGHT_YES
            })
        }
        return ctx
    }

    /** A message with an "OK" button (help texts, notices). */
    fun message(context: Context, title: String, text: String, forceDark: Boolean = false) =
        show(context, title, text, listOf(Option("知道了", R.drawable.ic_check)), forceDark)
}
