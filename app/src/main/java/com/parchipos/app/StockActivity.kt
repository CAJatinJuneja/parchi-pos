package com.parchipos.app

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * The stock book for one day: what was bought, what was thrown away, and the
 * closing count. From those it works out what each item used up, which the
 * dashboard sets against the day's sales to show losses nobody wrote down.
 *
 * Purchases off the regular supplier list, or over the shop's limit, are
 * flagged as ad hoc and wait for the owner's approval in IceCreamOS.
 */
class StockActivity : ParchiActivity() {

    private val day: Calendar = Calendar.getInstance()
    private lateinit var page: LinearLayout
    private lateinit var dayLabel: TextView
    private lateinit var summary: TextView
    private lateinit var syncLine: TextView
    private lateinit var bookText: TextView
    private lateinit var entryList: LinearLayout
    private lateinit var noEntries: TextView

    private var entries: List<StockEntry> = emptyList()
    private var book: List<ItemDay> = emptyList()
    private var unsynced: Set<String> = emptySet()
    private var pendingCsv: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val side = resources.getDimensionPixelSize(R.dimen.side_padding)
            setPadding(side, dp(16), side, dp(16))
        }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(getColor(R.color.bg))
            isFillViewport = true
            addView(page)
        })

        page.addView(text(getString(R.string.title_stock), 22f, bold = true).apply { setPadding(0, 0, 0, dp(14)) })

        // ── Day ──
        val dayRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        dayRow.addView(topButton(getString(R.string.prev)) { day.add(Calendar.DAY_OF_MONTH, -1); load() })
        dayLabel = text("", 16f, bold = true).apply { gravity = Gravity.CENTER }
        dayRow.addView(dayLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        dayRow.addView(topButton(getString(R.string.next)) { if (!isToday()) { day.add(Calendar.DAY_OF_MONTH, 1); load() } })
        page.addView(dayRow)

        // ── Entry buttons and the day's money ──
        val top = card()
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(payButton(getString(R.string.stock_add_purchase)) { purchaseDialog() }, weight())
        row.addView(payButton(getString(R.string.stock_add_waste)) { wasteDialog() }, weight(start = 8))
        top.addView(row)
        top.addView(primaryButton(getString(R.string.stock_closing_count)) { closingDialog() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(8) })
        summary = text("", 14f, colour = R.color.ink_soft).apply { maxLines = Int.MAX_VALUE; setPadding(0, dp(14), 0, 0) }
        top.addView(summary)
        syncLine = text("", 13f, colour = R.color.ink_faint).apply { maxLines = Int.MAX_VALUE; setPadding(0, dp(6), 0, 0) }
        top.addView(syncLine)

        // ── Day book ──
        val bookCard = card()
        bookCard.addView(section(getString(R.string.stock_day_book)))
        bookText = text("", 13f, colour = R.color.ink_soft).apply {
            maxLines = Int.MAX_VALUE
            typeface = Typeface.MONOSPACE
            setLineSpacing(dp(2).toFloat(), 1f)
        }
        bookCard.addView(bookText)

        // ── Entries ──
        val listCard = card()
        listCard.addView(section(getString(R.string.stock_entries)))
        noEntries = text(getString(R.string.stock_no_entries), 14f, colour = R.color.ink_faint).apply { maxLines = Int.MAX_VALUE }
        listCard.addView(noEntries)
        entryList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        listCard.addView(entryList)

        // ── Out ──
        val out = card()
        val r1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        r1.addView(payButton(getString(R.string.btn_share_summary)) { shareSummary() }, weight())
        r1.addView(payButton(getString(R.string.stock_export_day)) {
            export(StockBook.dayBookCsv(book, dayKey()), "stock-day-${fileDay()}.csv")
        }, weight(start = 8))
        out.addView(r1)
        val r2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0) }
        r2.addView(payButton(getString(R.string.stock_export_all)) {
            export(StockBook.toCsv(Stock.all(this)), "stock-all-${SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())}.csv")
        }, weight())
        r2.addView(payButton(getString(R.string.stock_rules)) { rulesDialog() }, weight(start = 8))
        out.addView(r2)
        val r3 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0) }
        r3.addView(payButton(getString(R.string.stock_links)) { linksDialog() }, weight())
        out.addView(r3)

        load()
    }

    override fun onResume() {
        super.onResume()
        if (::page.isInitialized) load()
    }

    private fun load(kick: Boolean = true) {
        val all = Stock.all(this)
        entries = all.filter { it.day == dayKey() }.sortedByDescending { it.time }
        val (sold, linked) = Stock.salesFor(this, dayKey())
        book = StockBook.dayBook(Stock.withRegister(this, listOf(dayKey())), dayKey(), sold, linked)
        if (StockSync.configured(this)) {
            unsynced = StockSync.pending(this)
            if (kick) StockSync.kick(this) { runOnUiThread { if (!isFinishing) load(kick = false) } }
        }
        dayLabel.text = if (isToday()) getString(R.string.today) else SimpleDateFormat("EEE, d MMM yyyy", Locale.getDefault()).format(day.time)

        val live = StockBook.live(entries)
        val bought = live.filter { it.kind == StockBook.PURCHASE }
        val waiting = entries.filter { !it.voided && it.approval == StockBook.PENDING }
        summary.text = buildString {
            append(getString(R.string.stock_summary_bought, StockBook.rupees(bought.sumOf { it.amount }), bought.size))
            append("\n")
            append(getString(R.string.stock_summary_wasted, StockBook.rupees(book.sumOf { it.wasteValue })))
            val gaps = book.filter { (it.difference ?: 0.0) != 0.0 }
            if (gaps.isNotEmpty()) {
                append("\n")
                append(getString(R.string.stock_summary_difference, gaps.size, StockBook.rupees(gaps.sumOf { -(it.differenceValue ?: 0.0) })))
            }
            if (waiting.isNotEmpty()) {
                append("\n")
                append(getString(R.string.stock_summary_waiting, waiting.size, StockBook.rupees(waiting.sumOf { it.amount })))
            }
        }
        syncLine.text = syncText()
        syncLine.visibility = if (syncLine.text.isEmpty()) View.GONE else View.VISIBLE

        bookText.text = if (book.isEmpty()) getString(R.string.stock_book_empty) else book.joinToString("\n\n") { bookLine(it) }

        noEntries.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        entryList.removeAllViews()
        entries.forEach { entryList.addView(entryRow(it)) }
    }

    private fun syncText(): String {
        if (!StockSync.configured(this)) return getString(R.string.stock_sync_off)
        val parts = ArrayList<String>()
        if (unsynced.isNotEmpty()) parts.add(getString(R.string.stock_not_synced_n, unsynced.size))
        StockSync.targets.filter { it.configured(this) }.forEach { t ->
            val (_, err) = Prefs.stockSyncStatus(this, t.id)
            if (err.isNotEmpty()) parts.add("${t.label}: $err")
        }
        return parts.joinToString("\n")
    }

    /**
     * The item's stock statement: opening, purchases, sales and wastage, then
     * the calculated closing against the count, and the difference on its own,
     * never folded into wastage.
     */
    private fun bookLine(d: ItemDay): String {
        val unit = if (d.unit.isBlank()) "" else " (${d.unit})"
        val q = { n: Double? -> n?.let { StockBook.qty(it) } ?: "?" }
        val sales = if (d.linked) "−${StockBook.qty(d.sold)}" else getString(R.string.stock_sales_unlinked)
        val first = "  " + getString(R.string.stock_line_movement, q(d.opening), StockBook.qty(d.bought), sales, StockBook.qty(d.wasted))
        val diff = d.difference
        val second = when {
            d.opening == null && d.closing == null -> getString(R.string.stock_book_count_it)
            d.opening == null -> getString(R.string.stock_book_first_count)
            d.closing == null -> getString(R.string.stock_line_calc_only, q(d.calculated))
            else -> getString(R.string.stock_line_close, q(d.calculated), q(d.closing))
        }
        val third = when {
            diff == null -> null
            diff == 0.0 -> getString(R.string.stock_line_diff_none)
            else -> getString(R.string.stock_line_diff, (if (diff > 0) "+" else "−") + StockBook.qty(kotlin.math.abs(diff)),
                StockBook.rupees(kotlin.math.abs(d.differenceValue ?: 0.0)),
                getString(if (diff < 0) R.string.stock_diff_short else R.string.stock_diff_over))
        }
        return listOfNotNull("${d.item}$unit", first, "  $second", third?.let { "  $it" }).joinToString("\n")
    }

    private fun entryRow(e: StockEntry): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            setBackgroundResource(R.drawable.row_bg)
            setOnClickListener { entryActions(e) }
        }
        val time = SimpleDateFormat("HH:mm", Locale.US).format(Date(e.time))
        val what = when (e.kind) {
            StockBook.PURCHASE -> getString(R.string.stock_row_bought, StockBook.qty(e.qty), e.unit, e.item.trim())
            StockBook.WASTE -> getString(R.string.stock_row_wasted, StockBook.qty(e.qty), e.unit, e.item.trim())
            else -> getString(R.string.stock_row_counted, StockBook.qty(e.qty), e.unit, e.item.trim())
        }
        val desc = listOf(time, what, e.supplier, e.reason, approvalLabel(e),
            if (e.uid in unsynced) getString(R.string.not_synced) else "")
            .filter { it.isNotBlank() }.joinToString("  ·  ")
        val left = text(desc, 14f, colour = R.color.ink_soft).apply { maxLines = 3 }
        row.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (e.kind == StockBook.PURCHASE) {
            row.addView(text(StockBook.rupees(e.amount), 15f, bold = true).apply { gravity = Gravity.END; setPadding(dp(8), 0, 0, 0) })
        }
        if (e.approval == StockBook.PENDING && !e.voided) left.setTextColor(getColor(R.color.warn))
        if (e.voided || e.approval == StockBook.REJECTED) {
            for (i in 0 until row.childCount) {
                (row.getChildAt(i) as TextView).apply {
                    paintFlags = paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
                    setTextColor(getColor(R.color.ink_faint))
                }
            }
        }
        return row
    }

    private fun approvalLabel(e: StockEntry): String = when (e.approval) {
        StockBook.PENDING -> getString(R.string.stock_flag_waiting)
        StockBook.APPROVED -> getString(R.string.stock_flag_approved)
        StockBook.REJECTED -> getString(R.string.stock_flag_rejected)
        else -> ""
    }

    private fun entryActions(e: StockEntry) {
        val detail = buildString {
            append(SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault()).format(Date(e.time)))
            append("\n${e.item.trim()}: ${StockBook.qty(e.qty)} ${e.unit}")
            if (e.rate > 0) append(" @ ${StockBook.rupees(e.rate)} = ${StockBook.rupees(e.amount)}")
            if (e.supplier.isNotBlank()) append("\n${getString(R.string.stock_supplier)}: ${e.supplier}")
            if (e.payment.isNotBlank()) append("\n${getString(R.string.stock_paid_by)}: ${e.payment}")
            if (e.reason.isNotBlank()) append("\n${getString(R.string.stock_reason)}: ${e.reason}")
            if (e.note.isNotBlank()) append("\n${e.note}")
            if (e.approval.isNotEmpty()) append("\n\n${approvalLabel(e)}")
            if (e.flagReason.isNotBlank()) append("\n${e.flagReason}")
        }
        AlertDialog.Builder(this)
            .setMessage(detail)
            .setPositiveButton(if (e.voided) R.string.stock_restore else R.string.stock_void) { _, _ ->
                Stock.setVoided(this, e.uid, !e.voided)
                load()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ── Entry dialogs ───────────────────────────────────────────────────

    private fun purchaseDialog() {
        val form = form()
        val item = itemField(form)
        val qty = numberField(form, getString(R.string.label_qty))
        val unit = unitField(form)
        val rate = numberField(form, getString(R.string.stock_rate_per_unit))
        val supplier = autoField(form, getString(R.string.stock_supplier),
            (Prefs.regularSuppliers(this) + Stock.all(this).map { it.supplier.trim() }).filter { it.isNotEmpty() }.distinct())
        form.addView(label(getString(R.string.stock_paid_by)))
        val pay = choice(form, listOf(getString(R.string.pay_cash), getString(R.string.pay_upi), getString(R.string.stock_pay_credit)))
        val note = textField(form, getString(R.string.stock_note))
        fillFromItem(item, unit, rate)

        dialog(getString(R.string.stock_add_purchase), form) {
            val name = item.text.toString().trim()
            val q = qty.text.toString().toDoubleOrNull()
            val r = rate.text.toString().toDoubleOrNull()
            when {
                name.isEmpty() -> { toast(getString(R.string.stock_need_item)); false }
                q == null || q <= 0 -> { toast(getString(R.string.stock_need_qty)); false }
                r == null || r < 0 -> { toast(getString(R.string.stock_need_rate)); false }
                else -> {
                    val payment = listOf("CASH", "UPI", "CREDIT")[pay()]
                    val reasons = StockBook.adhocReasons(q * r, supplier.text.toString(), Prefs.regularSuppliers(this), Prefs.adhocLimit(this))
                    val entry = StockEntry(
                        kind = StockBook.PURCHASE, time = entryTime(), item = name, unit = unit.text.toString().trim(),
                        qty = q, rate = r, supplier = supplier.text.toString().trim(), payment = payment,
                        note = note.text.toString().trim(),
                        approval = if (reasons.isEmpty()) "" else StockBook.PENDING,
                        flagReason = reasons.joinToString("; "),
                    )
                    if (reasons.isEmpty()) {
                        save(entry, getString(R.string.stock_saved_purchase, name, StockBook.rupees(entry.amount)))
                    } else {
                        // Saved either way: the money is already spent. The flag is for the owner.
                        AlertDialog.Builder(this)
                            .setTitle(R.string.stock_adhoc_title)
                            .setMessage(getString(R.string.stock_adhoc_body, StockBook.rupees(entry.amount), reasons.joinToString("\n")))
                            .setPositiveButton(R.string.stock_adhoc_save) { _, _ ->
                                save(entry, getString(R.string.stock_saved_adhoc, name))
                            }
                            .show()
                    }
                    true
                }
            }
        }
    }

    /**
     * Wastage has one register, on the Sales screen, which Parchi Cloud and
     * IceCreamOS already read. This opens it on the day shown here; what is
     * written off there comes into the statement.
     */
    private fun wasteDialog() {
        startActivity(Intent(this, SalesActivity::class.java).putExtra(SalesActivity.EXTRA_WASTAGE_DAY, day.timeInMillis))
    }

    /**
     * Every known item with a box for what is left. Boxes left empty are not
     * counted; a box already counted today shows that count and can be changed.
     */
    private fun closingDialog() {
        val form = form()
        val all = Stock.all(this)
        val known = LinkedHashMap<String, StockItem>()
        Stock.items(this).forEach { known[StockBook.normal(it.name)] = it }
        book.forEach { d -> known.getOrPut(StockBook.normal(d.item)) { StockItem(d.item, d.unit) } }

        val boxes = ArrayList<Pair<StockItem, EditText>>()
        if (known.isEmpty()) form.addView(text(getString(R.string.stock_count_no_items), 14f, colour = R.color.ink_soft).apply { maxLines = Int.MAX_VALUE })
        for (si in known.values) {
            val d = book.find { b -> StockBook.normal(b.item) == StockBook.normal(si.name) }
            val exp = d?.let { x -> StockBook.expected(x) }
            val unit = if (si.unit.isBlank()) "" else " (${si.unit})"
            form.addView(label(si.name + unit + (exp?.let { e -> "  ·  " + getString(R.string.stock_expect, StockBook.qty(e)) } ?: "")))
            val box = edit(getString(R.string.stock_count_left), decimal = true)
            d?.closing?.let { c -> box.setText(StockBook.qty(c)) }
            form.addView(box, fieldParams())
            boxes.add(si to box)
        }
        form.addView(section(getString(R.string.stock_count_new_item)).apply { setPadding(0, dp(18), 0, 0) })
        val newName = textField(form, getString(R.string.stock_item))
        val newUnit = unitField(form)
        val newQty = numberField(form, getString(R.string.stock_count_left))

        dialog(getString(R.string.stock_closing_count), form) {
            val counted = ArrayList<StockEntry>()
            for ((si, box) in boxes) {
                val v = box.text.toString().toDoubleOrNull() ?: continue
                val before = book.find { b -> StockBook.normal(b.item) == StockBook.normal(si.name) }?.closing
                if (before != null && before == v) continue
                counted.add(StockEntry(kind = StockBook.CLOSING, time = entryTime(), item = si.name, unit = si.unit, qty = v,
                    rate = StockBook.rateOn(all.filter { e -> e.key == StockBook.normal(si.name) }, dayKey())))
            }
            val nn = newName.text.toString().trim()
            val nq = newQty.text.toString().toDoubleOrNull()
            if (nn.isNotEmpty() && nq != null) {
                counted.add(StockEntry(kind = StockBook.CLOSING, time = entryTime(), item = nn, unit = newUnit.text.toString().trim(), qty = nq))
            } else if (nn.isNotEmpty()) {
                toast(getString(R.string.stock_need_qty)); return@dialog false
            }
            if (counted.isEmpty()) { toast(getString(R.string.stock_count_nothing)); return@dialog true }
            counted.forEach { Stock.record(this, it) }
            load()
            toast(getString(R.string.stock_saved_count, counted.size))
            true
        }
    }

    private fun rulesDialog() {
        val form = form()
        form.addView(text(getString(R.string.stock_rules_help), 14f, colour = R.color.ink_soft).apply { maxLines = Int.MAX_VALUE })
        val limit = numberField(form, getString(R.string.stock_rules_limit))
        limit.setText(StockBook.qty(Prefs.adhocLimit(this)))
        form.addView(label(getString(R.string.stock_rules_suppliers)))
        val suppliers = edit(getString(R.string.stock_rules_suppliers_hint)).apply {
            isSingleLine = false
            minLines = 3
            gravity = Gravity.TOP
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            setText(Prefs.regularSuppliers(this@StockActivity).joinToString("\n"))
        }
        form.addView(suppliers, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        dialog(getString(R.string.stock_rules), form) {
            val l = limit.text.toString().toDoubleOrNull() ?: 0.0
            Prefs.saveStockRules(this, l, suppliers.text.toString().split('\n', ','))
            load()
            true
        }
    }

    /**
     * Which menu items use which stock, so the statement can take sales off.
     * Tap a link to remove it; the boxes below add one.
     */
    private fun linksDialog() {
        val form = form()
        form.addView(text(getString(R.string.stock_links_help), 14f, colour = R.color.ink_soft).apply { maxLines = Int.MAX_VALUE })
        val links = Stock.links(this)
        if (links.isEmpty()) form.addView(text(getString(R.string.stock_links_none), 14f, colour = R.color.ink_faint).apply { setPadding(0, dp(8), 0, 0) })
        var shown: AlertDialog? = null
        for (l in links.sortedBy { StockBook.normal(it.menu) }) {
            val unit = Stock.item(this, l.item)?.unit?.let { u -> if (u.isBlank()) "" else " $u" } ?: ""
            form.addView(text(getString(R.string.stock_link_row, l.menu, StockBook.qty(l.per) + unit, l.item), 15f).apply {
                maxLines = Int.MAX_VALUE
                setPadding(0, dp(10), 0, dp(10))
                setOnClickListener {
                    AlertDialog.Builder(this@StockActivity)
                        .setMessage(getString(R.string.stock_link_remove_q, l.menu, l.item))
                        .setPositiveButton(R.string.stock_link_remove) { _, _ -> Stock.removeLink(this@StockActivity, l); load(); shown?.dismiss(); linksDialog() }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            })
        }
        form.addView(section(getString(R.string.stock_link_add)).apply { setPadding(0, dp(18), 0, 0) })
        val menuNames = Menu.all(this).flatMap { m -> listOf(m.name) + m.variants.map { v -> "${m.name} (${v.label})" } }
        val menu = autoField(form, getString(R.string.stock_link_menu), menuNames)
        val item = itemField(form)
        val per = numberField(form, getString(R.string.stock_link_per))
        shown = dialog(getString(R.string.stock_links), form) {
            val m = menu.text.toString().trim()
            val i = item.text.toString().trim()
            val p = per.text.toString().toDoubleOrNull()
            if (m.isEmpty() && i.isEmpty()) return@dialog true
            if (m.isEmpty() || i.isEmpty() || p == null || p <= 0) { toast(getString(R.string.stock_link_need_all)); return@dialog false }
            Stock.saveLink(this, SaleLink(m, i, p))
            load()
            toast(getString(R.string.stock_link_saved, m, i))
            true
        }
    }

    private fun save(e: StockEntry, msg: String) {
        Stock.record(this, e)
        load()
        toast(msg)
    }

    /** Now, or the clock time now on the day shown, for an entry made late. */
    private fun entryTime(): Long {
        if (isToday()) return System.currentTimeMillis()
        val now = Calendar.getInstance()
        return (day.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, now.get(Calendar.HOUR_OF_DAY))
            set(Calendar.MINUTE, now.get(Calendar.MINUTE))
            set(Calendar.SECOND, now.get(Calendar.SECOND))
        }.timeInMillis
    }

    /** Plain text, so the day's stock goes to WhatsApp like the sales summary. */
    private fun shareSummary() {
        val live = StockBook.live(entries)
        val shopName = Prefs.shop(this).name.ifBlank { getString(R.string.app_name) }
        val text = buildString {
            append("$shopName — stock, ${dayLabel.text}\n")
            append("Bought: ${StockBook.rupees(live.filter { it.kind == StockBook.PURCHASE }.sumOf { it.amount })}\n")
            append("Wasted: ${StockBook.rupees(book.sumOf { it.wasteValue })}\n")
            val waiting = entries.filter { !it.voided && it.approval == StockBook.PENDING }
            if (waiting.isNotEmpty()) append("Ad hoc, waiting for approval: ${waiting.size}\n")
            if (book.isNotEmpty()) {
                append("\n")
                book.forEach { append(bookLine(it)).append("\n") }
            }
        }
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        startActivity(Intent.createChooser(send, getString(R.string.btn_share_summary)))
    }

    private fun export(csv: String, name: String) {
        pendingCsv = csv
        val pick = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("text/csv")
            .putExtra(Intent.EXTRA_TITLE, name)
        try {
            startActivityForResult(pick, REQ_EXPORT)
        } catch (_: Exception) {
            toast(getString(R.string.export_no_picker))
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_EXPORT) return
        val csv = pendingCsv
        pendingCsv = null
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null || csv == null) return
        try {
            contentResolver.openOutputStream(uri)!!.use { it.write(csv.toByteArray()) }
            toast(getString(R.string.export_ok))
        } catch (e: Exception) {
            toast(getString(R.string.export_failed, e.message ?: ""))
        }
    }

    // ── Form pieces ─────────────────────────────────────────────────────

    private fun form() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(24), dp(8), dp(24), dp(8))
    }

    /** OK keeps the dialog open when [onOk] says the form is not complete. */
    private fun dialog(title: String, form: LinearLayout, onOk: () -> Boolean): AlertDialog {
        val d = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(ScrollView(this).apply { addView(form) })
            .setPositiveButton(R.string.stock_save, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        d.setOnShowListener {
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { if (onOk()) d.dismiss() }
        }
        d.show()
        return d
    }

    private fun label(s: String) = text(s, 13f, colour = R.color.ink_soft).apply { setPadding(0, dp(10), 0, dp(4)) }

    private fun fieldParams() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48))

    private fun edit(hint: String, decimal: Boolean = false): EditText = style(EditText(this), hint, decimal)

    private fun <T : EditText> style(e: T, hint: String, decimal: Boolean): T = e.apply {
        this.hint = hint
        setBackgroundResource(R.drawable.field)
        setPadding(dp(12), 0, dp(12), 0)
        setTextColor(getColor(R.color.ink))
        setHintTextColor(getColor(R.color.ink_faint))
        textSize = 15f
        isSingleLine = true
        inputType = if (decimal) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
    }

    private fun textField(form: LinearLayout, name: String): EditText {
        form.addView(label(name))
        return edit(name).also { form.addView(it, fieldParams()) }
    }

    private fun numberField(form: LinearLayout, name: String): EditText {
        form.addView(label(name))
        return edit(name, decimal = true).also { form.addView(it, fieldParams()) }
    }

    private fun autoField(form: LinearLayout, name: String, options: List<String>): AutoCompleteTextView {
        form.addView(label(name))
        val f = style(AutoCompleteTextView(this), name, decimal = false).apply {
            threshold = 1
            setAdapter(ArrayAdapter(this@StockActivity, android.R.layout.simple_dropdown_item_1line, options))
        }
        form.addView(f, fieldParams())
        return f
    }

    private fun itemField(form: LinearLayout) = autoField(form, getString(R.string.stock_item), Stock.items(this).map { it.name })

    private fun unitField(form: LinearLayout) = autoField(form, getString(R.string.stock_unit),
        (Stock.items(this).map { it.unit } + StockBook.UNITS).filter { it.isNotBlank() }.distinct()).apply {
        inputType = InputType.TYPE_CLASS_TEXT
    }

    /** Picking a known item fills in its unit, and its last price where there is a price box. */
    private fun fillFromItem(item: AutoCompleteTextView, unit: EditText, rate: EditText?) {
        fun fill() {
            val known = Stock.item(this, item.text.toString()) ?: return
            if (unit.text.isBlank()) unit.setText(known.unit)
            if (rate != null && rate.text.isBlank() && known.rate > 0) rate.setText(StockBook.qty(known.rate))
        }
        item.setOnItemClickListener { _, _, _, _ -> fill() }
        item.setOnFocusChangeListener { _, has -> if (!has) fill() }
    }

    /** A row of radio buttons; returns the index picked, the first by default. */
    private fun choice(form: LinearLayout, options: List<String>): () -> Int {
        val g = RadioGroup(this).apply { orientation = if (options.size > 3) RadioGroup.VERTICAL else RadioGroup.HORIZONTAL }
        val ids = options.map { o ->
            RadioButton(this).apply {
                id = View.generateViewId()
                text = o
                textSize = 15f
                setTextColor(getColor(R.color.ink))
            }.also { g.addView(it) }.id
        }
        g.check(ids[0])
        form.addView(g)
        return { ids.indexOf(g.checkedRadioButtonId).coerceAtLeast(0) }
    }

    // ── Page pieces ─────────────────────────────────────────────────────

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundResource(R.drawable.card)
        setPadding(dp(18), dp(18), dp(18), dp(18))
    }.also {
        page.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
    }

    private fun section(s: String) = text(s.uppercase(Locale.getDefault()), 11f, bold = true, colour = R.color.ink_faint).apply {
        letterSpacing = 0.08f
        setPadding(0, 0, 0, dp(10))
    }

    private fun weight(start: Int = 0) = LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(start) }

    private fun payButton(s: String, onClick: () -> Unit) = Button(this).apply {
        text = s
        isAllCaps = false
        textSize = 15f
        setTextColor(getColor(R.color.ink))
        setBackgroundResource(R.drawable.btn_secondary)
        setOnClickListener { onClick() }
    }

    private fun primaryButton(s: String, onClick: () -> Unit) = Button(this).apply {
        text = s
        isAllCaps = false
        textSize = 15f
        setTextColor(getColor(R.color.on_accent))
        setBackgroundResource(R.drawable.btn_primary)
        setOnClickListener { onClick() }
    }

    private fun topButton(s: String, onClick: () -> Unit) = Button(this).apply {
        text = s
        isAllCaps = false
        textSize = 14f
        minWidth = dp(44)
        minimumWidth = dp(44)
        minHeight = 0
        minimumHeight = 0
        setTextColor(getColor(R.color.ink))
        setBackgroundResource(R.drawable.btn_secondary)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40))
    }

    private fun text(s: String, size: Float, bold: Boolean = false, colour: Int = R.color.ink) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(getColor(colour))
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun isToday(): Boolean {
        val now = Calendar.getInstance()
        return now.get(Calendar.YEAR) == day.get(Calendar.YEAR) && now.get(Calendar.DAY_OF_YEAR) == day.get(Calendar.DAY_OF_YEAR)
    }

    private fun dayKey() = SimpleDateFormat("yyyyMMdd", Locale.US).format(day.time)
    private fun fileDay() = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(day.time)

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQ_EXPORT = 8
    }
}
