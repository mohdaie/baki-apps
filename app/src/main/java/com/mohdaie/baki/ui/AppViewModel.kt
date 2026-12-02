package com.mohdaie.baki.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mohdaie.baki.BakiApp
import com.mohdaie.baki.data.AppSourceEntity
import com.mohdaie.baki.data.BudgetEntity
import com.mohdaie.baki.data.CommitmentEntity
import com.mohdaie.baki.data.CommitmentPaymentEntity
import com.mohdaie.baki.data.NotifPatternEntity
import com.mohdaie.baki.data.PendingEntity
import com.mohdaie.baki.data.Period
import com.mohdaie.baki.data.Repository
import com.mohdaie.baki.data.TransactionEntity
import com.mohdaie.baki.data.TxDraft
import com.mohdaie.baki.insights.Insight
import com.mohdaie.baki.insights.InsightAction
import com.mohdaie.baki.insights.InsightEngine
import com.mohdaie.baki.insights.InsightInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.YearMonth

@OptIn(ExperimentalCoroutinesApi::class)
class AppViewModel(app: Application) : AndroidViewModel(app) {

    private val repo: Repository = (app as BakiApp).repository
    private val started = SharingStarted.WhileSubscribed(5_000)

    val currentMonth: YearMonth = YearMonth.now()

    private val _activityMonth = MutableStateFlow(currentMonth)
    val activityMonth: StateFlow<YearMonth> = _activityMonth.asStateFlow()

    /** null until loaded from the database. */
    val settings: StateFlow<Map<String, String>?> =
        repo.observeSettings().stateIn(viewModelScope, started, null)

    /** Resets whenever a new net salary is recorded. */
    val period: StateFlow<Period> =
        repo.observePeriod().stateIn(viewModelScope, SharingStarted.Eagerly, Period.of(null))

    /** Transactions since the latest net salary came in. */
    val monthTx: StateFlow<List<TransactionEntity>> =
        period.flatMapLatest { repo.observeSince(it.startMillis) }.stateIn(viewModelScope, started, emptyList())

    val activityTx: StateFlow<List<TransactionEntity>> =
        _activityMonth.flatMapLatest { repo.observeMonth(it) }.stateIn(viewModelScope, started, emptyList())

    /** Start of each of the last 4 salary periods (oldest first); the last one is the current period. */
    val periodStarts: StateFlow<List<Long>> =
        repo.observePeriodStarts().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Everything from the oldest of those periods until now, for Statistics. */
    val historyTx: StateFlow<List<TransactionEntity>> =
        periodStarts.flatMapLatest { starts ->
            if (starts.isEmpty()) flowOf(emptyList()) else repo.observeSince(starts.first())
        }.stateIn(viewModelScope, started, emptyList())

    val commitments: StateFlow<List<CommitmentEntity>> =
        repo.dao.observeCommitments().stateIn(viewModelScope, started, emptyList())

    val payments: StateFlow<List<CommitmentPaymentEntity>> =
        period.flatMapLatest { repo.dao.observePayments(it.key) }.stateIn(viewModelScope, started, emptyList())

    /** null until loaded. */
    val budgets: StateFlow<Map<String, BudgetEntity>?> =
        repo.dao.observeBudgets()
            .map { list -> list.associateBy { it.category } }
            .stateIn(viewModelScope, started, null)

    /** null until loaded. */
    val pending: StateFlow<List<PendingEntity>?> =
        repo.dao.observePending().stateIn(viewModelScope, started, null)

    /** Kinds of notification Baki stopped showing because you kept ignoring them. */
    val autoIgnored: StateFlow<List<NotifPatternEntity>> =
        repo.observeAutoIgnored().stateIn(viewModelScope, started, emptyList())

    fun stopAutoIgnore(fingerprint: String) = io { repo.stopAutoIgnore(fingerprint) }

    val sources: StateFlow<List<AppSourceEntity>> =
        repo.dao.observeSources().stateIn(viewModelScope, started, emptyList())

    /** Account names to offer in the transaction form. */
    val accounts: StateFlow<List<String>> =
        combine(sources, historyTx) { s, h ->
            (s.filter { !it.ignored }.map { it.accountName } + h.map { it.account })
                .filter { it.isNotBlank() }
                .distinct()
        }.stateIn(viewModelScope, started, emptyList())

    /** What's worth knowing about your spending right now (see InsightEngine). */
    val insights: StateFlow<List<Insight>> =
        combine(historyTx, periodStarts, period, settings) { h, starts, p, st -> InsightBase(h, starts, p, st) }
            .combine(combine(commitments, payments, monthTx) { c, pay, m -> Triple(c, pay, m) }) { base, (c, pay, m) ->
                val salary = base.settings?.get(Repository.SALARY)?.toDoubleOrNull() ?: 0.0
                val today = LocalDate.now()
                val summary = summarize(salary, c, pay, m, emptyMap(), base.period, today)
                InsightEngine.build(
                    InsightInput(
                        history = base.history,
                        periodStarts = base.starts,
                        periodEnd = base.period.endDate,
                        today = today,
                        salary = salary,
                        left = summary.left,
                        commitments = c,
                    ),
                )
            }
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, started, emptyList())

    private data class InsightBase(
        val history: List<TransactionEntity>,
        val starts: List<Long>,
        val period: Period,
        val settings: Map<String, String>?,
    )

    fun applyInsight(action: InsightAction) = io {
        when (action) {
            is InsightAction.AddCommitment -> repo.saveCommitment(
                CommitmentEntity(name = action.name, amount = action.amount, dueDay = action.dueDay, kind = "Subscription"),
            )
        }
    }

    private fun io(block: suspend () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) { block() }
    }

    fun shiftActivityMonth(delta: Long) {
        val next = _activityMonth.value.plusMonths(delta)
        if (next <= currentMonth) _activityMonth.value = next
    }

    fun setSalary(value: Double) = io { repo.setSetting(Repository.SALARY, value.toString()) }
    fun setSgdRate(value: Double) = io { if (value > 0) repo.setSetting(Repository.SGD_RATE, value.toString()) }
    fun setBudget(category: String, mode: String, value: Double) = io { repo.setBudget(category, mode, value) }

    fun setPaid(c: CommitmentEntity, paid: Boolean) = io { repo.setPaid(c.id, paid) }
    fun saveCommitment(c: CommitmentEntity) = io { repo.saveCommitment(c) }
    fun deleteCommitment(id: Long) = io { repo.deleteCommitment(id) }

    fun saveTransaction(id: Long?, draft: TxDraft, timestamp: Long) = io { repo.saveTransaction(id, draft, timestamp) }
    fun deleteTransaction(id: Long) = io { repo.deleteTransaction(id) }

    fun confirmPending(id: Long, draft: TxDraft) = io { repo.confirmPending(id, draft) }
    fun ignorePending(id: Long) = io { repo.ignorePending(id) }

    /** "This notification is my Car loan" — tick the commitment instead of adding an expense. */
    fun markPendingAsCommitment(pendingId: Long, c: CommitmentEntity) = io {
        repo.setPaid(c.id, true)
        repo.ignorePending(pendingId, learn = false)
    }

    /** "This saved payment is my Car loan" — tick the commitment; the payment stays in Activity but isn't counted twice. */
    fun linkTransactionToCommitment(txId: Long, c: CommitmentEntity) = io { repo.linkTransaction(txId, c.id) }
    fun unlinkTransaction(txId: Long) = io { repo.unlinkTransaction(txId) }

    fun setSourceAccount(pkg: String, name: String) = io { repo.setSourceAccount(pkg, name) }
    fun setSourceIgnored(pkg: String, ignored: Boolean) = io { repo.setSourceIgnored(pkg, ignored) }

    private var sampleIndex = 0
    private val samples = listOf(
        "Maybank2u" to "You have made a payment of RM12.80 to MCDONALDS JB CITY SQ.",
        "TNG eWallet" to "Payment of RM4.20 to PLUS TOLL was successful.",
        "Wise" to "You spent 18.40 SGD at FAIRPRICE XTRA with your Wise card.",
        "Maybank2u" to "You have received RM150.00 from AHMAD BIN ALI via DuitNow.",
        "MAE" to "You've paid RM50.00 to GRABPAY MALAYSIA",
        "Maybank2u" to "DuitNow Transfer of RM30.00 to SITI BINTI OMAR was successful.",
        "CIMB Clicks" to "Your credit card payment of RM1,200.00 was successful.",
    )

    /** Runs a fake bank notification through the real capture pipeline. */
    fun sendTestNotification() = io {
        val (title, body) = samples[sampleIndex % samples.size]
        sampleIndex++
        repo.handleNotification(
            pkg = Repository.TEST_PACKAGE,
            label = "Sample bank",
            title = title,
            body = body,
            postedAt = System.currentTimeMillis(),
            skipDuplicateCheck = true,
        )
    }
}
