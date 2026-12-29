import { useState, type FormEvent } from "react";
import { human, PAYMENT_METHODS, type Money, type PaymentMethod, type PendingTransactionEdit } from "./api";

const CATEGORIES = ["FOOD_AND_DINING", "GROCERIES", "SHOPPING", "FUEL", "TRANSPORT", "TRAVEL", "ENTERTAINMENT",
  "UTILITIES", "HEALTHCARE", "ELECTRONICS", "EDUCATION", "PERSONAL_CARE", "OTHER", "INVESTMENT_PURCHASE", "INVESTMENT_REDEMPTION", "CARD_BILL_PAYMENT", "TRANSFER", "SELF_TRANSFER", "UNCATEGORIZED"];

export interface EditableTransaction {
  version: number; amount: Money; merchant: string; category: string | null;
  transactionDate: string; transactionType: string; paymentMethod: string | null;
}

function istInput(value: string) {
  const d = new Date(value);
  if (Number.isNaN(d.getTime())) return "";
  const parts = new Intl.DateTimeFormat("en-GB", {
    timeZone: "Asia/Kolkata", year: "numeric", month: "2-digit", day: "2-digit",
    hour: "2-digit", minute: "2-digit", second: "2-digit", hourCycle: "h23",
  }).formatToParts(d);
  const part = (key: string) => parts.find(p => p.type === key)?.value;
  return part("year") + "-" + part("month") + "-" + part("day") + "T" + part("hour") + ":" + part("minute") + ":" + part("second");
}

export default function TransactionEditForm({ row, busy, note, save, cancel }: {
  row: EditableTransaction; busy: boolean; note: string;
  save: (body: PendingTransactionEdit) => void; cancel: () => void;
}) {
  const [amount, setAmount] = useState(String(row.amount));
  const [merchant, setMerchant] = useState(row.merchant);
  const [category, setCategory] = useState(row.category || "UNCATEGORIZED");
  const [customCategory, setCustomCategory] = useState(
    !CATEGORIES.includes(row.category || "UNCATEGORIZED")
  );
  const [date, setDate] = useState(istInput(row.transactionDate));
  const [type, setType] = useState<string>(row.transactionType);
  const [payment, setPayment] = useState<PaymentMethod>(PAYMENT_METHODS.find(m => m === row.paymentMethod) ?? "UNKNOWN");
  const [error, setError] = useState("");
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (busy) return;
    const parsedAmount = Number(amount);
    if (!/^\d{1,13}(\.\d{1,2})?$/.test(amount.trim()) || !Number.isFinite(parsedAmount) || parsedAmount <= 0) {
      setError("Enter a positive amount with up to 13 digits and two decimal places."); return;
    }
    if (!merchant.trim() || !category.trim() || merchant.trim().length > 255 || category.trim().length > 255) {
      setError("Merchant and category must be between 1 and 255 characters."); return;
    }
    const local = date.length === 16 ? date + ":00" : date;
    const transactionDate = date === istInput(row.transactionDate) ? row.transactionDate : local + "+05:30";
    if (!date || Number.isNaN(Date.parse(transactionDate))) { setError("Enter a valid transaction date and time."); return; }
    if (!PAYMENT_METHODS.includes(payment)) { setError("Select a supported payment method."); return; }
    if (type !== "DEBIT" && type !== "CREDIT") { setError("Select Debit or Credit."); return; }
    setError("");
    save({ version: row.version, amount: parsedAmount, merchant: merchant.trim(), category: category.trim(),
      transactionDate, transactionType: type, paymentMethod: payment });
  }
  return <form className="review-edit" onSubmit={submit}>
    <div className="review-edit-heading"><strong>Edit transaction</strong><span>{note}</span></div>
    <fieldset disabled={busy} className="review-form-grid">
      <label>Merchant or recipient<input autoFocus required maxLength={255} value={merchant} onChange={e => setMerchant(e.target.value)}/></label>
      <label>Amount (INR)<input required inputMode="decimal" type="text" value={amount} onChange={e => setAmount(e.target.value)}/></label>
      <label>Category
        <select required aria-label="Category" value={customCategory ? "__CUSTOM_CATEGORY__" : category}
          onChange={e => {
            const value = e.target.value;
            if (value === "__CUSTOM_CATEGORY__") {
              setCustomCategory(true);
              setCategory("");
            } else {
              setCustomCategory(false);
              setCategory(value);
            }
          }}>
          {CATEGORIES.map(item => <option value={item} key={item}>{human(item)}</option>)}
          <option value="__CUSTOM_CATEGORY__">Custom category…</option>
        </select>
      </label>
      {customCategory && <label>Custom category
        <input required maxLength={255} value={category} placeholder="Enter category"
          onChange={e => setCategory(e.target.value)}/>
      </label>}
      <label>Transaction date &amp; time (IST)<input required type="datetime-local" step="1" value={date} onChange={e => setDate(e.target.value)}/></label>
      <label>Transaction type<select aria-label="Transaction type" value={type} onChange={e => setType(e.target.value)}><option value="DEBIT">Debit</option><option value="CREDIT">Credit</option></select></label>
      <label>Payment method<select aria-label="Payment method" value={payment} onChange={e => setPayment(e.target.value as PaymentMethod)}>{PAYMENT_METHODS.map(method => <option key={method} value={method}>{human(method)}</option>)}</select></label>
    </fieldset>
    {type === "CREDIT" && <p className="form-hint">Is this a refund? Choose the category of the original purchase. It then reduces that spending instead of counting as income.</p>}
    {category === "CARD_BILL_PAYMENT" && <p className="form-hint">Card bill payments are not counted as spending, because the card purchases already are.</p>}
    {error && <p className="inline-error" role="alert">{error}</p>}
    <div className="review-edit-actions"><button type="button" className="secondary-button" disabled={busy} onClick={cancel}>Cancel</button><button className="primary-button" type="submit" disabled={busy}>{busy ? "Saving…" : "Save changes"}</button></div>
  </form>;
}
