package com.mohdaie.baki.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** A saved transaction shown in Activity. Amount is always in RM. */
@Entity(tableName = "transactions", indices = [Index("timestamp")])
data class TransactionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val amount: Double,
    val type: String,
    val category: String?,
    val merchant: String,
    val account: String,
    val timestamp: Long,
    val fxText: String? = null,
    /** "manual" or "notif:<package name>" */
    val source: String = "manual",
    val rawText: String? = null,
    /** Set when this payment is one of the monthly commitments; it then isn't counted as spending again. */
    val commitmentId: Long? = null,
)

/** A captured notification waiting for you to confirm it in the popup. */
@Entity(tableName = "pending")
data class PendingEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val packageName: String,
    val appLabel: String,
    val rawText: String,
    val amount: Double,
    val fxText: String?,
    val merchant: String,
    val type: String,
    val category: String?,
    val account: String,
    val postedAt: Long,
    /** Why Baki classified it this way, e.g. "Wallet top-up — counted when you spend from the wallet". */
    val reason: String? = null,
    /** Same wording from the same app → same fingerprint (see NotificationParser.fingerprint). */
    val fingerprint: String? = null,
    /** The type read from the wording, before anything learned was applied. */
    val parsedType: String? = null,
)

/** A monthly commitment (loan, rent, subscription...). */
@Entity(tableName = "commitments")
data class CommitmentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val amount: Double,
    val dueDay: Int,
    val kind: String,
)

/** "This commitment is paid for this month" — one row per commitment per month. */
@Entity(tableName = "commitment_payments", primaryKeys = ["commitmentId", "yearMonth"])
data class CommitmentPaymentEntity(
    val commitmentId: Long,
    /** e.g. "2026-10" */
    val yearMonth: String,
    val paidAt: Long,
)

/** Budget for one category: a fixed RM amount or a % of what's left after commitments. */
@Entity(tableName = "budgets")
data class BudgetEntity(
    @PrimaryKey val category: String,
    val mode: String,
    val value: Double,
)

/** Learned "this merchant is that category" from your corrections. */
@Entity(tableName = "merchant_rules")
data class MerchantRuleEntity(
    @PrimaryKey val merchantKey: String,
    val category: String,
)

/** An app that has sent money notifications, how to name it, and whether to ignore it. */
@Entity(tableName = "app_sources")
data class AppSourceEntity(
    @PrimaryKey val packageName: String,
    val label: String,
    val accountName: String,
    val ignored: Boolean = false,
    val lastSeen: Long = 0,
)

@Entity(tableName = "settings")
data class SettingEntity(
    @PrimaryKey val name: String,
    val value: String,
)

/**
 * How you treated one kind of notification (same app + same wording, numbers stripped).
 * Ignore it twice without ever saving it and Baki stops showing it.
 */
@Entity(tableName = "notif_patterns")
data class NotifPatternEntity(
    @PrimaryKey val fingerprint: String,
    val packageName: String,
    /** The latest notification text, to show in Settings. */
    val sample: String,
    val ignoredCount: Int = 0,
    val savedCount: Int = 0,
    val autoIgnore: Boolean = false,
    /** How many were skipped silently since auto-ignore turned on. */
    val skippedCount: Int = 0,
    val lastSeen: Long = 0,
)

/**
 * Learned "money going to / coming from this merchant is an expense / income / transfer".
 * Key is "out:" or "in:" + merchant key, so receiving from and sending to the same person stay separate.
 */
@Entity(tableName = "merchant_types")
data class MerchantTypeEntity(
    @PrimaryKey val merchantKey: String,
    val type: String,
)
