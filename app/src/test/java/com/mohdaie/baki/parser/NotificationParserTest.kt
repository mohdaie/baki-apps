package com.mohdaie.baki.parser

import com.mohdaie.baki.model.TxType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationParserTest {

    private fun parse(title: String, body: String) = NotificationParser.parse(title, body, sgdRate = 3.19)

    @Test fun maybankPayment() {
        val p = parse("Maybank2u", "You have made a payment of RM12.80 to MCDONALDS JB CITY SQ.")!!
        assertEquals(12.80, p.amountRm, 0.001)
        assertEquals(TxType.EXPENSE, p.type)
        assertEquals("Mcdonalds JB City SQ", p.merchant)
        assertEquals("food", p.categoryId)
    }

    @Test fun tngToll() {
        val p = parse("TNG eWallet", "Payment of RM4.20 to PLUS TOLL was successful.")!!
        assertEquals(4.20, p.amountRm, 0.001)
        assertEquals("Plus Toll", p.merchant)
        assertEquals("transport", p.categoryId)
    }

    @Test fun wiseSgdIsConverted() {
        val p = parse("Wise", "You spent 2.20 SGD at OLD TEA HUT")!!
        assertEquals(7.02, p.amountRm, 0.001)
        assertEquals("SGD 2.20", p.fxText)
        assertEquals("Old Tea Hut", p.merchant)
        assertEquals("food", p.categoryId)
    }

    @Test fun incomeFromDuitNow() {
        val p = parse("Maybank2u", "You have received RM150.00 from AHMAD BIN ALI via DuitNow.")!!
        assertEquals(TxType.INCOME, p.type)
        assertEquals(150.0, p.amountRm, 0.001)
        assertEquals("Ahmad Bin Ali", p.merchant)
    }

    @Test fun walletTopUpIsTransfer() {
        val p = parse("MAE", "You've paid RM50.00 to GRABPAY MALAYSIA Oct 08:26 AM")!!
        assertEquals(TxType.TRANSFER, p.type)
        assertEquals("Grabpay Malaysia", p.merchant)
    }

    @Test fun balanceIsNotTheAmount() {
        val p = parse(
            "Maybank2u",
            "RM100.00 has been debited from your account for payment to TOYYIBPAY Oct 18:10:05. Avail bal: RM1,234.56",
        )!!
        assertEquals(100.0, p.amountRm, 0.001)
        assertEquals("Toyyibpay", p.merchant)
    }

    @Test fun billPaymentConfirmationIsExpense() {
        val p = parse("Unifi", "We have received your payment of RM129.00. Thank you.")!!
        assertEquals(TxType.EXPENSE, p.type)
        assertEquals("bills", p.categoryId)
    }

    @Test fun thousandsSeparator() {
        val p = parse("CIMB", "Transaction of MYR 1,250.00 at IKEA DAMANSARA on 03/10/2026 was approved.")!!
        assertEquals(1250.0, p.amountRm, 0.001)
        assertEquals("Ikea Damansara", p.merchant)
        assertEquals("shopping", p.categoryId)
    }

    @Test fun promoIsIgnored() {
        assertNull(parse("Shopee", "Flash sale! Get RM10 off your next order"))
        assertNull(parse("Lazada", "Payday deals: spend RM100 and earn RM15 cashback"))
    }

    @Test fun tacIsIgnored() {
        assertNull(parse("Maybank", "Your TAC for payment of RM12.80 to KFC is 123456"))
    }

    @Test fun cleansTimestampsFromMerchant() {
        assertEquals("Grabpay Malaysia", NotificationParser.cleanMerchant("GRABPAY MALAYSIA Oct 08:26 Am"))
        assertEquals("Mcdonalds", NotificationParser.cleanMerchant("BOOST*MCDONALDS"))
    }

    // ---- smarter classification ----

    @Test fun failedPaymentIsIgnored() {
        assertNull(parse("Maybank2u", "Your payment of RM45.00 to SHOPEE was unsuccessful."))
        assertNull(parse("CIMB", "Transaction of RM120.00 at ZALORA declined: insufficient funds."))
        assertNull(parse("TNG eWallet", "Pembayaran RM10.00 kepada KFC gagal."))
    }

    @Test fun remindersAndStatementsAreIgnored() {
        assertNull(parse("Unifi", "Your bill of RM129.00 is due on 15 Oct. Please pay to avoid disruption."))
        assertNull(parse("Maybank", "Your credit card statement is ready. Minimum payment RM50.00"))
        assertNull(parse("TNB", "Peringatan: bil anda RM87.20 perlu dibayar sebelum 20/10"))
        assertNull(parse("Maybank2u", "Your scheduled transfer of RM500.00 will be debited tomorrow."))
    }

    @Test fun moneyRequestIsIgnored() {
        assertNull(parse("TNG eWallet", "Ali requested RM15.00 from you via DuitNow Request."))
    }

    @Test fun pastTenseBeatsReminderWords() {
        val p = parse("Unifi", "Payment of RM129.00 for your bill due 15 Oct was successful.")!!
        assertEquals(TxType.EXPENSE, p.type)
        assertEquals(129.0, p.amountRm, 0.001)
    }

    @Test fun duitNowToPersonIsTransfer() {
        val p = parse("Maybank2u", "DuitNow Transfer of RM30.00 to SITI BINTI OMAR was successful.")!!
        assertEquals(TxType.TRANSFER, p.type)
        assertEquals(TxKind.SENT_TO_PERSON, p.kind)
        assertEquals("Siti Binti Omar", p.merchant)
    }

    @Test fun duitNowQrToShopIsExpense() {
        val p = parse("Maybank2u", "DuitNow QR payment of RM8.50 to RESTORAN ALI MAJU was successful.")!!
        assertEquals(TxType.EXPENSE, p.type)
        assertEquals("food", p.categoryId)
    }

    @Test fun creditCardBillIsTransfer() {
        val p = parse("CIMB Clicks", "Your credit card payment of RM1,200.00 was successful.")!!
        assertEquals(TxType.TRANSFER, p.type)
        assertEquals(TxKind.CARD_PAYMENT, p.kind)
    }

    @Test fun savingsIsTransfer() {
        val p = parse("Maybank2u", "You have transferred RM200.00 to ASNB successfully.")!!
        assertEquals(TxType.TRANSFER, p.type)
        assertEquals(TxKind.SAVINGS, p.kind)
    }

    @Test fun salaryIsIncome() {
        val p = parse("Maybank2u", "You have received RM4,500.00 from SYARIKAT ABC SDN BHD. Ref: SALARY OCT")!!
        assertEquals(TxType.INCOME, p.type)
        assertEquals(TxKind.SALARY, p.kind)
        assertEquals(4500.0, p.amountRm, 0.001)
    }

    @Test fun refundIsIncome() {
        val p = parse("Shopee", "Refund of RM23.90 has been credited to your ShopeePay.")!!
        assertEquals(TxType.INCOME, p.type)
        assertEquals(TxKind.REFUND, p.kind)
    }

    @Test fun refundForCancelledOrderIsKept() {
        val p = parse("Lazada", "Your order was cancelled. Refund of RM59.00 has been credited.")!!
        assertEquals(TxKind.REFUND, p.kind)
    }

    @Test fun malayPaymentAndBalance() {
        val p = parse("MAE", "Pembayaran RM15.60 kepada TEALIVE berjaya. Baki: RM230.10")!!
        assertEquals(15.60, p.amountRm, 0.001)
        assertEquals(TxType.EXPENSE, p.type)
        assertEquals("Tealive", p.merchant)
        assertEquals("food", p.categoryId)
    }

    @Test fun malayIncome() {
        val p = parse("Maybank2u", "Anda telah menerima RM80.00 daripada AMIN BIN SALLEH melalui DuitNow.")!!
        assertEquals(TxType.INCOME, p.type)
        assertEquals("Amin Bin Salleh", p.merchant)
    }

    @Test fun walletTopUpArrivingIsTransfer() {
        val p = parse("TNG eWallet", "Top up of RM100.00 received successfully.")!!
        assertEquals(TxType.TRANSFER, p.type)
        assertEquals(TxKind.WALLET_TOPUP, p.kind)
    }

    @Test fun everyResultExplainsItself() {
        val p = parse("Maybank2u", "You have made a payment of RM12.80 to MCDONALDS JB CITY SQ.")!!
        assertTrue(p.reason.isNotBlank())
    }

    @Test fun fingerprintIgnoresAmountsAndDates() {
        val a = NotificationParser.fingerprint("pkg", "Boost", "You earned 12 points on 03/10 for RM12.80 spent")
        val b = NotificationParser.fingerprint("pkg", "Boost", "You earned 3 points on 05/11 for RM3.20 spent")
        val c = NotificationParser.fingerprint("other", "Boost", "You earned 3 points on 05/11 for RM3.20 spent")
        assertEquals(a, b)
        assertNotEquals(b, c)
    }
}
