import XCTest
@testable import FinPilot

final class RulesTests: XCTestCase {
    private func sent(_ body: String, _ sender: String? = "VM-HDFCBK") -> Bool { BankMessage.accepts(body, sender: sender) }

    func testPaymentsAreSent() {
        XCTAssertTrue(sent("Rs.250.00 debited from A/c XX1234 to RAVI. UPI Ref 634512345678"))
        XCTAssertTrue(sent("INR 1,200 spent on ICICI Bank Card XX9876 at AMAZON"))
        XCTAssertTrue(sent("Dear Customer, ₹500 credited to your account.", nil))
        XCTAssertTrue(sent("Rs 90 paid to METRO. Never share your OTP or PIN with anyone. -SBI"))
        XCTAssertTrue(sent("Rs 90 paid to METRO. Don’t share your OTP with anyone."))
    }

    func testOtpsAndPersonalMessagesStayOnThePhone() {
        XCTAssertFalse(sent("123456 is your OTP for a transaction of Rs.500 at AMAZON"))
        XCTAssertFalse(sent("Use OTP 123456 for txn of INR 500. Do not share it with anyone.", nil))
        XCTAssertFalse(sent("Your one time password is 998877 to pay Rs 40. Payment sent to X"))
        XCTAssertFalse(sent("I paid Rs 500 to the plumber", "+919876543210"))
        XCTAssertFalse(sent("Your parcel arrives today", "AD-AMAZON"))
        XCTAssertFalse(sent("Rs 5 paid " + String(repeating: "x", count: 2000)))
    }

    func testValuesAreShownLikeTheWebsite() throws {
        let number = { (text: String) in Decimal(string: text)! }
        XCTAssertEqual(money(number("1234567.5")), "₹12,34,567.50")
        XCTAssertEqual(money(number("640.00")), "₹640")
        XCTAssertEqual(money(-1000), "−₹1,000")
        XCTAssertEqual(shortMoney(number("4640.50")), "₹4.6k")
        XCTAssertEqual(shortMoney(1_250_000), "₹12.5L")
        XCTAssertEqual(shortMoney(-90), "−₹90")
        XCTAssertEqual(chartTop(60000), 60000)
        XCTAssertEqual(chartTop(6100), 8000)
        XCTAssertEqual(chartTop(number("0.45")), number("0.6"))
        XCTAssertEqual(sourceNames("GMAIL,SMS,PDF"), "Gmail + SMS + Statement")
        XCTAssertEqual(human("FOOD_AND_DINING"), "Food And Dining")
        XCTAssertEqual(percent(1, of: 1000), "<1%")
        XCTAssertNil(parseAmount("0"))
        XCTAssertNil(parseAmount("12.345"))
        XCTAssertNil(parseAmount("१२"))
        XCTAssertEqual(parseAmount(" 250.5 "), number("250.5"))
        // Amounts must not pass through binary fractions.
        let row = try JSONDecoder().decode([Decimal].self, from: Data("[17748.50, 0.1, 1234567890123.45]".utf8))
        XCTAssertEqual(row, [number("17748.50"), number("0.1"), number("1234567890123.45")])
    }

    func testDatesUseIndianTime() {
        XCTAssertEqual(dateLabel("2026-11-30T19:00:00Z", time: true), "1 Dec 2026, 12:30 AM")
        XCTAssertEqual(dateLabel("2026-11-30T19:00:00.123456Z"), "1 Dec 2026")
        XCTAssertEqual(onDay("2026-11-30T19:00:00Z", instant("2026-12-05T08:00:00+05:30")!), "2026-12-05T00:30:00+05:30")
        XCTAssertEqual(onDay("2026-11-30T19:00:00Z", instant("2026-12-01T23:00:00+05:30")!), "2026-11-30T19:00:00Z")
        XCTAssertEqual(Month("2026-12").moved(by: 1).text, "2027-01")
        XCTAssertEqual(Month("2026-12").label, "December 2026")
    }
}
