package com.mohdaie.baki.data

import android.content.Context
import com.mohdaie.baki.BakiApp
import com.mohdaie.baki.model.SALARY_TAG
import com.mohdaie.baki.model.TxType
import com.mohdaie.baki.parser.NotificationParser
import com.mohdaie.baki.parser.TxKind
import com.mohdaie.baki.service.Notifier
import com.mohdaie.baki.util.startMillis
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.YearMonth
import java.util.Locale

/** What the user confirmed or typed in the transaction form. */
data class TxDraft(
    val amount: Double,
    val type: String,
    val category: String?,
    val merchant: String,
    val account: String,
)

class Repository(private val context: Context, db: AppDatabase) {

    val dao: BakiDao = db.dao()

    fun observeMonth(month: YearMonth): Flow<List<TransactionEntity>> =
        dao.observeTransactions(month.startMillis(), month.plusMonths(1).startMillis())

    fun observePeriod(): Flow<Period> = dao.observeLatestSalaryTime().map { Period.of(it) }

    suspend fun currentPeriod(): Period = Period.of(dao.latestSalaryTime())

    /** Starts of the last 4 budget periods, oldest first: one per salary, or calendar months until there is a salary. */
    fun observePeriodStarts(): Flow<List<Long>> = dao.observeRecentSalaryTimes().map { times ->
        if (times.isEmpty()) {
            val month = YearMonth.now()
            (3 downTo 0).map { month.minusMonths(it.toLong()).startMillis() }
        } else {
            times.sorted()
        }
    }

    fun observeSince(startMillis: Long): Flow<List<TransactionEntity>> =
        dao.observeTransactions(startMillis, Long.MAX_VALUE)

    fun observeRange(from: YearMonth, toExclusive: YearMonth): Flow<List<TransactionEntity>> =
        dao.observeTransactions(from.startMillis(), toExclusive.startMillis())

    fun observeSettings(): Flow<Map<String, String>> =
        dao.observeSettings().map { list -> list.associate { it.name to it.value } }

    suspend fun setSetting(name: String, value: String) = dao.upsertSetting(SettingEntity(name, value))

    suspend fun sgdRate(): Double =
        dao.getSetting(SGD_RATE)?.toDoubleOrNull()?.takeIf { it > 0 } ?: DEFAULT_SGD_RATE

    /**
     * Called for every notification posted on the phone.
     * Returns the id of the new pending transaction, or null if it wasn't a money notification.
     */
    suspend fun handleNotification(
        pkg: String,
        label: String,
        title: String,
        body: String,
        postedAt: Long,
        skipDuplicateCheck: Boolean = false,
    ): Long? {
        val existing = dao.getSource(pkg)
        if (existing?.ignored == true) return null

        val parsed = NotificationParser.parse(title, body, sgdRate()) ?: return null

        // Chat apps can contain "I paid RM20" — ignore them unless the user turns them on.
        if (existing == null && pkg in DEFAULT_IGNORED) {
            dao.upsertSource(AppSourceEntity(pkg, label, label, ignored = true, lastSeen = postedAt))
            return null
        }

        // You ignored this exact kind of notification before and never saved one: skip it quietly.
        val fingerprint = NotificationParser.fingerprint(pkg, title, body)
        val pattern = dao.getPattern(fingerprint)
        if (pattern?.autoIgnore == true) {
            dao.upsertPattern(pattern.copy(skippedCount = pattern.skippedCount + 1, lastSeen = postedAt))
            return null
        }

        // The same spend often triggers two notifications (bank + wallet, or an update).
        if (!skipDuplicateCheck) {
            val since = postedAt - DUPLICATE_WINDOW_MS
            if (dao.countRecentPending(parsed.amountRm, since) > 0) return null
            if (dao.countRecentNotificationTx(parsed.amountRm, since) > 0) return null
        }

        val account = existing?.accountName ?: label
        dao.upsertSource(
            AppSourceEntity(pkg, existing?.label ?: label, account, ignored = false, lastSeen = postedAt),
        )

        // What you chose last time for this merchant (in the same direction) beats the wording.
        val learnedType = dao.typeFor(typeKey(parsed.type, parsed.merchant))
        val type = learnedType ?: parsed.type
        var reason = if (learnedType != null && learnedType != parsed.type && type == learnedType) {
            "You marked ${parsed.merchant} as ${typeLabel(type)} before"
        } else {
            parsed.reason
        }

        val learned = dao.ruleFor(merchantKey(parsed.merchant))
        // Expenses: learned or guessed category. Income: pre-tick "net salary" if you ticked it last time
        // or the notification says it's a salary.
        val category = when (type) {
            TxType.EXPENSE -> learned?.takeIf { it != SALARY_TAG } ?: parsed.categoryId
            TxType.INCOME -> learned?.takeIf { it == SALARY_TAG } ?: SALARY_TAG.takeIf { parsed.kind == TxKind.SALARY }
            else -> null
        }
        if (type == TxType.EXPENSE && learned != null && learned != parsed.categoryId && reason == parsed.reason) {
            reason = "$reason · category remembered from last time"
        }
        if (!parsed.confident && learnedType == null) reason = "$reason · not sure, please check"

        val pending = PendingEntity(
            packageName = pkg,
            appLabel = label,
            rawText = listOf(title, body).filter { it.isNotBlank() }.joinToString("\n"),
            amount = parsed.amountRm,
            fxText = parsed.fxText,
            merchant = parsed.merchant,
            type = type,
            category = category,
            account = account,
            postedAt = postedAt,
            reason = reason,
            fingerprint = fingerprint,
            parsedType = parsed.type,
        )
        val id = dao.insertPending(pending)
        val saved = pending.copy(id = id)

        // If Baki is already open, its own popup sheet shows it.
        // Otherwise: heads-up notification + (if allowed) a popup over the current app.
        if ((context as? BakiApp)?.mainVisible != true) {
            Notifier.showPending(context, saved)
            Notifier.tryOpenPopup(context, id)
        }
        return id
    }

    suspend fun confirmPending(id: Long, draft: TxDraft? = null) {
        val p = dao.getPending(id) ?: return
        val d = draft ?: TxDraft(p.amount, p.type, p.category, p.merchant, p.account)
        val category = storedCategory(d)
        dao.insertTransaction(
            TransactionEntity(
                amount = d.amount,
                type = d.type,
                category = category,
                merchant = d.merchant,
                account = d.account,
                timestamp = p.postedAt,
                fxText = p.fxText,
                source = "notif:${p.packageName}",
                rawText = p.rawText,
            ),
        )
        if (category != null) {
            learn(p.merchant, category)
            learn(d.merchant, category)
        }
        if (category == SALARY_TAG) setSetting(SALARY, d.amount.toString())
        // Remember expense / income / transfer for this merchant, keyed by which way the money moved.
        val readAs = p.parsedType ?: p.type
        learnType(readAs, p.merchant, d.type)
        if (d.merchant != p.merchant) learnType(readAs, d.merchant, d.type)
        recordDecision(p, saved = true)
        dao.deletePending(id)
        Notifier.cancel(context, id)
    }

    /**
     * Dismiss a captured notification. When [learn] is true (the user tapped Ignore) Baki counts it,
     * and after [AUTO_IGNORE_AFTER] ignores of the same kind of notification, stops showing it.
     */
    suspend fun ignorePending(id: Long, learn: Boolean = true) {
        val p = dao.getPending(id)
        if (p != null && learn) recordDecision(p, saved = false)
        dao.deletePending(id)
        Notifier.cancel(context, id)
    }

    private suspend fun recordDecision(p: PendingEntity, saved: Boolean) {
        val fp = p.fingerprint ?: return
        val old = dao.getPattern(fp) ?: NotifPatternEntity(fp, p.packageName, p.rawText)
        val ignored = old.ignoredCount + if (saved) 0 else 1
        val savedCount = old.savedCount + if (saved) 1 else 0
        dao.upsertPattern(
            old.copy(
                sample = p.rawText,
                ignoredCount = ignored,
                savedCount = savedCount,
                autoIgnore = savedCount == 0 && ignored >= AUTO_IGNORE_AFTER,
                lastSeen = p.postedAt,
            ),
        )
    }

    fun observeAutoIgnored(): Flow<List<NotifPatternEntity>> = dao.observeAutoIgnored()

    /** "Show these again": forget the ignores so it needs another [AUTO_IGNORE_AFTER] to come back. */
    suspend fun stopAutoIgnore(fingerprint: String) {
        val p = dao.getPattern(fingerprint) ?: return
        dao.upsertPattern(p.copy(autoIgnore = false, ignoredCount = 0, skippedCount = 0))
    }

    private suspend fun learnType(readAs: String, merchant: String, type: String) {
        if (merchant.isBlank() || merchant == NotificationParser.UNKNOWN_MERCHANT) return
        dao.upsertMerchantType(MerchantTypeEntity(typeKey(readAs, merchant), type))
    }

    suspend fun saveTransaction(id: Long?, d: TxDraft, timestamp: Long) {
        val category = storedCategory(d)
        if (id == null) {
            dao.insertTransaction(
                TransactionEntity(
                    amount = d.amount,
                    type = d.type,
                    category = category,
                    merchant = d.merchant,
                    account = d.account,
                    timestamp = timestamp,
                    source = "manual",
                ),
            )
        } else {
            val old = dao.getTransaction(id) ?: return
            dao.updateTransaction(
                old.copy(amount = d.amount, type = d.type, category = category, merchant = d.merchant, account = d.account),
            )
        }
        if (category != null) learn(d.merchant, category)
        if (category == SALARY_TAG) setSetting(SALARY, d.amount.toString())
    }

    /** Expenses keep their category; income keeps only the "net salary" mark; transfers keep nothing. */
    private fun storedCategory(d: TxDraft): String? = when (d.type) {
        TxType.EXPENSE -> d.category?.takeIf { it != SALARY_TAG }
        TxType.INCOME -> d.category?.takeIf { it == SALARY_TAG }
        else -> null
    }

    suspend fun deleteTransaction(id: Long) = dao.deleteTransaction(id)

    suspend fun saveCommitment(c: CommitmentEntity) {
        dao.upsertCommitment(c)
    }

    suspend fun deleteCommitment(id: Long) {
        dao.deletePaymentsFor(id)
        dao.deleteCommitment(id)
    }

    suspend fun setPaid(commitmentId: Long, paid: Boolean) {
        val key = currentPeriod().key
        if (paid) {
            dao.insertPayment(CommitmentPaymentEntity(commitmentId, key, System.currentTimeMillis()))
        } else {
            dao.deletePayment(commitmentId, key)
        }
    }

    /** Keep the payment in Activity but tie it to a commitment: ticks it paid and stops it counting as spending twice. */
    suspend fun linkTransaction(txId: Long, commitmentId: Long) {
        val tx = dao.getTransaction(txId) ?: return
        dao.updateTransaction(tx.copy(commitmentId = commitmentId))
        setPaid(commitmentId, true)
    }

    suspend fun unlinkTransaction(txId: Long) {
        val tx = dao.getTransaction(txId) ?: return
        dao.updateTransaction(tx.copy(commitmentId = null))
    }

    suspend fun setBudget(category: String, mode: String, value: Double) =
        dao.upsertBudget(BudgetEntity(category, mode, value))

    suspend fun setSourceAccount(pkg: String, name: String) {
        val s = dao.getSource(pkg) ?: return
        dao.upsertSource(s.copy(accountName = name))
    }

    suspend fun setSourceIgnored(pkg: String, ignored: Boolean) {
        val s = dao.getSource(pkg) ?: return
        dao.upsertSource(s.copy(ignored = ignored))
    }

    private suspend fun learn(merchant: String, category: String) {
        if (merchant.isBlank() || merchant == NotificationParser.UNKNOWN_MERCHANT) return
        dao.upsertRule(MerchantRuleEntity(merchantKey(merchant), category))
    }

    companion object {
        const val SALARY = "salary"
        const val SGD_RATE = "sgd_rate"
        const val DEFAULT_SGD_RATE = 3.19
        const val DUPLICATE_WINDOW_MS = 3 * 60 * 1000L
        const val AUTO_IGNORE_AFTER = 2
        const val TEST_PACKAGE = "com.mohdaie.baki.sample"

        val DEFAULT_IGNORED = setOf(
            "com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "org.thunderdog.challegram",
            "com.facebook.orca", "com.facebook.katana", "com.instagram.android", "com.discord",
            "jp.naver.line.android", "com.tencent.mm", "com.twitter.android", "com.zhiliaoapp.musically",
            "com.ss.android.ugc.trill", "com.google.android.gm", "com.microsoft.teams", "com.Slack",
            "com.reddit.frontpage", "com.google.android.youtube", "com.google.android.apps.messaging",
        )

        fun merchantKey(merchant: String): String =
            merchant.uppercase(Locale.ROOT).replace(Regex("[^A-Z0-9]"), "")

        /**
         * Learned types are keyed by how the wording was read ("in" for income, "out" otherwise),
         * so receiving from and sending to the same person are remembered separately.
         */
        fun typeKey(readAs: String, merchant: String): String =
            (if (readAs == TxType.INCOME) "in:" else "out:") + merchantKey(merchant)

        fun typeLabel(type: String): String = when (type) {
            TxType.INCOME -> "Income"
            TxType.TRANSFER -> "Transfer"
            else -> "Expense"
        }
    }
}
