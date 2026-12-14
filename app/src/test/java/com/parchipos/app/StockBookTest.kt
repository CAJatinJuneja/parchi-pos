package com.parchipos.app

import java.util.Calendar
import org.junit.Assert.*
import org.junit.Test

class StockBookTest {
    private fun assertEquals(e: Double, a: Double?) = org.junit.Assert.assertEquals(e, a ?: Double.NaN, 1e-9)

    private fun t(y: Int, m: Int, d: Int, h: Int = 12) = Calendar.getInstance().apply { clear(); set(y, m - 1, d, h, 0) }.timeInMillis

    @Test fun adhoc() {
        val reg = listOf("Ramesh Dairy", "Metro")
        assertEquals(emptyList<String>(), StockBook.adhocReasons(500.0, " ramesh  dairy", reg, 1000.0))
        assertEquals(listOf("Supplier not on your regular list"), StockBook.adhocReasons(500.0, "Corner shop", reg, 1000.0))
        assertEquals(listOf("No supplier entered", "Over the ₹1,000 limit"), StockBook.adhocReasons(1500.0, "", reg, 1000.0))
        assertEquals(emptyList<String>(), StockBook.adhocReasons(1500.0, "", emptyList(), 0.0))
        assertEquals(emptyList<String>(), StockBook.adhocReasons(1000.0, "x", emptyList(), 1000.0))
    }

    @Test fun dayBook() {
        val e = listOf(
            StockEntry(StockBook.CLOSING, t(2026, 12, 10, 22), "Milk", "L", 4.0, 60.0),
            StockEntry(StockBook.PURCHASE, t(2026, 12, 11, 9), "milk", "L", 10.0, 62.0, supplier = "Ramesh"),
            StockEntry(StockBook.WASTE, t(2026, 12, 11, 15), "Milk ", "L", 1.0, 62.0),
            StockEntry(StockBook.CLOSING, t(2026, 12, 11, 22), "Milk", "L", 7.0),
            StockEntry(StockBook.CLOSING, t(2026, 12, 11, 23), "Milk", "L", 6.0), // recount wins
            StockEntry(StockBook.PURCHASE, t(2026, 12, 11, 10), "Cones", "pcs", 100.0, 2.0, voided = true),
            StockEntry(StockBook.PURCHASE, t(2026, 12, 11, 11), "Cones", "pcs", 50.0, 2.0, approval = StockBook.REJECTED),
            StockEntry(StockBook.PURCHASE, t(2026, 12, 11, 11), "Syrup", "bottle", 2.0, 300.0, approval = StockBook.PENDING),
        )
        val b = StockBook.dayBook(e, "20261211")
        val milk = b.single { it.item == "Milk" }
        assertEquals(4.0, milk.opening); assertEquals(10.0, milk.bought); assertEquals(1.0, milk.wasted)
        assertEquals(6.0, milk.closing); assertEquals(7.0, milk.used); assertEquals(62.0, milk.rate)
        assertEquals(434.0, milk.usedValue); assertEquals(62.0, milk.wasteValue)
        assertEquals(13.0, StockBook.expected(milk))
        assertNull("voided and rejected purchases don't count", b.find { it.item == "Cones" })
        val syrup = b.single { it.item == "Syrup" }
        assertEquals(2.0, syrup.bought); assertNull(syrup.opening); assertNull(syrup.used)

        // Next day: opening carries from the last count, item listed with no entries.
        val next = StockBook.dayBook(e, "20261212").single()
        assertEquals(6.0, next.opening); assertNull(next.closing); assertEquals(6.0, StockBook.expected(next))

        // Counting more than expected shows as negative use.
        val more = StockBook.dayBook(e + StockEntry(StockBook.CLOSING, t(2026, 12, 12, 22), "Milk", "L", 9.0), "20261212").single()
        assertEquals(-3.0, more.used)
    }

    @Test fun csv() {
        val e = StockEntry(StockBook.PURCHASE, t(2026, 12, 11, 9), "Milk, full cream", "L", 2.5, 60.0, supplier = "Ramesh", payment = "CASH")
        val csv = StockBook.toCsv(listOf(e))
        assertTrue(csv, csv.lines()[1].startsWith("2026-12-11,09:00,PURCHASE,\"Milk, full cream\",2.5,L,60.00,150.00,Ramesh,CASH"))
        val day = StockBook.dayBookCsv(StockBook.dayBook(listOf(e), "20261211"), "20261211")
        assertEquals("2026-12-11,\"Milk, full cream\",L,,2.5,0,0,,,,60.00,0.00,,no", day.lines()[1])
        assertEquals("₹1,000", StockBook.rupees(1000.0)); assertEquals("₹12.50", StockBook.rupees(12.5))
        assertEquals("0.25", StockBook.qty(0.25)); assertEquals("3", StockBook.qty(3.0))
    }

    @Test fun statement() {
        val e = listOf(
            StockEntry(StockBook.CLOSING, t(2026, 12, 13, 22), "Mango tub", "kg", 4.0, 300.0),
            StockEntry(StockBook.PURCHASE, t(2026, 12, 14, 10), "Mango tub", "kg", 5.0, 300.0),
            StockEntry(StockBook.WASTE, t(2026, 12, 14, 15), "Mango tub", "kg", 0.5, 300.0),
            StockEntry(StockBook.CLOSING, t(2026, 12, 14, 22), "Mango tub", "kg", 5.2, 300.0),
            StockEntry(StockBook.CLOSING, t(2026, 12, 13, 22), "Coke", "bottle", 24.0, 30.0),
            StockEntry(StockBook.CLOSING, t(2026, 12, 14, 22), "Coke", "bottle", 18.0, 30.0),
        )
        val links = listOf(SaleLink("Mango cup", "Mango tub", 0.1), SaleLink("Mango cup (Large)", "Mango tub", 0.2))
        val keys = e.map { it.key }.toSet()
        // 20 small (plain name covers the size), 3 large (own link), 6 Coke by name, 1 unknown.
        val sold = StockBook.salesUse(listOf("Mango cup (Small)" to 20.0, "Mango cup (Large)" to 3.0, "coke" to 6.0, "Momos" to 2.0), links, keys)
        assertEquals(2.6, sold["mango tub"]!!, 1e-9)
        assertEquals(6.0, sold["coke"]!!, 1e-9)
        assertEquals(setOf("mango tub", "coke"), StockBook.linkedKeys(links, listOf("Coke", "Momos"), keys))

        val b = StockBook.dayBook(e, "20261214", sold, setOf("mango tub", "coke")).associateBy { it.item }
        val m = b.getValue("Mango tub")
        // 4 + 5 − 2.6 − 0.5 = 5.9 calculated, 5.2 counted: 0.7 kg short, ₹210, apart from the 0.5 wasted.
        assertEquals(5.9, m.calculated!!, 1e-9); assertEquals(-0.7, m.difference!!, 1e-9); assertEquals(-210.0, m.differenceValue!!, 1e-6)
        assertEquals(150.0, m.wasteValue, 1e-9)
        assertEquals(0.0, b.getValue("Coke").difference)
        val unlinked = StockBook.dayBook(e, "20261214").first { it.item == "Mango tub" }
        assertFalse(unlinked.linked); assertEquals(8.5, unlinked.calculated!!, 1e-9)
        val csv = StockBook.dayBookCsv(listOf(m), "20261214").lines()[1]
        assertEquals("2026-12-14,Mango tub,kg,4,5,2.6,0.5,5.9,5.2,-0.7,300.00,150.00,-210.00,yes", csv)
    }
}
