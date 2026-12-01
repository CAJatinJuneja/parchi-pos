package com.parchipos.app

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Add, edit, reorder and remove what the till sells. */
class MenuActivity : ParchiActivity() {

    private lateinit var itemList: LinearLayout
    private lateinit var noItems: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_menu)
        itemList = findViewById(R.id.itemList)
        noItems = findViewById(R.id.noItems)
        findViewById<Button>(R.id.btnAdd).setOnClickListener { asManager { edit(null) } }
        findViewById<Button>(R.id.btnPaste).setOnClickListener { asManager { paste() } }
        findViewById<Button>(R.id.btnPlatformPrices).setOnClickListener { asManager { pickPlatform() } }
        findViewById<Button>(R.id.btnReset).setOnClickListener { confirmReset() }
    }

    override fun onResume() {
        super.onResume()
        SyncEngine.listen(refresh)
        render()
    }

    override fun onPause() {
        super.onPause()
        SyncEngine.unlisten(refresh)
    }

    /** What [render] last showed; an edit from the portal or another device shows as it arrives. */
    private var shownVersion = ""
    private val refresh: () -> Unit = { if (!isFinishing && Store.version(this) != shownVersion) render() }

    private val connected: Boolean get() = Cloud.connected(this)

    /**
     * Connected, the menu is the account's: anyone sees it, owners and
     * managers edit it after unlocking, and each edit goes up signed with
     * their PIN. A device of its own edits freely, as before.
     */
    private val readOnly: Boolean get() = connected && Manager.current(this) == null

    /** Runs [action] as the unlocked owner or manager, asking for a PIN if the unlock has run out. */
    private fun asManager(action: () -> Unit) {
        if (connected) Manager.unlock(this) { action(); render() } else action()
    }

    private fun render() {
        shownVersion = Store.version(this)
        val readOnly = readOnly // once per render: it reads the staff list
        val items = Menu.all(this)
        noItems.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        itemList.removeAllViews()
        for (id in listOf(R.id.btnAdd, R.id.btnPaste)) findViewById<View>(id).visibility = if (readOnly) View.GONE else View.VISIBLE
        findViewById<View>(R.id.btnPlatformPrices).visibility =
            if (readOnly || items.isEmpty() || Channels.available(this).none { it != Channels.OTHER }) View.GONE else View.VISIBLE
        // The built-in board would replace the whole account's menu: only for a device of its own.
        findViewById<View>(R.id.btnReset).visibility = if (connected) View.GONE else View.VISIBLE
        findViewById<Button>(R.id.btnReset).setText(if (!connected && MenuBackups.list(this).isNotEmpty()) R.string.btn_restore_menu else R.string.btn_reset_menu)
        if (connected) itemList.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(12))
            addView(TextView(this@MenuActivity).apply {
                text = if (readOnly) getString(R.string.menu_from_cloud_locked) else getString(R.string.menu_unlocked, Manager.unlockedName())
                Type.size(this, Type.Role.META)
                setTextColor(getColor(R.color.accent))
            })
            if (readOnly && Manager.available(this@MenuActivity)) addView(Button(this@MenuActivity).apply {
                text = getString(R.string.btn_unlock_to_edit)
                isAllCaps = false
                setTextColor(getColor(R.color.ink))
                setBackgroundResource(R.drawable.btn_secondary)
                setOnClickListener { Manager.unlock(this@MenuActivity) { render() } }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(40)).apply { topMargin = dp(8) })
        })
        items.forEach { item ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(56)
                setBackgroundResource(R.drawable.row_bg)
                if (!readOnly) setOnClickListener { asManager { edit(item) } }
            }
            val label = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            label.addView(TextView(this).apply {
                text = item.name
                Type.size(this, Type.Role.AMOUNT)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(getColor(R.color.ink))
            })
            label.addView(TextView(this).apply {
                text = listOf(if (item.soldOut) getString(R.string.sold_out) else "", Menu.formatPrice(item), item.category).filter { it.isNotBlank() }.joinToString("  ·  ")
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                Type.size(this, Type.Role.META)
                setTextColor(getColor(R.color.ink_soft))
            })
            row.addView(label, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            // Sold out for this outlet: anyone, or a PIN, as the till rules say.
            if (connected) row.addView(TextView(this).apply {
                text = getString(R.string.btn_sold_out_toggle)
                Type.size(this, Type.Role.LABEL)
                gravity = Gravity.CENTER
                setPadding(dp(10), 0, dp(10), 0)
                setTextColor(getColor(if (item.soldOut) R.color.on_accent else R.color.ink_soft))
                setBackgroundResource(if (item.soldOut) R.drawable.chip_selected else R.drawable.chip)
                setOnClickListener {
                    Manager.approve(this@MenuActivity, Rules.SOLD_OUT) { approval ->
                        Menu.setSoldOut(this@MenuActivity, item.id, !item.soldOut, approval)
                        SyncEngine.kick(this@MenuActivity)
                        render()
                    }
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(32)).apply { marginEnd = dp(4) })
            // Items move within their category, which is how the till lists them.
            if (!readOnly) {
                row.addView(arrow("↑", enabled = Menu.canMove(items, item, -1)) { asManager { Menu.move(this, item.id, -1) }; render() })
                row.addView(arrow("↓", enabled = Menu.canMove(items, item, 1)) { asManager { Menu.move(this, item.id, 1) }; render() })
            }
            itemList.addView(row)
        }
    }

    private fun arrow(label: String, enabled: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 18f
        gravity = Gravity.CENTER
        setTextColor(getColor(R.color.ink_soft))
        alpha = if (enabled) 1f else 0.25f
        isEnabled = enabled
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
    }

    private fun edit(existing: MenuItem?) {
        val form = layoutInflater.inflate(R.layout.dialog_item, null)
        val name = form.findViewById<EditText>(R.id.itemName)
        val price = form.findViewById<EditText>(R.id.itemPrice)
        val category = form.findViewById<AutoCompleteTextView>(R.id.itemCategory)
        category.setAdapter(ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, Menu.categories(this)))
        if (existing != null) {
            name.setText(existing.name)
            price.setText(Menu.formatPrice(existing))
            category.setText(existing.category)
        }
        // Swiggy / Zomato prices, in the same format as the menu price: "290", or "Half 160 / Full 290".
        val platformBoxes = Channels.available(this).associateWith { ch ->
            val box = form.findViewById<LinearLayout>(R.id.itemPlatformPrices)
            box.addView(TextView(this, null, 0, R.style.FieldLabel).apply { text = getString(R.string.label_platform_price, Channels.label(this@MenuActivity, ch)) })
            EditText(this, null, 0, R.style.Field).apply {
                hint = getString(R.string.hint_platform_price)
                inputType = android.text.InputType.TYPE_CLASS_TEXT
                if (existing != null) setText(Menu.formatPlatformPrice(existing, ch))
                box.addView(this, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)))
            }
        }

        val builder = AlertDialog.Builder(this)
            .setTitle(if (existing == null) R.string.btn_add_item else R.string.edit_item)
            .setView(form)
            .setPositiveButton(R.string.btn_save, null)
            .setNegativeButton(android.R.string.cancel, null)
        if (existing != null) {
            builder.setNeutralButton(R.string.btn_delete) { _, _ -> confirmDelete(existing) }
        }
        val dialog = builder.create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()

        // Wired after show() so a bad price keeps the dialog open instead of
        // throwing away what was typed.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val n = name.text.toString().trim()
            val p = Menu.parsePrice(price.text.toString())
            // Blank is "same as the menu"; anything typed must read as a price or match the sizes.
            val platform = platformBoxes.mapValues { (_, box) -> box.text.toString().trim().let { t -> if (t.isEmpty()) Menu.PlatformPrice.NONE else Menu.parsePlatformPrice(t, p?.second.orEmpty()) } }
            val badPlatform = platform.entries.firstOrNull { it.value == null }
            when {
                n.isEmpty() -> name.error = getString(R.string.err_name)
                p == null -> price.error = getString(R.string.err_price_sizes)
                badPlatform != null -> platformBoxes.getValue(badPlatform.key).error = getString(R.string.err_platform_price)
                else -> {
                    dialog.dismiss()
                    asManager {
                        val id = existing?.id ?: Menu.newId()
                        Menu.upsert(this, MenuItem(id, n, p.first, category.text.toString().trim(), p.second))
                        if (platform.isNotEmpty()) Menu.setPlatformPrices(this, id, platform.mapValues { it.value!! })
                    }
                    render()
                }
            }
        }
        name.requestFocus()
    }

    /** "Swiggy · Chaska Club", or "Zomato". */
    private fun accountLabel(a: Payouts.Account) = Channels.label(this, a.channel) + (a.listing?.let { " · " + it.name } ?: "")

    /** A price list per platform, or per restaurant on it when the outlet is listed as several. */
    private fun pickPlatform() {
        val accounts = Payouts.accounts(this, Channels.available(this).filter { it != Channels.OTHER })
        if (accounts.size == 1) { platformPrices(accounts.single(), accounts); return }
        AlertDialog.Builder(this)
            .setTitle(R.string.btn_platform_prices)
            .setItems(accounts.map(::accountLabel).toTypedArray()) { _, i -> platformPrices(accounts[i], accounts) }
            .show()
    }

    /** Lower-case letters and digits only: "Cheese & Corn Balls" matches "cheese and corn balls" closely enough. */
    private fun nameKey(s: String) = s.lowercase(Locale.ROOT).replace("&", "and").filter { it.isLetterOrDigit() }

    /**
     * Every menu item with its price on [account] (a platform, or one of its
     * restaurants), to fill in from the platform's menu in one sitting. Blank
     * keeps the menu price (or, for a restaurant, its platform's); sizes as
     * "Half 160 / Full 290", or the platform's own ("4 pcs 99 / 8 pcs 179").
     * **Paste list** fills the boxes from lines of "Item name = price".
     */
    private fun platformPrices(account: Payouts.Account, accounts: List<Payouts.Account>) {
        val key = account.key
        val items = Menu.all(this)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8)) }
        box.addView(TextView(this).apply {
            text = getString(R.string.platform_prices_help)
            Type.size(this, Type.Role.META)
            setTextColor(getColor(R.color.ink_faint))
        })
        // Copy each to another price list, when the shop charges the same there.
        val other = accounts.firstOrNull { it.key != key }
        val copy = other?.let { o ->
            android.widget.CheckBox(this).apply {
                text = getString(R.string.platform_prices_copy, accountLabel(o))
                setTextColor(getColor(R.color.ink))
                box.addView(this)
            }
        }
        var lastCat: String? = null
        val fields = items.associate { item ->
            if (item.category != lastCat) {
                lastCat = item.category
                box.addView(TextView(this, null, 0, R.style.SectionLabel).apply { text = item.category.ifBlank { "—" }.uppercase(Locale.getDefault()); setPadding(0, dp(14), 0, 0) })
            }
            box.addView(TextView(this).apply {
                text = item.name + "  ·  " + Menu.formatPrice(item)
                Type.size(this, Type.Role.BODY)
                setTextColor(getColor(R.color.ink))
                setPadding(0, dp(8), 0, dp(2))
            })
            val f = EditText(this, null, 0, R.style.Field).apply {
                hint = getString(R.string.platform_price_blank)
                inputType = android.text.InputType.TYPE_CLASS_TEXT
                setText(Menu.formatPlatformPrice(item, key))
            }
            box.addView(f, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44)))
            item.id to f
        }
        val scroll = android.widget.ScrollView(this).apply { addView(box) }
        val d = AlertDialog.Builder(this)
            .setTitle(getString(R.string.title_platform_prices, accountLabel(account)))
            .setView(scroll)
            .setPositiveButton(R.string.btn_save, null)
            .setNeutralButton(R.string.btn_paste_prices, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        d.show()
        // Kept open: the pasted prices land in the boxes, to check before saving.
        d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val input = EditText(this).apply {
                hint = getString(R.string.paste_prices_hint)
                minLines = 6
                gravity = Gravity.TOP
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            }
            AlertDialog.Builder(this)
                .setTitle(R.string.btn_paste_prices)
                .setView(LinearLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(input, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)) })
                .setPositiveButton(R.string.btn_fill) { _, _ ->
                    val byName = items.associateBy { nameKey(it.name) }
                    var filled = 0
                    val unknown = ArrayList<String>()
                    for (raw in input.text.lines()) {
                        val line = raw.trim()
                        if (line.isEmpty() || line.startsWith("#")) continue
                        val cut = line.indexOf('=').takeIf { it > 0 } ?: line.indexOf('\t').takeIf { it > 0 }
                        if (cut == null) { unknown += line; continue }
                        val item = byName[nameKey(line.substring(0, cut))]
                        if (item == null) { unknown += line.substring(0, cut).trim(); continue }
                        fields.getValue(item.id).setText(line.substring(cut + 1).trim())
                        filled++
                    }
                    val msg = resources.getQuantityString(R.plurals.prices_filled, filled, filled) +
                        if (unknown.isEmpty()) "" else "\n\n" + getString(R.string.prices_not_matched) + "\n" + unknown.joinToString("\n")
                    AlertDialog.Builder(this).setMessage(msg).setPositiveButton(android.R.string.ok, null).show()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val parsed = HashMap<String, Menu.PlatformPrice>()
            for (item in items) {
                val f = fields.getValue(item.id)
                val p = Menu.parsePlatformPrice(f.text.toString(), item.variants)
                if (p == null) {
                    f.error = getString(R.string.err_platform_price)
                    f.requestFocus()
                    scroll.post { scroll.smoothScrollTo(0, f.top - dp(60)) }
                    return@setOnClickListener
                }
                // Only what changed is written, so untouched items stay as they were.
                if (f.text.toString().trim() != Menu.formatPlatformPrice(item, key) || copy?.isChecked == true) parsed[item.id] = p
            }
            asManager {
                for ((id, p) in parsed) Menu.setPlatformPrices(this, id, if (copy?.isChecked == true && other != null) mapOf(key to p, other.key to p) else mapOf(key to p))
            }
            d.dismiss()
            Toast.makeText(this, resources.getQuantityString(R.plurals.platform_prices_saved, parsed.size, parsed.size, accountLabel(account)), Toast.LENGTH_LONG).show()
            render()
        }
    }

    private fun confirmDelete(item: MenuItem) {
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.delete_confirm, item.name))
            .setPositiveButton(R.string.btn_delete) { _, _ -> asManager { Menu.delete(this, item.id) }; render() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * Bulk add from text, one item per line — see Menu's text format. Typing
     * forty items one dialog at a time on a phone is what makes people give up
     * on setting a till up.
     */
    private fun paste() {
        val form = layoutInflater.inflate(R.layout.dialog_paste, null)
        val input = form.findViewById<EditText>(R.id.pasteText)
        AlertDialog.Builder(this)
            .setTitle(R.string.btn_paste_list)
            .setView(form)
            .setPositiveButton(R.string.btn_add) { _, _ ->
                val parsed = Menu.parseLines(input.text.toString())
                asManager { Menu.addAll(this, parsed.items) }
                render()
                val added = parsed.items.size
                val msg = if (parsed.skipped == 0) resources.getQuantityString(R.plurals.paste_added, added, added)
                    else resources.getQuantityString(R.plurals.paste_added_skipped, added, added, parsed.skipped)
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * A device of its own can go back to a menu it saved (before the SQLite
     * store, or when it joined an account) or to the board menu.
     */
    private fun confirmReset() {
        val saved = MenuBackups.list(this)
        if (saved.isEmpty()) {
            AlertDialog.Builder(this)
                .setMessage(R.string.reset_confirm)
                .setPositiveButton(R.string.btn_reset_menu) { _, _ -> Menu.resetToDefault(this); render() }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            return
        }
        val when_ = SimpleDateFormat("d MMM, HH:mm", Locale.getDefault())
        val rows = saved.map { b ->
            resources.getQuantityString(R.plurals.backup_row, b.items.size, b.title, b.items.size, when_.format(Date(b.savedAt)),
                b.items.take(4).joinToString(", ") { it.name } + if (b.items.size > 4) "…" else "")
        } + getString(R.string.backup_board)
        AlertDialog.Builder(this)
            .setTitle(R.string.title_restore_menu)
            .setItems(rows.toTypedArray()) { _, i ->
                val b = saved.getOrNull(i)
                AlertDialog.Builder(this)
                    .setMessage(if (b == null) getString(R.string.reset_confirm) else getString(R.string.restore_confirm, Menu.all(this).size, b.title, b.items.size))
                    .setPositiveButton(R.string.btn_replace_menu) { _, _ ->
                        if (b == null) Menu.resetToDefault(this) else Menu.replaceAll(this, b.items)
                        render()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
