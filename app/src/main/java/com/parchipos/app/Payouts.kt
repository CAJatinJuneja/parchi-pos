package com.parchipos.app

import android.content.Context
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Swiggy / Zomato payouts: what each platform should pay for a week's
 * orders, and whether what arrived matches.
 *
 * The owner enters each platform's terms once ([Terms]: commission, GST on
 * it, fees, TDS, packing, payout cycle). Every platform order then has an
 * expected payout ([forOrder]), orders are grouped into the platform's
 * payout weeks ([weeks]), and the money received for a week is recorded
 * against it ([recordReceived]) so the difference shows.
 *
 * The arithmetic is plain and pure (no Android calls), so it is tested on
 * its own. It follows the platforms' statements: order value = food +
 * packing - the restaurant's discounts; commission and payment fees are a
 * percentage of it, with 18% GST on them; under GST section 9(5) the
 * platform pays the 5% GST on food and, when menu prices include it, takes
 * it back out of the order value (5/105). A week is worked out on its
 * totals, as the statement does, not order by order.
 */
object Payouts {

    data class Terms(
        /** Commission, percent. */
        val commissionPct: Double = 0.0,
        /** Whether the commission is also charged on the packing charge. */
        val commissionOnPacking: Boolean = true,
        /** Payment collection / other percentage fee, on the order value. */
        val feePct: Double = 0.0,
        /** Fixed fee per order, rupees (before GST). */
        val feePerOrder: Double = 0.0,
        /** GST on the commission and fees, percent. */
        val gstOnFeesPct: Double = 18.0,
        /** Income-tax TDS (194-O) the platform holds back, percent of the order value. */
        val tdsPct: Double = 0.0,
        /**
         * Food GST the platform pays under section 9(5) and takes back from
         * GST-inclusive prices, percent (5); 0 when it charges the customer on top.
         */
        val platformGstPct: Double = 0.0,
        /** How much of a discount on the order the restaurant pays, percent; the platform pays the rest. */
        val restaurantDiscountSharePct: Double = 100.0,
        /** Day the payout week starts: Calendar.MONDAY … SUNDAY. */
        val weekStart: Int = Calendar.MONDAY,
        /** The week's money arrives this many days after the week starts. */
        val payoutAfterDays: Int = 10,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("commissionPct", commissionPct).put("commissionOnPacking", commissionOnPacking)
            .put("feePct", feePct).put("feePerOrder", feePerOrder).put("gstOnFeesPct", gstOnFeesPct)
            .put("tdsPct", tdsPct).put("platformGstPct", platformGstPct).put("restaurantDiscountSharePct", restaurantDiscountSharePct)
            .put("weekStart", weekStart).put("payoutAfterDays", payoutAfterDays)

        companion object {
            fun from(o: JSONObject?): Terms {
                if (o == null) return Terms()
                fun d(k: String, def: Double) = o.optDouble(k, def).takeIf { !it.isNaN() } ?: def
                return Terms(
                    commissionPct = d("commissionPct", 0.0), commissionOnPacking = o.optBoolean("commissionOnPacking", true),
                    feePct = d("feePct", 0.0), feePerOrder = d("feePerOrder", 0.0), gstOnFeesPct = d("gstOnFeesPct", 18.0),
                    tdsPct = d("tdsPct", 0.0), platformGstPct = d("platformGstPct", 0.0), restaurantDiscountSharePct = d("restaurantDiscountSharePct", 100.0),
                    weekStart =o.optInt("weekStart", Calendar.MONDAY).coerceIn(1, 7),
                    payoutAfterDays = o.optInt("payoutAfterDays", 10).coerceIn(0, 60),
                )
            }
        }
    }

    /** One order's money, as the platform's statement shows it. */
    data class Breakdown(
        val food: Double,
        val packing: Double,
        /** The restaurant's share of the discount. */
        val discount: Double,
        val commission: Double,
        val fees: Double,
        val gst: Double,
        val tds: Double,
        /** Food GST (9(5)) taken back out of GST-inclusive prices. */
        val foodGst: Double = 0.0,
    ) {
        /** What the customer's order is worth to the restaurant before the platform's cut. */
        val gross: Double get() = r2(food + packing - discount)
        val deductions: Double get() = r2(commission + fees + gst + tds + foodGst)
        val payout: Double get() = r2(gross - deductions)

        operator fun plus(o: Breakdown) = Breakdown(
            r2(food + o.food), r2(packing + o.packing), r2(discount + o.discount),
            r2(commission + o.commission), r2(fees + o.fees), r2(gst + o.gst), r2(tds + o.tds), r2(foodGst + o.foodGst),
        )

        companion object { val ZERO = Breakdown(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0) }
    }

    /** Expected payout for one platform order. Voided orders are worth nothing. */
    fun forOrder(s: Sale, t: Terms): Breakdown =
        if (s.voided) Breakdown.ZERO else compute(s.subtotal, s.packing, s.discount * t.restaurantDiscountSharePct / 100, 1, t)

    /** The arithmetic, on totals: [orders] orders of [food0] + [packing0] - [discount0]. */
    fun compute(food0: Double, packing0: Double, discount0: Double, orders: Int, t: Terms): Breakdown {
        if (orders == 0) return Breakdown.ZERO
        // In whole paise, each figure rounded half up once, as the statements print them.
        val food = Protocol.paise(food0)
        val packing = Protocol.paise(packing0)
        val discount = Protocol.paise(discount0)
        val gross = food + packing - discount
        val base = food - discount + if (t.commissionOnPacking) packing else 0
        fun pct(of: Long, p: Double): Long = Math.round(of * p / 100)
        val commission = pct(base, t.commissionPct)
        val fees = pct(gross, t.feePct) + Protocol.paise(t.feePerOrder) * orders
        val gst = pct(commission + fees, t.gstOnFeesPct)
        val tds = pct(gross, t.tdsPct)
        val foodGst = Math.round(gross * t.platformGstPct / (100 + t.platformGstPct))
        fun rs(p: Long) = Protocol.rupees(p)
        return Breakdown(rs(food), rs(packing), rs(discount), rs(commission), rs(fees), rs(gst), rs(tds), rs(foodGst))
    }

    /** A week's (or any set's) expected payout, worked out on its totals as the platform's statement is. */
    fun forOrders(sales: List<Sale>, t: Terms): Breakdown {
        val live = sales.filterNot { it.voided }
        return compute(live.sumOf { it.subtotal }, live.sumOf { it.packing }, live.sumOf { it.discount } * t.restaurantDiscountSharePct / 100, live.size, t)
    }

    /** Midnight of the first day of the payout week [time] falls in. */
    fun weekStartOf(time: Long, t: Terms): Long {
        val c = Calendar.getInstance().apply {
            timeInMillis = time
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        while (c.get(Calendar.DAY_OF_WEEK) != t.weekStart) c.add(Calendar.DAY_OF_MONTH, -1)
        return c.timeInMillis
    }

    fun dayKey(t: Long): String = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(t))

    private fun addDays(t: Long, n: Int): Long = Calendar.getInstance().apply { timeInMillis = t; add(Calendar.DAY_OF_MONTH, n) }.timeInMillis

    /**
     * What was recorded as received for one week, and the platform's own
     * adjustments in it (penalties, refunds, a deduction carried from
     * another week): negative takes money off, positive adds.
     */
    data class Received(val amount: Double, val on: Long, val ref: String, val note: String, val adjustment: Double = 0.0)

    // ── Listings: one platform, several restaurants ─────────────────────

    /**
     * A restaurant the outlet is listed as on a platform. One kitchen may be
     * two restaurants on Swiggy (Scoops and Sips for waffles and shakes,
     * Chaska Club for snacks), each with its own commission, statement and
     * payout.
     */
    data class Listing(val id: String, val name: String)

    /**
     * Whose payout: a platform, or one of its listings. A platform with no
     * listings set up is one account.
     */
    data class Account(val channel: String, val listing: Listing? = null) {
        val key: String get() = channel + (listing?.let { ":" + it.id } ?: "")
    }

    private fun listingsKey(ch: String) = "payout.listings.$ch"

    fun listings(c: Context, channel: String): List<Listing> = try {
        val a = org.json.JSONArray(Prefs.p(c).getString(listingsKey(channel), "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }.map { Listing(it.optString("id"), it.optString("name")) }.filter { it.id.isNotBlank() }
    } catch (_: Exception) { emptyList() }

    fun setListings(c: Context, channel: String, list: List<Listing>) = Prefs.p(c).edit().putString(listingsKey(channel),
        org.json.JSONArray().apply { list.forEach { put(JSONObject().put("id", it.id).put("name", it.name)) } }.toString()).apply()

    /** Every account of [channels]: each listing, or the platform itself when it has none. */
    fun accounts(c: Context, channels: List<String>): List<Account> =
        channels.flatMap { ch -> listings(c, ch).map { Account(ch, it) }.ifEmpty { listOf(Account(ch)) } }

    /**
     * Whether [s] belongs to [a]. An order from before the platform's
     * listings were set up (no listing on it) counts towards the first one.
     */
    fun belongs(s: Sale, a: Account, firstListingId: String?): Boolean =
        s.channel == a.channel && (a.listing == null || (s.listing ?: firstListingId) == a.listing.id)

    data class Week(
        val account: Account,
        /** Midnight of its first day. */
        val start: Long,
        val orders: List<Sale>,
        val expected: Breakdown,
        val received: Received?,
        val terms: Terms,
    ) {
        val channel: String get() = account.channel
        val key: String get() = dayKey(start)
        /** Last day of the week (midnight). */
        val end: Long get() = addDays(start, 6)
        /** When the platform should pay it. */
        val due: Long get() = addDays(start, terms.payoutAfterDays)
        /** Received minus (expected + the platform's adjustments): negative means it paid less than it should. */
        val difference: Double? get() = received?.let { r2(it.amount - expected.payout - it.adjustment) }
    }

    /**
     * One account's payout weeks, newest first, from its orders (voided ones
     * included, worth nothing) and what was recorded as received.
     * [firstListingId]: the platform's first listing, which takes orders that name none.
     */
    fun weeks(account: Account, sales: List<Sale>, terms: Terms, received: Map<String, Received>, firstListingId: String? = account.listing?.id): List<Week> =
        sales.filter { belongs(it, account, firstListingId) }
            .groupBy { weekStartOf(it.time, terms) }
            .map { (start, list) ->
                val orders = list.sortedBy { it.time }
                Week(account, start, orders, forOrders(orders, terms), received[dayKey(start)], terms)
            }
            .sortedByDescending { it.start }

    /** [weeks] for an account, its terms and recorded payouts read from the device. */
    fun weeks(c: Context, account: Account): List<Week> =
        weeks(account, Sales.all(c), terms(c, account), received(c, account), listings(c, account.channel).firstOrNull()?.id)

    // ── Packing charges on platform orders ──────────────────────────────

    /**
     * One packing charge: [amount] rupees for items of [category] (blank:
     * every item), either once per order that has any ([perItem] false, ₹10
     * for waffles) or for each piece ([perItem] true, ₹6 a snack).
     */
    data class PackingRule(val category: String, val amount: Double, val perItem: Boolean)

    /** What a platform order's packing comes to, from its lines (category, quantity). The cashier can still change it. */
    fun packingFor(lines: List<Pair<String, Int>>, rules: List<PackingRule>): Double {
        var total = 0.0
        for (r in rules) {
            val mine = lines.filter { r.category.isBlank() || Menu.catKey(it.first) == Menu.catKey(r.category) }
            val qty = mine.sumOf { it.second }
            if (qty <= 0) continue
            total += if (r.perItem) r.amount * qty else r.amount
        }
        return r2(total)
    }

    private const val PACKING_KEY = "payout.packing"

    /** The outlet's packing rules, the same on every platform. */
    fun packingRules(c: Context): List<PackingRule> = try {
        val a = org.json.JSONArray(Prefs.p(c).getString(PACKING_KEY, "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }.map { PackingRule(it.optString("category"), it.optDouble("amount", 0.0), it.optBoolean("perItem")) }
    } catch (_: Exception) { emptyList() }

    fun setPackingRules(c: Context, rules: List<PackingRule>) = Prefs.p(c).edit().putString(PACKING_KEY,
        org.json.JSONArray().apply { rules.forEach { put(JSONObject().put("category", it.category).put("amount", it.amount).put("perItem", it.perItem)) } }.toString()).apply()

    // ── Storage: terms in preferences, received payouts as local records ──

    private fun termsKey(a: Account) = "payout.terms.${a.key}"

    /** An account's terms; a listing without its own starts from its platform's. */
    fun terms(c: Context, a: Account): Terms =
        (Prefs.p(c).getString(termsKey(a), null) ?: a.listing?.let { Prefs.p(c).getString(termsKey(Account(a.channel)), null) })
            ?.let { try { Terms.from(JSONObject(it)) } catch (_: Exception) { null } } ?: Terms()

    fun setTerms(c: Context, a: Account, t: Terms) = Prefs.p(c).edit().putString(termsKey(a), t.toJson().toString()).apply()

    /** Kept on this device only: Parchi Cloud has no payout records yet. */
    const val KIND = "payout"

    private fun recId(a: Account, weekKey: String) = "pay_${a.key.replace(':', '_')}_$weekKey"

    fun received(c: Context, a: Account): Map<String, Received> =
        Store.records(c, KIND).filter { it.data.optString("account", it.data.optString("channel")) == a.key }.associate { r ->
            r.data.optString("week") to Received(r.data.optDouble("amount", 0.0), r.data.optLong("on"), r.data.optString("ref"), r.data.optString("note"), r.data.optDouble("adjustment", 0.0))
        }

    /** Records (or replaces) what arrived for a week, with the expected figures at that moment for the record. */
    fun recordReceived(c: Context, week: Week, amount: Double, on: Long, ref: String, note: String, adjustment: Double = 0.0) {
        val e = week.expected
        val data = JSONObject().put("channel", week.channel).put("account", week.account.key)
            .put("listing", week.account.listing?.name ?: JSONObject.NULL).put("week", week.key)
            .put("amount", amount).put("adjustment", adjustment).put("on", on).put("ref", ref.trim().take(60)).put("note", note.trim().take(200))
            .put("expected", JSONObject().put("food", e.food).put("packing", e.packing).put("discount", e.discount)
                .put("commission", e.commission).put("fees", e.fees).put("gst", e.gst).put("tds", e.tds).put("foodGst", e.foodGst).put("payout", e.payout)
                .put("orders", week.orders.count { !it.voided }))
            .put("terms", week.terms.toJson())
        Store.saveRecord(c, Store.Rec(KIND, recId(week.account, week.key), data, updatedAt = System.currentTimeMillis(), dirty = false))
    }

    fun clearReceived(c: Context, week: Week) {
        Store.db(c).delete("records", "kind = ? AND id = ?", arrayOf(KIND, recId(week.account, week.key)))
    }

    /** One row per order, to set beside the platform's own statement. */
    fun csv(week: Week): String {
        val date = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val sb = StringBuilder("date,platform_order_no,token,status,food,packing,discount_restaurant,commission,fees,gst_on_fees,tds,food_gst_9_5,expected_payout\n")
        for (s in week.orders) {
            val b = forOrder(s, week.terms)
            sb.append(listOf(date.format(Date(s.time)), s.channelOrderId ?: "", s.label, if (s.voided) "VOID" else "OK",
                m(b.food), m(b.packing), m(b.discount), m(b.commission), m(b.fees), m(b.gst), m(b.tds), m(b.foodGst), m(b.payout)).joinToString(",")).append('\n')
        }
        val e = week.expected
        // The week's figures on its totals (as the statement has them): they may differ from the column sums by paise.
        sb.append(listOf("WEEK TOTAL", "", "", "", m(e.food), m(e.packing), m(e.discount), m(e.commission), m(e.fees), m(e.gst), m(e.tds), m(e.foodGst), m(e.payout)).joinToString(",")).append('\n')
        week.received?.let {
            if (it.adjustment != 0.0) sb.append("ADJUSTMENTS,,,,,,,,,,,,${m(it.adjustment)}\n")
            sb.append("RECEIVED,${it.ref},,,,,,,,,,,${m(it.amount)}\nDIFFERENCE,,,,,,,,,,,,${m(week.difference ?: 0.0)}\n")
        }
        return sb.toString()
    }

    private fun m(n: Double) = String.format(Locale.US, "%.2f", n)

    fun r2(n: Double): Double = Math.round(n * 100) / 100.0
}
