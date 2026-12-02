package com.mohdaie.baki.parser

import com.mohdaie.baki.model.TxType
import java.util.Locale
import kotlin.math.max
import kotlin.math.round

/** Finer-grained "what kind of money movement is this", shown to the user as the reason. */
object TxKind {
    const val PURCHASE = "purchase"
    const val CASH = "cash"
    const val INCOME = "income"
    const val SALARY = "salary"
    const val REFUND = "refund"
    const val WALLET_TOPUP = "wallet_topup"
    const val OWN_TRANSFER = "own_transfer"
    const val SAVINGS = "savings"
    const val CARD_PAYMENT = "card_payment"
    const val SENT_TO_PERSON = "sent_to_person"
}

data class ParsedNotification(
    /** Amount in RM (foreign amounts already converted when a rate is known). */
    val amountRm: Double,
    /** Original foreign amount, e.g. "SGD 2.20", or null when it was charged in RM. */
    val fxText: String?,
    val type: String,
    val merchant: String,
    val categoryId: String?,
    val kind: String = TxKind.PURCHASE,
    /** One short sentence explaining why it was classified this way. */
    val reason: String = "",
    /** False when the wording was vague, so the review card asks the user to double-check. */
    val confident: Boolean = true,
)

/**
 * Turns a bank / e-wallet notification into a transaction, or null when it isn't a completed
 * money movement (promos, OTPs, reminders, failed or pending payments, money requests).
 * Understands English and Malay wording. Pure Kotlin, so it is covered by plain unit tests.
 */
object NotificationParser {

    const val UNKNOWN_MERCHANT = "Unknown merchant"

    private const val NUM = """(\d{1,3}(?:,\d{3})+(?:\.\d{1,2})?|\d+(?:\.\d{1,2})?)"""
    private const val FX_CODES = "SGD|USD|EUR|GBP|AUD|THB|IDR|JPY|CNY|HKD|KRW|TWD"

    private val RM = Regex("""(?i)(?<![A-Za-z])(?:RM|MYR)\s?$NUM""")
    private val FX_BEFORE = Regex("""(?i)(?<![A-Za-z])($FX_CODES)\s?$NUM""")
    private val FX_AFTER = Regex("""(?i)$NUM\s?(MYR|$FX_CODES)(?![A-Za-z])""")

    private val MONEY_WORDS = Regex(
        """(?i)\b(payments?|paid|pay|spent|spend|purchases?|purchased|debited|debit|charged|charge|transactions?|transferred|transfers?|received|receive|credited|refunds?|refunded|top[ -]?up|topped up|reload(?:ed)?|withdrawals?|withdrawn|deducted|successful(?:ly)?|approved|duitnow|sent|salary|""" +
            """pembayaran|bayaran|dibayar|membayar|berjaya|diterima|menerima|dikreditkan|dikredit|didebitkan|didebit|pindahan|dipindahkan|tambah nilai|pengeluaran|pembelian|belian|transaksi|gaji)\b"""
    )
    private val PROMO_WORDS = Regex(
        """(?i)(%\s*off|\boff\b|vouchers?|promos?|promotion|discount|\bdeals?\b|\bwin\b|\bfree\b|\bsale\b|coupons?|\bearn\b|rewards?|\bclaim\b|cashback|giveaway|limited time|shop now|\bbuy\b|\bget rm|\bpercuma\b|\bjualan\b|\bdiskaun\b|\btebus\b)"""
    )
    private val STRONG_WORDS = Regex(
        """(?i)(payment of|you(?:'ve| have)? (?:made|paid|spent|received|sent|transferred)|has been (?:debited|credited|deducted|charged)|\bdebited\b|\bcredited\b|successful(?:ly)?|was charged|been charged|transaction of|\bberjaya\b|telah (?:dibayar|diterima|dikreditkan|didebitkan|dipindahkan)|\bdikreditkan\b|\bdidebitkan\b)"""
    )
    private val SECURITY_WORDS = Regex("""(?i)\b(tac|otp|one[- ]time|verification code|security code|passcode|kod pengesahan)\b""")

    /** Didn't go through: nothing to record. */
    private val FAILED_WORDS = Regex(
        """(?i)(\bfail(?:ed|ure)?\b|unsuccessful|\bdeclined\b|\brejected\b|insufficient|\bcancell?ed\b|\bvoid(?:ed)?\b|\bgagal\b|tidak berjaya|\bditolak\b|\bdibatalkan\b)"""
    )
    private val REFUND_WORDS = Regex("""(?i)(\brefund(?:ed)?\b|bayaran balik|pemulangan|\breversal\b|\breversed\b)""")

    /** Not yet a movement of money: bills due, statements, scheduled debits, money requests, pending. */
    private val NOT_YET_WORDS = Regex(
        """(?i)(\bdue\b|due date|\breminder\b|peringatan|\bstatement\b|\bpenyata\b|bill is ready|please pay|kindly pay|\bsila bayar|minimum payment|bayaran minimum|will be (?:debited|deducted|charged|credited)|\bscheduled\b|\bupcoming\b|akan didebit|\boverdue\b|tertunggak|\brequest(?:ed|s|ing)?\b|\bmeminta\b|\bpending\b|being processed|sedang diproses|\bon hold\b|pre-?auth)"""
    )
    /** Past-tense wording that overrides NOT_YET_WORDS ("payment for your bill due ... was successful"). */
    private val DONE_WORDS = Regex(
        """(?i)(successful(?:ly)?|has been (?:debited|credited|deducted|charged|paid)|you(?:'ve| have)? (?:paid|made|spent|received|sent|transferred)|\bberjaya\b|telah (?:dibayar|diterima|dikreditkan|didebitkan))"""
    )

    private val INCOME_WORDS = Regex(
        """(?i)(\breceived\b|\bcredited\b|\brefund(?:ed)?\b|\bincoming\b|\bdeposit(?:ed)?\b|money in|cash ?in|sent you|\bditerima\b|\bmenerima\b|\bdikreditkan\b|\bdikredit\b|bayaran balik|\bgaji\b|\bsalary\b|\bpayroll\b)"""
    )
    private val NOT_INCOME = Regex(
        """(?i)(your payment|payment of|you(?:'ve| have)? (?:paid|spent|made)|debited|pembayaran anda|anda telah membayar|didebitkan|received your payment|terima pembayaran anda)"""
    )
    private val SALARY_WORDS = Regex("""(?i)\b(salary|gaji|payroll|wages|upah|elaun bulanan)\b""")

    private val TOPUP_WORDS = Regex("""(?i)(top[ -]?up|topped up|\breload(?:ed)?\b|tambah nilai|added to (?:your )?(?:wallet|balance))""")
    private val OWN_ACCOUNT_WORDS = Regex("""(?i)(own account|akaun sendiri|between your accounts|to your savings|ke akaun simpanan)""")
    private val SAVINGS = Regex(
        """(?i)(?<![A-Za-z])(asnb|asb|amanah saham|tabung haji|lembaga tabung haji|versa|stashaway|wahed|kdi save|fixed deposit|simpanan tetap|i-?saraan|savings? (?:pocket|jar|goal)|tabung)(?![A-Za-z])"""
    )
    private val CARD_PAYMENT = Regex("""(?i)(credit card (?:bill )?payment|payment to (?:your )?(?:credit )?card|kad kredit|card ending \d{4} (?:payment|bill))""")
    private val WALLETS = Regex(
        """(?i)(?<![A-Za-z])(grab ?pay|touch ?'?n ?'?go|tng(?: digital| ewallet)?|boost|shopee ?pay|big ?pay|setel|wise|mae wallet)(?![A-Za-z])"""
    )
    /** Sending money to someone, as opposed to paying a shop. */
    private val P2P_WORDS = Regex(
        """(?i)(duitnow transfer|duitnow to|instant transfer|\bibg\b|interbank|fund transfer|transfer(?:red)? to|you(?:'ve| have)? sent|\bsent to\b|pindahan|dipindahkan|telah dihantar)"""
    )
    private val QR_OR_SHOP = Regex("""(?i)(\bqr\b|merchant|pay(?:ment)? at|\bpurchase|\bspent\b|card ending|\bpembelian\b)""")
    private val PERSON_NAME = Regex("""(?i)(?<![A-Za-z])(bin|binti|bte|bt|a/l|a/p|anak)(?![A-Za-z])""")
    private val CASH_WORDS = Regex("""(?i)(\batm\b|cash withdrawal|withdrawn|pengeluaran tunai)""")

    private val BALANCE_BEFORE = Regex("""(?i)(bal(?:ance)?|available|avail|limit|baki)\W{0,4}$""")

    private const val STOP =
        """(?=\s+(?:on|via|using|with|ref|reference|for|from|at|was|is|has|have|had|been|successful(?:ly)?|completed|approved|dated|date|in|amount|amt|rm|myr|pada|melalui|untuk|telah|berjaya|daripada|dari)\b|\s*[.,;!\n(|]|\s+-\s|$)"""
    private val TO_AT = Regex("""(?i)(?:\bto|\bat|@|\bmerchant:?|\bkepada)\s+([A-Za-z0-9&*'][^\n]{0,60}?)$STOP""")
    private val FROM = Regex("""(?i)(?:\bfrom|\bdaripada|\bdari)\s+([A-Za-z0-9&*'][^\n]{0,60}?)$STOP""")
    private val BAD_START = Regex("""(?i)^(your|you|my|the account|account|own|be|ensure|avoid|anda|akaun)\b""")

    private val TIME = Regex("""(?i)\b\d{1,2}:\d{2}(?::\d{2})?(?:\s*[ap]\.?m\.?)?""")
    private val DAY_MONTH = Regex(
        """(?i)\b\d{1,2}\s*(?:jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*\.?(?:\s+\d{2,4})?\b"""
    )
    private val DATE = Regex("""\b\d{1,2}[/.-]\d{1,2}(?:[/.-]\d{2,4})?\b""")
    private val TRAIL_MONTH = Regex("""(?i)\s+(?:jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)\.?$""")
    private val LONG_NUMBER = Regex("""(?i)(?:\bref(?:erence)?\.?\s*(?:no\.?)?\s*:?\s*)?\b\d{6,}\b""")
    private val STAR_PREFIX = Regex("""^[A-Za-z]{2,10}\*\s*""")
    private val SPACES = Regex("""\s+""")
    private val DIGITS = Regex("""\d+(?:[.,]\d+)*""")

    private fun normalize(title: String, body: String): String =
        listOf(title, body)
            .filter { it.isNotBlank() }
            .joinToString("\n")
            .replace(' ', ' ')
            .replace('’', '\'')

    fun parse(title: String, body: String, sgdRate: Double): ParsedNotification? {
        val text = normalize(title, body)
        if (text.isBlank()) return null
        if (!MONEY_WORDS.containsMatchIn(text)) return null
        if (SECURITY_WORDS.containsMatchIn(text)) return null
        val strong = STRONG_WORDS.containsMatchIn(text)
        if (PROMO_WORDS.containsMatchIn(text) && !strong) return null
        if (FAILED_WORDS.containsMatchIn(text) && !REFUND_WORDS.containsMatchIn(text)) return null
        if (NOT_YET_WORDS.containsMatchIn(text) && !DONE_WORDS.containsMatchIn(text)) return null

        val amount = findAmount(text, sgdRate) ?: return null
        if (amount.rm <= 0.0) return null

        val incoming = INCOME_WORDS.containsMatchIn(text) && !NOT_INCOME.containsMatchIn(text)
        val merchant = extractMerchant(text, incoming) ?: fallbackMerchant(title)
        val guessed = CategoryGuesser.guess(merchant) ?: CategoryGuesser.guess(title)

        val (type, kind, reason) = classify(text, incoming, merchant, guessed)
        val category = if (type == TxType.EXPENSE) guessed else null
        val confident = strong || merchant != UNKNOWN_MERCHANT && kind != TxKind.SENT_TO_PERSON
        return ParsedNotification(amount.rm, amount.fxText, type, merchant, category, kind, reason, confident)
    }

    private fun classify(text: String, incoming: Boolean, merchant: String, guessed: String?): Triple<String, String, String> {
        val both = "$text\n$merchant"
        if (incoming) {
            return when {
                REFUND_WORDS.containsMatchIn(text) ->
                    Triple(TxType.INCOME, TxKind.REFUND, "Refund — money back in, not new income")
                SALARY_WORDS.containsMatchIn(text) ->
                    Triple(TxType.INCOME, TxKind.SALARY, "Looks like your salary")
                OWN_ACCOUNT_WORDS.containsMatchIn(text) ->
                    Triple(TxType.TRANSFER, TxKind.OWN_TRANSFER, "Moved between your own accounts")
                TOPUP_WORDS.containsMatchIn(text) ->
                    Triple(TxType.TRANSFER, TxKind.WALLET_TOPUP, "Wallet top-up arrived — your own money")
                else -> Triple(TxType.INCOME, TxKind.INCOME, "Money received")
            }
        }
        return when {
            CARD_PAYMENT.containsMatchIn(text) ->
                Triple(TxType.TRANSFER, TxKind.CARD_PAYMENT, "Credit card bill — the card spending was already counted")
            OWN_ACCOUNT_WORDS.containsMatchIn(text) ->
                Triple(TxType.TRANSFER, TxKind.OWN_TRANSFER, "Moved between your own accounts")
            SAVINGS.containsMatchIn(both) ->
                Triple(TxType.TRANSFER, TxKind.SAVINGS, "Savings or investment — your money, not spending")
            TOPUP_WORDS.containsMatchIn(text) || WALLETS.containsMatchIn(merchant) ->
                Triple(TxType.TRANSFER, TxKind.WALLET_TOPUP, "Wallet top-up — counted when you spend from the wallet")
            CASH_WORDS.containsMatchIn(text) ->
                Triple(TxType.EXPENSE, TxKind.CASH, "Cash withdrawal — counted as spending")
            guessed == null && P2P_WORDS.containsMatchIn(text) && !QR_OR_SHOP.containsMatchIn(text) ->
                Triple(
                    TxType.TRANSFER,
                    TxKind.SENT_TO_PERSON,
                    if (PERSON_NAME.containsMatchIn(merchant)) "Sent to a person" else "Sent to an account — change to Expense if you paid for something",
                )
            else -> Triple(TxType.EXPENSE, TxKind.PURCHASE, if (guessed != null) "Payment to a known merchant" else "Payment")
        }
    }

    /**
     * The notification's wording with amounts, dates and reference numbers stripped, so the
     * same kind of notification from the same app always gets the same key.
     */
    fun fingerprint(pkg: String, title: String, body: String): String {
        var s = normalize(title, body).lowercase(Locale.ROOT)
        s = s.replace(TIME, " ").replace(DAY_MONTH, " ").replace(DATE, " ").replace(LONG_NUMBER, " ")
        s = s.replace(DIGITS, "#").replace(SPACES, " ").trim()
        return "$pkg|${s.take(160)}"
    }

    private class Amount(val rm: Double, val fxText: String?)

    private fun findAmount(text: String, sgdRate: Double): Amount? {
        RM.findAll(text).firstOrNull { !isBalance(text, it.range.first) }?.let {
            return Amount(toNum(it.groupValues[1]), null)
        }
        FX_BEFORE.findAll(text).firstOrNull { !isBalance(text, it.range.first) }?.let {
            return foreign(it.groupValues[1], toNum(it.groupValues[2]), sgdRate)
        }
        FX_AFTER.findAll(text).firstOrNull { !isBalance(text, it.range.first) }?.let {
            return foreign(it.groupValues[2], toNum(it.groupValues[1]), sgdRate)
        }
        return null
    }

    private fun foreign(code: String, value: Double, sgdRate: Double): Amount {
        return when (val c = code.uppercase(Locale.ROOT)) {
            "MYR" -> Amount(value, null)
            "SGD" -> Amount(round2(value * sgdRate), "SGD " + fmt(value))
            else -> Amount(value, "$c ${fmt(value)} · not converted")
        }
    }

    private fun isBalance(text: String, start: Int): Boolean =
        BALANCE_BEFORE.containsMatchIn(text.substring(max(0, start - 16), start))

    private fun extractMerchant(text: String, incoming: Boolean): String? {
        val patterns = if (incoming) listOf(FROM, TO_AT) else listOf(TO_AT, FROM)
        for (pattern in patterns) {
            for (match in pattern.findAll(text)) {
                val candidate = match.groupValues[1].trim()
                if (candidate.isEmpty() || BAD_START.containsMatchIn(candidate)) continue
                val cleaned = cleanMerchant(candidate)
                if (cleaned.length >= 2 && cleaned.any { it.isLetter() }) return cleaned
            }
        }
        return null
    }

    private fun fallbackMerchant(title: String): String {
        val t = cleanMerchant(title)
        return if (t.length >= 2 && !MONEY_WORDS.containsMatchIn(t) && t.none { it.isDigit() }) t else UNKNOWN_MERCHANT
    }

    /** "BOOST*MCDONALDS JB 05 Oct 18:10:05" -> "Mcdonalds JB" */
    fun cleanMerchant(raw: String): String {
        var s = raw.replace(STAR_PREFIX, "")
        s = s.replace(TIME, " ").replace(DAY_MONTH, " ").replace(DATE, " ").replace(LONG_NUMBER, " ")
        s = s.replace(SPACES, " ").trim()
        repeat(2) { s = s.replace(TRAIL_MONTH, "").trim() }
        s = s.trim(' ', '-', '*', ':', '.', ',', '\'', '"', '/')
        if (s.length > 40) s = s.take(40).trim()
        return titleCase(s)
    }

    private fun titleCase(s: String): String {
        if (s.any { it.isLowerCase() }) return s
        return s.split(' ').joinToString(" ") { w ->
            val keepUpper = w.length <= 2 || (w.length <= 4 && w.none { it in "AEIOU" })
            if (keepUpper) w else w.lowercase(Locale.ROOT).replaceFirstChar { it.titlecase(Locale.ROOT) }
        }
    }

    private fun toNum(s: String): Double = s.replace(",", "").toDoubleOrNull() ?: 0.0
    private fun round2(v: Double): Double = round(v * 100) / 100
    private fun fmt(v: Double): String = String.format(Locale.US, "%,.2f", v)
}
