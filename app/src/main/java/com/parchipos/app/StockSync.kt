package com.parchipos.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Somewhere the stock book is copied to. IceCreamOS today; Omni POS, or the
 * dashboard's own store, is one more of these, added to [StockSync.targets].
 * Each target keeps its own record of what it has, so adding one later sends
 * it the whole book once and then keeps it in step.
 */
interface StockTarget {
    /** Short and file-name safe: it names this target's sent-state file. */
    val id: String
    val label: String
    fun configured(c: Context): Boolean

    /**
     * Sends [batch] (possibly empty, which still asks for news) and returns
     * what came back: which uids it now holds, and any approvals decided.
     */
    fun push(c: Context, batch: List<StockEntry>): StockReply
}

class StockReply(val accepted: Set<String>, val approvals: Map<String, String>)

class StockSyncError(msg: String) : Exception(msg)

/** IceCreamOS, with the same server and phone key as bill sync. */
object IceCreamOsStock : StockTarget {
    override val id = "icecreamos"
    override val label = "IceCreamOS"

    override fun configured(c: Context) = Sync.configured(c)

    override fun push(c: Context, batch: List<StockEntry>): StockReply {
        val body = JSONObject().put("entries", JSONArray().apply { batch.forEach { put(Stock.toJson(it)) } })
        val (code, text) = try {
            Sync.request("POST", Prefs.serverUrl(c) + "/api/pos-sync/stock", Prefs.syncKey(c), body.toString())
        } catch (e: Exception) {
            throw StockSyncError("Offline or server unreachable (${e.javaClass.simpleName})")
        }
        // Until IceCreamOS is updated, entries wait on the phone; nothing is lost.
        if (code == 404) throw StockSyncError("IceCreamOS does not take stock entries yet. They are kept on this phone.")
        if (code == 401) throw StockSyncError("Key not recognised — check it in IceCreamOS")
        if (code !in 200..299) throw StockSyncError("Server error $code")
        val res = try { JSONObject(text) } catch (_: Exception) { JSONObject() }

        val accepted = HashSet<String>()
        val results = res.optJSONArray("results") ?: JSONArray()
        for (i in 0 until results.length()) {
            val r = results.getJSONObject(i)
            // INVALID means this phone sent something broken: keep it and say so.
            if (r.optString("status") != "INVALID") accepted.add(r.optString("uid"))
        }
        if (batch.isNotEmpty() && accepted.isEmpty()) {
            throw StockSyncError("Server refused stock entries: " + (results.optJSONObject(0)?.optString("reason") ?: ""))
        }
        val approvals = HashMap<String, String>()
        val ans = res.optJSONArray("approvals") ?: JSONArray()
        for (i in 0 until ans.length()) {
            val a = ans.getJSONObject(i)
            val v = a.optString("approval")
            if (v == StockBook.APPROVED || v == StockBook.REJECTED || v == StockBook.PENDING) approvals[a.optString("uid")] = v
        }
        return StockReply(accepted, approvals)
    }
}

object StockSync {
    private const val BATCH = 20

    /** Where the stock book goes. Omni POS joins this list when it has an endpoint. */
    val targets: List<StockTarget> = listOf(IceCreamOsStock)

    private val running = AtomicBoolean(false)

    fun configured(c: Context) = targets.any { it.configured(c) }

    /** Entries any configured target has not got in their current state. */
    fun pending(c: Context): Set<String> {
        val all = Stock.all(c)
        return targets.filter { it.configured(c) }.flatMap { t ->
            val sent = sent(c, t)
            all.filter { (sent[it.uid] ?: -1L) < it.updatedAt }.map { it.uid }
        }.toSet()
    }

    /** Safe to call often. [done] gets "" on success or the first target's error. */
    fun kick(c: Context, done: ((String) -> Unit)? = null) {
        if (!configured(c) || !running.compareAndSet(false, true)) return
        val app = c.applicationContext
        thread(name = "parchi-stock-sync") {
            var err = ""
            try {
                for (t in targets.filter { it.configured(app) }) {
                    val e = try { runOnce(app, t); "" } catch (x: StockSyncError) { x.message ?: "Sync failed" }
                    Prefs.saveStockSyncStatus(app, t.id, e)
                    if (err.isEmpty()) err = e
                }
            } catch (e: Exception) {
                err = e.message ?: e.javaClass.simpleName
            } finally {
                running.set(false)
            }
            done?.invoke(err)
        }
    }

    private fun runOnce(c: Context, t: StockTarget) {
        var asked = false
        while (true) {
            val sent = sent(c, t)
            val batch = Stock.all(c).filter { (sent[it.uid] ?: -1L) < it.updatedAt }.sortedBy { it.updatedAt }.take(BATCH)
            // With nothing to send, one empty call still brings back approvals.
            if (batch.isEmpty() && asked) break
            val reply = t.push(c, batch)
            asked = true
            markSent(c, t, batch.filter { it.uid in reply.accepted })
            Stock.setApprovals(c, reply.approvals)
            if (batch.isEmpty()) break
        }
        pushDerived(c, t)
    }

    /** Days back whose sales and wastage are resent when they change (a late void, a bill moved). */
    private const val DERIVED_DAYS = 7

    /**
     * Sends the rows the phone works out rather than stores: SALES, what each
     * recent day's bills used of each stock item, and WASTE, the wastage
     * register as stock lines. Each goes again whenever it changes, with a
     * newer updatedAt, and the server keeps the newest, so IceCreamOS shows
     * the same statement as the phone.
     */
    private fun pushDerived(c: Context, t: StockTarget) {
        val names = HashMap<String, StockItem>()
        Stock.all(c).sortedBy { it.time }.forEach { names[it.key] = StockItem(it.item.trim(), it.unit) }
        Stock.items(c).forEach { names[StockBook.normal(it.name)] = it }
        val lastSent = derivedSent(c, t)
        val rows = ArrayList<StockEntry>()
        val cal = Calendar.getInstance()
        val fmt = SimpleDateFormat("yyyyMMdd", Locale.US)
        val days = ArrayList<String>()
        repeat(DERIVED_DAYS) {
            val day = fmt.format(cal.time)
            days.add(day)
            val (sold, _) = Stock.salesFor(c, day)
            val noon = (cal.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, 12); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
            // Items sold before, now at nothing (a voided bill), go again as 0.
            val keys = sold.keys + lastSent.keys.filter { it.startsWith("sales-$day-") }.map { it.removePrefix("sales-$day-") }
            for (k in keys) {
                val item = names[k] ?: continue
                rows.add(StockEntry(kind = StockBook.SALES, time = noon, item = item.name, unit = item.unit, qty = sold[k] ?: 0.0, uid = "sales-$day-$k"))
            }
            cal.add(Calendar.DAY_OF_MONTH, -1)
        }
        rows.addAll(Stock.registerWaste(c, days.flatMap { Wastage.forDay(c, it) }))
        val now = System.currentTimeMillis()
        val changed = rows.filter { lastSent[it.uid] != print(it) }.map { it.copy(updatedAt = now) }
        for (batch in changed.chunked(BATCH)) {
            val reply = t.push(c, batch)
            markDerivedSent(c, t, batch.filter { it.uid in reply.accepted })
            Stock.setApprovals(c, reply.approvals)
        }
    }

    /** What a derived row looked like when sent: any change sends it again. */
    private fun print(e: StockEntry) = listOf(e.item.trim(), e.unit, StockBook.qty(e.qty), e.reason, e.note, e.voided.toString()).joinToString("|")

    // ── stock-derived-synced-<target>.json: uid → the row as sent ────────

    private fun derivedFile(t: StockTarget) = "stock-derived-synced-${t.id}.json"

    @Synchronized
    private fun derivedSent(c: Context, t: StockTarget): Map<String, String> {
        val f = File(c.filesDir, derivedFile(t))
        if (!f.exists()) return emptyMap()
        return try {
            val o = JSONObject(f.readText())
            o.keys().asSequence().associateWith { o.getString(it) }
        } catch (_: Exception) { emptyMap() }
    }

    @Synchronized
    private fun markDerivedSent(c: Context, t: StockTarget, rows: List<StockEntry>) {
        if (rows.isEmpty()) return
        val o = JSONObject(derivedSent(c, t))
        rows.forEach { o.put(it.uid, print(it)) }
        val tmp = File(c.filesDir, "${derivedFile(t)}.tmp")
        tmp.writeText(o.toString())
        tmp.renameTo(File(c.filesDir, derivedFile(t)))
    }

    // ── stock-synced-<target>.json: uid → updatedAt the target has ──────

    @Synchronized
    fun forget(c: Context) = targets.forEach {
        File(c.filesDir, file(it)).delete()
        File(c.filesDir, derivedFile(it)).delete()
    }

    private fun file(t: StockTarget) = "stock-synced-${t.id}.json"

    @Synchronized
    private fun sent(c: Context, t: StockTarget): Map<String, Long> {
        val f = File(c.filesDir, file(t))
        if (!f.exists()) return emptyMap()
        return try {
            val o = JSONObject(f.readText())
            o.keys().asSequence().associateWith { o.getLong(it) }
        } catch (_: Exception) {
            emptyMap() // unreadable: resend everything; the target ignores what it has
        }
    }

    @Synchronized
    private fun markSent(c: Context, t: StockTarget, entries: List<StockEntry>) {
        if (entries.isEmpty()) return
        val o = JSONObject(sent(c, t))
        entries.forEach { o.put(it.uid, it.updatedAt) }
        val tmp = File(c.filesDir, "${file(t)}.tmp")
        tmp.writeText(o.toString())
        tmp.renameTo(File(c.filesDir, file(t)))
    }
}
