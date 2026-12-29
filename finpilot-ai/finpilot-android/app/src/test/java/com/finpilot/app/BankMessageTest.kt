package com.finpilot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class BankMessageTest {
    private fun sent(body: String, sender: String? = "VM-HDFCBK") = BankMessage.accepts(sender, body)

    @Test
    fun paymentsAreSent() {
        assertTrue(sent("Rs.250.00 debited from A/c XX1234 to RAVI. UPI Ref 634512345678"))
        assertTrue(sent("INR 1,200 spent on ICICI Bank Card XX9876 at AMAZON"))
        assertTrue(sent("Dear Customer, ₹500 credited to your account."))
        assertTrue(sent("Rs 90 paid to METRO. Never share your OTP or PIN with anyone. -SBI"))
    }

    @Test
    fun otpsAndPersonalMessagesStayOnThePhone() {
        assertFalse(sent("123456 is your OTP for a transaction of Rs.500 at AMAZON"))
        assertFalse(sent("Use OTP 123456 for txn of INR 500. Do not share it with anyone."))
        assertFalse(sent("Your one time password is 998877 to pay Rs 40. Payment sent to X"))
        assertFalse(sent("I paid Rs 500 to the plumber", "+919876543210"))
        assertFalse(sent("I paid Rs 500 to the plumber", null))
        assertFalse(sent("Your parcel arrives today", "AD-AMAZON"))
    }

    @Test
    fun valuesAreShownLikeTheWebsite() {
        assertEquals("₹12,34,567.50", money("1234567.5".toBigDecimal()))
        assertEquals("₹640", money("640.00".toBigDecimal()))
        assertEquals("−₹1,000", money("-1000".toBigDecimal()))
        assertEquals("Gmail + SMS + Statement", sourceNames("GMAIL,SMS,PDF"))
        assertEquals("1 Dec 2026, 12:30 AM", dateLabel("2026-11-30T19:00:00Z", true))
        assertEquals("2026-12-05T00:30:00+05:30", onDay("2026-11-30T19:00:00Z", LocalDate.of(2026, 12, 5)))
        assertEquals("₹4.6k", shortMoney("4640.50".toBigDecimal()))
        assertEquals("₹12.5L", shortMoney("1250000".toBigDecimal()))
        assertEquals("−₹90", shortMoney("-90.00".toBigDecimal()))
        assertEquals(0, "60000".toBigDecimal().compareTo(chartTop("60000.00".toBigDecimal())))
        assertEquals(0, "8000".toBigDecimal().compareTo(chartTop("6100".toBigDecimal())))
        assertEquals(0, "0.6".toBigDecimal().compareTo(chartTop("0.45".toBigDecimal())))
        assertNull(parseAmount("0"))
        assertNull(parseAmount("12.345"))
        assertEquals("250.5".toBigDecimal(), parseAmount(" 250.5 "))
    }
}
