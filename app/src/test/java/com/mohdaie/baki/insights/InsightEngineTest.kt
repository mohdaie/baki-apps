package com.mohdaie.baki.insights

import com.mohdaie.baki.data.CommitmentEntity
import com.mohdaie.baki.data.TransactionEntity
import com.mohdaie.baki.model.TxType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class InsightEngineTest {

    private val zone = ZoneOffset.UTC
    private var nextId = 1L

    private fun at(date: LocalDate): Long = date.atTime(12, 0).toInstant(zone).toEpochMilli()
    private fun start(date: LocalDate): Long = date.atStartOfDay(zone).toInstant().toEpochMilli()

    private fun tx(
        date: LocalDate,
        amount: Double,
        merchant: String,
        category: String? = "food",
        type: String = TxType.EXPENSE,
    ) = TransactionEntity(
        id = nextId++,
        amount = amount,
        type = type,
        category = category,
        merchant = merchant,
        account = "Maybank",
        timestamp = at(date),
    )

    private val today = LocalDate.of(2026, 11, 10)
    private val starts = listOf(
        LocalDate.of(2026, 8, 25),
        LocalDate.of(2026, 9, 25),
        LocalDate.of(2026, 10, 25),
    ).map { start(it) }

    private fun build(
        history: List<TransactionEntity>,
        salary: Double = 4000.0,
        left: Double = 2000.0,
        commitments: List<CommitmentEntity> = emptyList(),
    ) = InsightEngine.build(
        InsightInput(
            history = history,
            periodStarts = starts,
            periodEnd = LocalDate.of(2026, 11, 25),
            today = today,
            salary = salary,
            left = left,
            commitments = commitments,
            zone = zone,
        ),
    )

    @Test fun warnsWhenMoneyRunsOutBeforePayday() {
        // RM 1,700 over 17 days = RM 100/day, 15 days left needs RM 1,500 but only RM 600 left.
        val history = listOf(tx(LocalDate.of(2026, 10, 26), 1700.0, "Ikea", "shopping"))
        val pace = build(history, left = 600.0).first { it.id == "pace" }
        assertEquals(Tone.WARN, pace.tone)
        assertTrue(pace.title.contains("runs out"))
    }

    @Test fun onTrackIsGood() {
        val history = listOf(tx(LocalDate.of(2026, 10, 26), 170.0, "Zus Coffee"))
        val pace = build(history, left = 3000.0).first { it.id == "pace" }
        assertEquals(Tone.GOOD, pace.tone)
    }

    @Test fun noPaceWithoutSalary() {
        val history = listOf(tx(LocalDate.of(2026, 10, 26), 170.0, "Zus Coffee"))
        assertNull(build(history, salary = 0.0).firstOrNull { it.id == "pace" })
    }

    @Test fun detectsMonthlySubscription() {
        val history = listOf(
            tx(LocalDate.of(2026, 9, 12), 54.90, "Netflix", "entertainment"),
            tx(LocalDate.of(2026, 10, 12), 54.90, "Netflix", "entertainment"),
            tx(LocalDate.of(2026, 11, 12).minusDays(5), 54.90, "Netflix", "entertainment"),
        )
        val insight = build(history).firstOrNull { it.id.startsWith("recurring-") }
        assertNotNull(insight)
        val action = insight!!.action as InsightAction.AddCommitment
        assertEquals("Netflix", action.name)
        assertEquals(54.90, action.amount, 0.001)
    }

    @Test fun subscriptionAlreadyACommitmentIsNotSuggested() {
        val history = listOf(
            tx(LocalDate.of(2026, 9, 12), 54.90, "Netflix", "entertainment"),
            tx(LocalDate.of(2026, 10, 12), 54.90, "Netflix", "entertainment"),
        )
        val commitments = listOf(CommitmentEntity(1, "Netflix", 54.90, 12, "Subscription"))
        assertFalse(build(history, commitments = commitments).any { it.id.startsWith("recurring-") })
    }

    @Test fun weeklyHabitIsNotASubscription() {
        val history = (0 until 8).map { tx(LocalDate.of(2026, 9, 1).plusDays(it * 7L), 12.0, "Zus Coffee") }
        assertFalse(build(history).any { it.id.startsWith("recurring-") })
    }

    @Test fun flagsCategoryAboveUsual() {
        val history = listOf(
            // Previous periods: about RM 100 of food in the first 16 days.
            tx(LocalDate.of(2026, 8, 28), 100.0, "Kfc"),
            tx(LocalDate.of(2026, 9, 28), 100.0, "Kfc"),
            // This period: RM 400.
            tx(LocalDate.of(2026, 10, 28), 400.0, "Kfc"),
        )
        val up = build(history).firstOrNull { it.id == "cat-up-food" }
        assertNotNull(up)
        assertEquals(Tone.WARN, up!!.tone)
    }

    @Test fun flagsUnusuallyLargePurchase() {
        val history = listOf(
            tx(LocalDate.of(2026, 9, 1), 40.0, "Shopee", "shopping"),
            tx(LocalDate.of(2026, 9, 10), 35.0, "Lazada", "shopping"),
            tx(LocalDate.of(2026, 9, 20), 50.0, "Mr Diy", "shopping"),
            tx(LocalDate.of(2026, 10, 5), 45.0, "Shopee", "shopping"),
            tx(LocalDate.of(2026, 11, 1), 900.0, "Apple Store", "shopping"),
        )
        val unusual = build(history).firstOrNull { it.id.startsWith("unusual-") }
        assertNotNull(unusual)
        assertTrue(unusual!!.title.contains("Apple Store"))
    }

    @Test fun spotsFrequentSmallSpends() {
        val history = (0 until 6).map { tx(LocalDate.of(2026, 10, 27).plusDays(it.toLong()), 13.0, "Zus Coffee") }
        val frequent = build(history).firstOrNull { it.id.startsWith("frequent-") }
        assertNotNull(frequent)
        assertTrue(frequent!!.title.contains("6 times"))
    }

    @Test fun transfersAreReportedAsNotSpent() {
        val history = listOf(tx(LocalDate.of(2026, 10, 30), 200.0, "Grabpay", null, TxType.TRANSFER))
        val transfers = build(history).firstOrNull { it.id == "transfers" }
        assertNotNull(transfers)
        assertFalse(build(history).any { it.id == "uncategorized" })
    }

    @Test fun warningsComeFirst() {
        val history = listOf(
            tx(LocalDate.of(2026, 10, 26), 1700.0, "Ikea", null),
        )
        val list = build(history, left = 600.0)
        assertEquals(Tone.WARN, list.first().tone)
    }
}
