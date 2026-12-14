package com.parchipos.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** An item the shop stocks, remembered so it can be picked instead of typed. */
data class StockItem(val name: String, val unit: String, val rate: Double = 0.0)

/**
 * The stock book on this phone: purchases, wastage and closing counts, one
 * JSON object per line, written the way sales are. Like a sale, an entry is
 * complete once it is in the file; sending it to IceCreamOS only catches up.
 */
object Stock {
    private const val FILE = "stock.jsonl"
    private const val ITEMS = "stock-items.json"

    @Synchronized
    fun record(c: Context, e: StockEntry) {
        File(c.filesDir, FILE).appendText(toJson(e).toString() + "\n")
        remember(c, StockItem(e.item.trim(), e.unit, e.rate))
    }

    @Synchronized
    fun all(c: Context): List<StockEntry> {
        val f = File(c.filesDir, FILE)
        if (!f.exists()) return emptyList()
        // One damaged line costs one entry, not the book.
        return f.readLines().mapNotNull { line ->
            if (line.isBlank()) null else try { fromJson(JSONObject(line)) } catch (_: Exception) { null }
        }
    }

    fun forDay(c: Context, day: String): List<StockEntry> = all(c).filter { it.day == day }

    @Synchronized
    fun setVoided(c: Context, uid: String, voided: Boolean) =
        update(c, uid) { it.copy(voided = voided, updatedAt = System.currentTimeMillis()) }

    /**
     * The owner's answer from IceCreamOS. Not an edit made here, so it leaves
     * updatedAt alone and the entry is not sent back.
     */
    @Synchronized
    fun setApprovals(c: Context, answers: Map<String, String>) {
        if (answers.isEmpty()) return
        val all = all(c)
        if (all.none { it.uid in answers && answers[it.uid] != it.approval }) return
        rewrite(c, all.map { e -> answers[e.uid]?.let { e.copy(approval = it) } ?: e })
    }

    @Synchronized
    private fun update(c: Context, uid: String, change: (StockEntry) -> StockEntry) {
        rewrite(c, all(c).map { if (it.uid == uid) change(it) else it })
    }

    private fun rewrite(c: Context, entries: List<StockEntry>) {
        val tmp = File(c.filesDir, "$FILE.tmp")
        tmp.writeText(entries.joinToString("") { toJson(it).toString() + "\n" })
        tmp.renameTo(File(c.filesDir, FILE))
    }

    // ── Items ───────────────────────────────────────────────────────────

    /** Every item ever entered or added, newest unit and rate, by name. */
    @Synchronized
    fun items(c: Context): List<StockItem> {
        val byKey = LinkedHashMap<String, StockItem>()
        savedItems(c).forEach { byKey[StockBook.normal(it.name)] = it }
        return byKey.values.sortedBy { StockBook.normal(it.name) }
    }

    fun item(c: Context, name: String): StockItem? = items(c).find { StockBook.normal(it.name) == StockBook.normal(name) }

    /** Adds the item, or brings its unit and last price up to date. */
    @Synchronized
    fun remember(c: Context, item: StockItem) {
        if (item.name.isBlank()) return
        val k = StockBook.normal(item.name)
        val old = savedItems(c).find { StockBook.normal(it.name) == k }
        val merged = StockItem(item.name.trim(), item.unit.ifBlank { old?.unit ?: "" }, if (item.rate > 0) item.rate else old?.rate ?: 0.0)
        if (merged == old) return
        writeItems(c, savedItems(c).filterNot { StockBook.normal(it.name) == k } + merged)
    }

    private fun savedItems(c: Context): List<StockItem> {
        val f = File(c.filesDir, ITEMS)
        if (!f.exists()) return emptyList()
        return try {
            val a = JSONArray(f.readText())
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                StockItem(o.getString("name"), o.optString("unit", ""), o.optDouble("rate", 0.0))
            }
        } catch (_: Exception) { emptyList() }
    }

    private fun writeItems(c: Context, items: List<StockItem>) {
        val a = JSONArray()
        items.forEach { a.put(JSONObject().put("name", it.name).put("unit", it.unit).put("rate", it.rate)) }
        val tmp = File(c.filesDir, "$ITEMS.tmp")
        tmp.writeText(a.toString())
        tmp.renameTo(File(c.filesDir, ITEMS))
    }

    // ── Sales links ─────────────────────────────────────────────────────

    private const val LINKS = "stock-links.json"

    @Synchronized
    fun links(c: Context): List<SaleLink> {
        val f = File(c.filesDir, LINKS)
        if (!f.exists()) return emptyList()
        return try {
            val a = JSONArray(f.readText())
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                SaleLink(o.getString("menu"), o.getString("item"), o.getDouble("per"))
            }
        } catch (_: Exception) { emptyList() }
    }

    /** Adds the link, or replaces the one for the same menu item and stock item. */
    @Synchronized
    fun saveLink(c: Context, link: SaleLink) {
        val same = { l: SaleLink -> StockBook.normal(l.menu) == StockBook.normal(link.menu) && StockBook.normal(l.item) == StockBook.normal(link.item) }
        writeLinks(c, links(c).filterNot(same) + link)
    }

    @Synchronized
    fun removeLink(c: Context, link: SaleLink) = writeLinks(c, links(c).filterNot { it == link })

    private fun writeLinks(c: Context, links: List<SaleLink>) {
        val a = JSONArray()
        links.forEach { a.put(JSONObject().put("menu", it.menu).put("item", it.item).put("per", it.per)) }
        val tmp = File(c.filesDir, "$LINKS.tmp")
        tmp.writeText(a.toString())
        tmp.renameTo(File(c.filesDir, LINKS))
    }

    /**
     * What the day's bills used, by stock item, and which stock items sales
     * reach at all. Voided bills don't count; every device's bills do, since
     * they all sell from the same shelf.
     */
    fun salesFor(c: Context, day: String): Pair<Map<String, Double>, Set<String>> {
        val links = links(c)
        val keys = stockKeys(c)
        val lines = Sales.forDay(c, day).filter { !it.voided }.flatMap { s -> s.lines.map { it.name to it.qty.toDouble() } }
        val menuNames = Menu.all(c).flatMap { m -> listOf(m.name) + m.variants.map { v -> "${m.name} (${v.label})" } } + lines.map { it.first }
        return StockBook.salesUse(lines, links, keys) to StockBook.linkedKeys(links, menuNames, keys)
    }

    private fun stockKeys(c: Context): Set<String> = (items(c).map { StockBook.normal(it.name) } + all(c).map { it.key }).toSet()

    /**
     * The wastage register as stock lines. A raw material written off is that
     * item; a dish written off ("Mango cup (Small)", 2) is what it is made of,
     * through the sales links, as if it had been sold. Voided entries come
     * through voided, so the server drops them too.
     */
    fun registerWaste(c: Context, entries: List<Wastage.Entry>): List<StockEntry> {
        val links = links(c)
        val keys = stockKeys(c)
        val known = HashMap<String, StockItem>()
        all(c).sortedBy { it.time }.forEach { known[it.key] = StockItem(it.item.trim(), it.unit) }
        items(c).forEach { known[StockBook.normal(it.name)] = it }
        return entries.flatMap { w ->
            val reason = Wastage.reasonName(w.reason)
            if (w.material) {
                listOf(StockEntry(kind = StockBook.WASTE, time = w.time, item = w.name, unit = known[StockBook.normal(w.name)]?.unit ?: w.unit,
                    qty = w.qty, reason = reason, note = w.note, voided = w.voided, uid = "wst-${w.id}"))
            } else {
                StockBook.salesUse(listOf(w.name to w.qty), links, keys).map { (k, q) ->
                    val si = known[k] ?: StockItem(k, "")
                    StockEntry(kind = StockBook.WASTE, time = w.time, item = si.name, unit = si.unit, qty = q,
                        reason = reason, note = listOf(w.name, w.note).filter { n -> n.isNotBlank() }.joinToString(" · "),
                        voided = w.voided, uid = "wst-${w.id}-$k")
                }
            }
        }
    }

    /** The stock book with the register's wastage for [days] (yyyyMMdd) mixed in. */
    fun withRegister(c: Context, days: Collection<String>): List<StockEntry> =
        all(c) + registerWaste(c, days.flatMap { Wastage.forDay(c, it) })

    // ── JSON ────────────────────────────────────────────────────────────

    /** The same shape goes to the phone's file and to every sync target. */
    fun toJson(e: StockEntry): JSONObject = JSONObject()
        .put("uid", e.uid).put("kind", e.kind).put("time", e.time).put("day", e.day)
        .put("item", e.item.trim()).put("unit", e.unit).put("qty", e.qty).put("rate", e.rate)
        .put("amount", e.amount).put("supplier", e.supplier).put("payment", e.payment)
        .put("reason", e.reason).put("note", e.note).put("voided", e.voided)
        .put("approval", e.approval).put("flagReason", e.flagReason).put("updatedAt", e.updatedAt)

    fun fromJson(o: JSONObject): StockEntry = StockEntry(
        kind = o.getString("kind"),
        time = o.getLong("time"),
        item = o.getString("item"),
        unit = o.optString("unit", ""),
        qty = o.getDouble("qty"),
        rate = o.optDouble("rate", 0.0),
        supplier = o.optString("supplier", ""),
        payment = o.optString("payment", ""),
        reason = o.optString("reason", ""),
        note = o.optString("note", ""),
        voided = o.optBoolean("voided", false),
        approval = o.optString("approval", ""),
        flagReason = o.optString("flagReason", ""),
        uid = o.getString("uid"),
        updatedAt = o.optLong("updatedAt", o.getLong("time")),
    )
}
