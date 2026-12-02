package com.mohdaie.baki.insights

import com.mohdaie.baki.data.CommitmentEntity
import com.mohdaie.baki.data.TransactionEntity
import com.mohdaie.baki.model.Category
import com.mohdaie.baki.model.TxType
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

enum class Tone { WARN, INFO, GOOD }

sealed interface InsightAction {
    /** Offer to add a detected monthly payment as a commitment. */
    data class AddCommitment(val name: String, val amount: Double, val dueDay: Int) : InsightAction
}

data class Insight(
    val id: String,
    val tone: Tone,
    val title: String,
    val body: String,
    val action: InsightAction? = null,
)

data class InsightInput(
    /** Transactions covering the last few salary periods (or months). */
    val history: List<TransactionEntity>,
    /** Start of each period, oldest first; the last one is the current period. */
    val periodStarts: List<Long>,
    /** Expected day of the next salary. */
    val periodEnd: LocalDate,
    val today: LocalDate,
    /** Net salary (0 when not set). */
    val salary: Double,
    /** Left to spend this period (net salary + income − paid commitments − spending). */
    val left: Double,
    val commitments: List<CommitmentEntity>,
    val zone: ZoneId = ZoneId.systemDefault(),
)

/**
 * Looks through your transactions and points out what's worth knowing:
 * spending pace, categories above or below normal, payments that repeat monthly,
 * unusually large purchases and frequent small ones. Pure Kotlin, unit-tested.
 */
object InsightEngine {

    private val dayMonth = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)

    fun build(input: InsightInput): List<Insight> {
        if (input.periodStarts.isEmpty()) return emptyList()
        val start = input.periodStarts.last()
        val spending = input.history.filter { it.type == TxType.EXPENSE && it.commitmentId == null }
        val current = spending.filter { it.timestamp >= start }

        val out = mutableListOf<Insight>()
        pace(input, start, current)?.let(out::add)
        out += categoryShifts(input, spending, current)
        out += recurring(input, spending)
        unusual(input, spending, current)?.let(out::add)
        frequent(input, start, current)?.let(out::add)
        transfers(input, start)?.let(out::add)
        uncategorized(current)?.let(out::add)
        return out.sortedBy { it.tone.ordinal }
    }

    private fun LocalDate.label(): String = format(dayMonth)
    private fun Long.date(zone: ZoneId): LocalDate = Instant.ofEpochMilli(this).atZone(zone).toLocalDate()
    private fun rm(v: Double): String = "RM " + String.format(Locale.US, "%,.0f", v)
    private fun rm2(v: Double): String = "RM " + String.format(Locale.US, "%,.2f", v)

    private fun pace(input: InsightInput, start: Long, current: List<TransactionEntity>): Insight? {
        if (input.salary <= 0) return null
        val startDate = start.date(input.zone)
        val daysSoFar = ChronoUnit.DAYS.between(startDate, input.today).toInt() + 1
        val daysLeft = max(1, ChronoUnit.DAYS.between(input.today, input.periodEnd).toInt())
        val spent = current.sumOf { it.amount }
        if (input.left <= 0) {
            return Insight(
                "pace",
                Tone.WARN,
                "Over budget by ${rm(-input.left)}",
                "You've spent more than this salary covers, with $daysLeft days to payday.",
            )
        }
        if (daysSoFar < 3 || spent <= 0) return null
        val perDay = spent / daysSoFar
        val needed = perDay * daysLeft
        val safePerDay = input.left / daysLeft
        return if (needed > input.left) {
            val runsOut = input.today.plusDays((input.left / perDay).toLong())
            val early = ChronoUnit.DAYS.between(runsOut, input.periodEnd)
            Insight(
                "pace",
                Tone.WARN,
                "At this pace money runs out around ${runsOut.label()}",
                "That's $early days before payday. You're spending ${rm(perDay)} a day; " +
                    "keep it to ${rm(safePerDay)} a day to make it.",
            )
        } else {
            Insight(
                "pace",
                Tone.GOOD,
                "On track to have ${rm(input.left - needed)} left at payday",
                "At your usual ${rm(perDay)} a day. You could spend up to ${rm(safePerDay)} a day and still make it.",
            )
        }
    }

    /** Compares each category with the same number of days into earlier periods. */
    private fun categoryShifts(
        input: InsightInput,
        spending: List<TransactionEntity>,
        current: List<TransactionEntity>,
    ): List<Insight> {
        val starts = input.periodStarts
        if (starts.size < 2) return emptyList()
        val startDate = starts.last().date(input.zone)
        val daysIn = ChronoUnit.DAYS.between(startDate, input.today).toInt() + 1
        if (daysIn < 3) return emptyList()

        val past = (0 until starts.size - 1).map { i ->
            val from = starts[i]
            val cutoff = from.date(input.zone).plusDays(daysIn.toLong())
            val end = starts[i + 1].date(input.zone)
            val to = minOf(cutoff, end)
            spending.filter { it.timestamp >= from && it.timestamp.date(input.zone) < to }
        }.filter { it.isNotEmpty() }
        if (past.isEmpty()) return emptyList()

        val results = mutableListOf<Pair<Double, Insight>>()
        for (c in Category.entries) {
            val now = current.filter { it.category == c.id }.sumOf { it.amount }
            val usual = past.map { list -> list.filter { it.category == c.id }.sumOf { it.amount } }.average()
            val diff = now - usual
            if (abs(diff) < 50) continue
            if (usual > 0 && diff > 0 && now >= usual * 1.3) {
                results += diff to Insight(
                    "cat-up-${c.id}",
                    Tone.WARN,
                    "${c.label} is ${rm(diff)} above usual",
                    "${rm(now)} so far vs ${rm(usual)} by this point in your last ${past.size} " +
                        "period${if (past.size == 1) "" else "s"}.",
                )
            } else if (usual > 0 && diff < 0 && now <= usual * 0.7) {
                results += -diff to Insight(
                    "cat-down-${c.id}",
                    Tone.GOOD,
                    "${c.label} is ${rm(-diff)} below usual",
                    "${rm(now)} so far vs ${rm(usual)} by this point usually. Nice.",
                )
            }
        }
        return results.sortedByDescending { it.first }.take(2).map { it.second }
    }

    /** Same merchant, similar amount, about a month apart, at least twice: probably a subscription or bill. */
    private fun recurring(input: InsightInput, spending: List<TransactionEntity>): List<Insight> {
        val found = mutableListOf<Pair<Double, Insight>>()
        val byMerchant = spending.groupBy { key(it.merchant) }.filterKeys { it.isNotEmpty() && it != "UNKNOWNMERCHANT" }
        for ((_, txs) in byMerchant) {
            if (txs.size < 2) continue
            val sorted = txs.sortedBy { it.timestamp }
            val median = median(sorted.map { it.amount })
            val similar = sorted.filter { abs(it.amount - median) <= max(1.0, median * 0.1) }
            if (similar.size < 2) continue
            val dates = similar.map { it.timestamp.date(input.zone) }
            val gaps = dates.zipWithNext { a, b -> ChronoUnit.DAYS.between(a, b) }
            // Several payments in a month means it's a habit, not a subscription.
            if (gaps.any { it < 20 }) continue
            val avgGap = gaps.average()
            if (avgGap !in 25.0..35.0) continue
            val name = similar.last().merchant
            if (matchesCommitment(name, median, input.commitments)) continue
            val dueDay = dates.last().dayOfMonth
            found += median to Insight(
                "recurring-${key(name)}",
                Tone.INFO,
                "$name looks like a monthly payment",
                "${rm2(median)} around the ${ordinal(dueDay)}, ${similar.size} times so far. " +
                    "Add it to Commitments so Home sets it aside each month.",
                InsightAction.AddCommitment(name, median, dueDay),
            )
        }
        return found.sortedByDescending { it.first }.take(2).map { it.second }
    }

    private fun matchesCommitment(name: String, amount: Double, commitments: List<CommitmentEntity>): Boolean {
        val k = key(name)
        return commitments.any { c ->
            val ck = key(c.name)
            (ck.isNotEmpty() && (k.contains(ck) || ck.contains(k))) || abs(c.amount - amount) < 0.01
        }
    }

    /** A purchase far above what you normally spend in that category. */
    private fun unusual(
        input: InsightInput,
        spending: List<TransactionEntity>,
        current: List<TransactionEntity>,
    ): Insight? {
        var best: Pair<Double, Insight>? = null
        for (tx in current) {
            if (tx.amount < 100) continue
            val others = spending.filter { it.id != tx.id && it.category == tx.category }.map { it.amount }
            if (others.size < 4) continue
            val typical = median(others)
            if (typical <= 0) continue
            val ratio = tx.amount / typical
            if (ratio < 3) continue
            val label = Category.of(tx.category)?.label ?: "uncategorised"
            val insight = Insight(
                "unusual-${tx.id}",
                Tone.INFO,
                "Bigger than usual: ${rm2(tx.amount)} at ${tx.merchant}",
                "About ${ratio.roundToInt()}× your typical $label payment of ${rm2(typical)} " +
                    "(${tx.timestamp.date(input.zone).label()}). Worth a check if you don't recognise it.",
            )
            if (best == null || ratio > best.first) best = ratio to insight
        }
        return best?.second
    }

    /** Small payments that add up: the same place five or more times this period. */
    private fun frequent(input: InsightInput, start: Long, current: List<TransactionEntity>): Insight? {
        val top = current.groupBy { key(it.merchant) }
            .filterKeys { it.isNotEmpty() && it != "UNKNOWNMERCHANT" }
            .values
            .filter { it.size >= 5 }
            .maxByOrNull { list -> list.sumOf { it.amount } } ?: return null
        val total = top.sumOf { it.amount }
        val days = max(1, ChronoUnit.DAYS.between(start.date(input.zone), input.today).toInt() + 1)
        val monthly = total / days * 30
        return Insight(
            "frequent-${key(top.first().merchant)}",
            Tone.INFO,
            "${top.first().merchant}: ${top.size} times since payday",
            "${rm2(total)} in total, about ${rm2(total / top.size)} each. " +
                "At this rate that's roughly ${rm(monthly)} a month.",
        )
    }

    private fun transfers(input: InsightInput, start: Long): Insight? {
        val moved = input.history.filter { it.type == TxType.TRANSFER && it.timestamp >= start }
        if (moved.isEmpty()) return null
        return Insight(
            "transfers",
            Tone.INFO,
            "${rm(moved.sumOf { it.amount })} moved, not spent",
            "${moved.size} top-up${if (moved.size == 1) "" else "s"}, transfers and savings since payday are kept out of " +
                "your spending, so nothing is counted twice.",
        )
    }

    private fun uncategorized(current: List<TransactionEntity>): Insight? {
        val list = current.filter { Category.of(it.category) == null }
        if (list.isEmpty()) return null
        return Insight(
            "uncategorized",
            Tone.INFO,
            "${list.size} expense${if (list.size == 1) " has" else "s have"} no category",
            "${rm2(list.sumOf { it.amount })} isn't in any budget yet. Tap them in Activity to pick one; " +
                "Baki remembers the merchant next time.",
        )
    }

    private fun key(s: String): String = s.uppercase(Locale.ROOT).replace(Regex("[^A-Z0-9]"), "")

    private fun median(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val s = values.sorted()
        val mid = s.size / 2
        return if (s.size % 2 == 1) s[mid] else (s[mid - 1] + s[mid]) / 2
    }

    private fun ordinal(d: Int): String = d.toString() + when {
        d in 11..13 -> "th"
        d % 10 == 1 -> "st"
        d % 10 == 2 -> "nd"
        d % 10 == 3 -> "rd"
        else -> "th"
    }
}
