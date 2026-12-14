package com.parchipos.app

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * One line in the stock book: something bought, thrown away, or counted at
 * closing. Raw materials (milk, cones, tubs, syrup), not menu items: the menu
 * is what is sold, this is what it is made from Wastage is not kept
 * here: it comes from the wastage register ([Wastage]) as WASTE lines.
 *
 * Kept free of Android so the arithmetic can be checked on its own.
 */
data class StockEntry(
    val kind: String,
    val time: Long,
    val item: String,
    val unit: String,
    val qty: Double,
    /** Rupees per [unit]. Purchases carry the price paid; wastage and counts the last known rate. */
    val rate: Double = 0.0,
    val supplier: String = "",
    /** CASH, UPI or CREDIT, for purchases. */
    val payment: String = "",
    /** Why it was thrown away, for wastage. */
    val reason: String = "",
    val note: String = "",
    val voided: Boolean = false,
    /**
     * Empty for an ordinary entry. PENDING for an ad hoc purchase until the
     * owner approves or rejects it on IceCreamOS, which sends the answer back.
     */
    val approval: String = "",
    /** Why it was flagged, as the phone saw it at the counter. */
    val flagReason: String = "",
    val uid: String = UUID.randomUUID().toString(),
    /** Bumped by every edit on this phone; the server keeps the newest state. */
    val updatedAt: Long = System.currentTimeMillis(),
) {
    val amount: Double get() = qty * rate
    val day: String get() = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(time))
    val key: String get() = StockBook.normal(item)
}

/** What one item did on one day. */
data class ItemDay(
    val item: String,
    val unit: String,
    /** Last count before this day; null when it has never been counted. */
    val opening: Double?,
    val bought: Double,
    val wasted: Double,
    /** This day's count; null until someone counts it. */
    val closing: Double?,
    /** Rupees per unit, for putting a value on wastage and usage. */
    val rate: Double,
    /** What the day's bills should have used, through the sales links. */
    val sold: Double = 0.0,
    /** False when no menu item is linked to this stock item, so [sold] says nothing. */
    val linked: Boolean = false,
) {
    /**
     * Opening + bought − wasted − closing: what went into what was sold, plus
     * anything that left without being written down. The dashboard sets this
     * against what the day's sales should have used; the gap is the hidden loss.
     * Negative means more was counted than should be there, usually a purchase
     * that was never entered.
     */
    val used: Double? get() = if (opening == null || closing == null) null else opening + bought - wasted - closing
    val wasteValue: Double get() = wasted * rate
    val usedValue: Double? get() = used?.let { it * rate }

    /** Opening + purchases − sales − wastage: what the count should come to. */
    val calculated: Double? get() = opening?.let { it + bought - sold - wasted }

    /**
     * Actual count − calculated closing. Negative is stock that left with no
     * bill and no wastage entry; positive is more on the shelf than the books
     * explain. Kept apart from wastage so it can be looked into, not booked away.
     */
    val difference: Double? get() {
        val calc = calculated ?: return null
        val c = closing ?: return null
        val d = c - calc
        return if (kotlin.math.abs(d) < 1e-9) 0.0 else d
    }
    val differenceValue: Double? get() = difference?.let { it * rate }
}

/**
 * One menu item's pull on one stock item: "Mango cup (Small)" uses 0.08 kg of
 * "Mango tub". [menu] is the name on the bill; a plain item name also covers
 * every size of it, unless a size has a link of its own.
 */
data class SaleLink(val menu: String, val item: String, val per: Double)

object StockBook {
    const val PURCHASE = "PURCHASE"
    const val WASTE = "WASTE"
    const val CLOSING = "CLOSING"
    /** Only ever sent to the server, never kept on the phone: what bills used. */
    const val SALES = "SALES"

    const val PENDING = "PENDING"
    const val APPROVED = "APPROVED"
    const val REJECTED = "REJECTED"

    const val DEF_ADHOC_LIMIT = 1000.0

    val UNITS = listOf("kg", "g", "L", "ml", "pcs", "pack", "tub", "box", "bottle", "dozen")

    /** "  Full Cream  milk " and "full cream milk" are the same item. */
    fun normal(name: String): String = name.trim().lowercase(Locale.US).replace(Regex("\\s+"), " ")

    /**
     * Why a purchase needs the owner's approval, or nothing when it doesn't.
     * Ad hoc means bought from someone off the regular list, or a bill bigger
     * than the shop's limit. A limit of 0 or less turns the amount check off;
     * an empty supplier list turns the supplier check off.
     */
    fun adhocReasons(amount: Double, supplier: String, regularSuppliers: List<String>, limit: Double): List<String> {
        val out = ArrayList<String>()
        val regular = regularSuppliers.map { normal(it) }.filter { it.isNotEmpty() }
        if (regular.isNotEmpty()) {
            val s = normal(supplier)
            if (s.isEmpty()) out.add("No supplier entered")
            else if (s !in regular) out.add("Supplier not on your regular list")
        }
        if (limit > 0 && amount > limit) out.add("Over the ${rupees(limit)} limit")
        return out
    }

    /** Entries that count: not voided, and not a purchase the owner rejected. */
    fun live(entries: List<StockEntry>): List<StockEntry> =
        entries.filter { !it.voided && it.approval != REJECTED }

    /**
     * Each item's day: every item with an entry on [day], or a count before it.
     * When an item is counted twice in a day, the later count stands.
     */
    fun dayBook(
        entries: List<StockEntry>,
        day: String,
        sold: Map<String, Double> = emptyMap(),
        linked: Set<String> = emptySet(),
    ): List<ItemDay> {
        val all = live(entries)
        val keys = LinkedHashSet<String>()
        all.filter { it.day == day }.sortedBy { it.time }.forEach { keys.add(it.key) }
        all.filter { it.kind == CLOSING && it.day < day }.forEach { keys.add(it.key) }

        return keys.map { k ->
            val mine = all.filter { it.key == k }
            val today = mine.filter { it.day == day }
            val opening = mine.filter { it.kind == CLOSING && it.day < day }
                .maxWithOrNull(compareBy<StockEntry>({ it.day }, { it.time }))?.qty
            val closing = today.filter { it.kind == CLOSING }.maxByOrNull { it.time }?.qty
            val newest = mine.filter { it.day <= day }.maxByOrNull { it.time } ?: mine.first()
            ItemDay(
                item = newest.item.trim(),
                unit = newest.unit,
                opening = opening,
                bought = today.filter { it.kind == PURCHASE }.sumOf { it.qty },
                wasted = today.filter { it.kind == WASTE }.sumOf { it.qty },
                closing = closing,
                rate = rateOn(mine, day),
                sold = sold[k] ?: 0.0,
                linked = k in linked,
            )
        }.sortedBy { normal(it.item) }
    }

    /** The latest price paid on or before [day], else any price this item ever had. */
    fun rateOn(entries: List<StockEntry>, day: String): Double {
        val paid = entries.filter { it.kind == PURCHASE && it.rate > 0 }
        return (paid.filter { it.day <= day }.maxByOrNull { it.time } ?: paid.maxByOrNull { it.time })?.rate
            ?: entries.filter { it.rate > 0 }.maxByOrNull { it.time }?.rate
            ?: 0.0
    }

    /** What a count should come to, before it is made: opening + bought − sales − wasted. */
    fun expected(d: ItemDay): Double? = d.calculated

    /** "Momos (Half)" is a size of "Momos". */
    fun baseName(line: String): String = line.substringBefore(" (").trim()

    /** The links that apply to one bill line: its own, else its plain item's. */
    fun linksFor(line: String, links: List<SaleLink>): List<SaleLink> {
        val own = links.filter { normal(it.menu) == normal(line) }
        if (own.isNotEmpty()) return own
        val base = normal(baseName(line))
        return links.filter { normal(it.menu) == base }
    }

    /**
     * What a day's bill lines used, by stock item key. A line with no link
     * whose name is itself a stock item (a bottled drink, a cone sold alone)
     * uses one of it per sale.
     */
    fun salesUse(lines: List<Pair<String, Double>>, links: List<SaleLink>, stockKeys: Set<String>): Map<String, Double> {
        val out = HashMap<String, Double>()
        for ((name, qty) in lines) {
            val ls = linksFor(name, links)
            if (ls.isNotEmpty()) {
                ls.forEach { l -> out.merge(normal(l.item), l.per * qty, Double::plus) }
            } else {
                val k = listOf(normal(name), normal(baseName(name))).firstOrNull { it in stockKeys } ?: continue
                out.merge(k, qty, Double::plus)
            }
        }
        return out
    }

    /** Stock items that sales reach at all: through a link, or by sharing a menu item's name. */
    fun linkedKeys(links: List<SaleLink>, menuNames: List<String>, stockKeys: Set<String>): Set<String> =
        links.map { normal(it.item) }.toSet() + menuNames.map { normal(it) }.filter { it in stockKeys }

    fun rupees(n: Double): String = "₹" + String.format(Locale.US, if (n % 1.0 == 0.0) "%,.0f" else "%,.2f", n)

    fun qty(n: Double): String = if (n % 1.0 == 0.0) String.format(Locale.US, "%.0f", n) else String.format(Locale.US, "%.2f", n).trimEnd('0').trimEnd('.')

    /** One row per entry, the shape a spreadsheet or the dashboard reads. */
    fun toCsv(entries: List<StockEntry>): String {
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val time = SimpleDateFormat("HH:mm", Locale.US)
        val sb = StringBuilder("date,time,kind,item,qty,unit,rate,amount,supplier,payment,reason,note,status,approval,flag_reason,uid\n")
        for (e in entries.sortedBy { it.time }) {
            val d = Date(e.time)
            sb.append(listOf(
                date.format(d), time.format(d), e.kind, e.item.trim(), qty(e.qty), e.unit,
                money(e.rate), money(e.amount), e.supplier, e.payment, e.reason, e.note,
                if (e.voided) "VOID" else "OK", e.approval, e.flagReason, e.uid,
            ).joinToString(",") { csvCell(it) }).append('\n')
        }
        return sb.toString()
    }

    /** The day book as a table: one row per item for [day]. */
    fun dayBookCsv(book: List<ItemDay>, day: String): String {
        val sb = StringBuilder("date,item,unit,opening,purchases,sales,wastage,calculated_closing,actual_closing,difference,rate,waste_value,difference_value,sales_linked\n")
        val d = "${day.substring(0, 4)}-${day.substring(4, 6)}-${day.substring(6, 8)}"
        for (r in book) {
            sb.append(listOf(
                d, r.item, r.unit, r.opening?.let { qty(it) } ?: "", qty(r.bought), qty(r.sold), qty(r.wasted),
                r.calculated?.let { qty(it) } ?: "", r.closing?.let { qty(it) } ?: "",
                r.difference?.let { qty(it) } ?: "", money(r.rate), money(r.wasteValue),
                r.differenceValue?.let { money(it) } ?: "", if (r.linked) "yes" else "no",
            ).joinToString(",") { csvCell(it) }).append('\n')
        }
        return sb.toString()
    }

    private fun money(n: Double): String = String.format(Locale.US, "%.2f", n)

    private fun csvCell(s: String): String =
        if (s.any { it == ',' || it == '"' || it == '\n' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
}
