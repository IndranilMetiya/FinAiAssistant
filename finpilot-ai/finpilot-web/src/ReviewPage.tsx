import { useEffect, useRef, useState, type FormEvent } from "react";
import { ArrowDownLeft, ArrowUpRight, Check, CheckCircle, CircleAlert, Inbox, Pencil, RefreshCw, Search, Sparkles, X } from "lucide-react";
import { api, ApiError, AuthRequired, human, money, PAYMENT_METHODS,
  type PaymentMethod, type PendingTransaction, type PendingTransactionEdit } from "./api";

import TransactionTime from "./TransactionTime";

const CATEGORIES = ["FOOD_AND_DINING", "GROCERIES", "SHOPPING", "FUEL", "TRANSPORT", "TRAVEL", "ENTERTAINMENT",
  "UTILITIES", "HEALTHCARE", "ELECTRONICS", "EDUCATION", "PERSONAL_CARE", "OTHER", "INVESTMENT_PURCHASE", "INVESTMENT_REDEMPTION", "TRANSFER", "SELF_TRANSFER", "UNCATEGORIZED"];
const isReviewable = (row: PendingTransaction) => row.synthetic === false && row.status === "REVIEW_REQUIRED";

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

function EditForm({ row, busy, save, cancel }: {
  row: PendingTransaction; busy: boolean;
  save: (body: PendingTransactionEdit) => void; cancel: () => void;
}) {
  const [amount, setAmount] = useState(String(row.amount));
  const [merchant, setMerchant] = useState(row.merchant);
  const [category, setCategory] = useState(row.category);
  const [date, setDate] = useState(istInput(row.transactionDate));
  const [type, setType] = useState(row.transactionType);
  const [payment, setPayment] = useState(row.paymentMethod);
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
    <div className="review-edit-heading"><strong>Edit transaction</strong><span>Changes remain pending until approved.</span></div>
    <fieldset disabled={busy} className="review-form-grid">
      <label>Merchant or recipient<input autoFocus required maxLength={255} value={merchant} onChange={e => setMerchant(e.target.value)}/></label>
      <label>Amount (INR)<input required inputMode="decimal" type="text" value={amount} onChange={e => setAmount(e.target.value)}/></label>
      <label>Category<input required maxLength={255} list="review-categories" value={category} onChange={e => setCategory(e.target.value)}/>
        <datalist id="review-categories">{CATEGORIES.map(item => <option value={item} key={item}/>)}</datalist></label>
      <label>Transaction date &amp; time (IST)<input required type="datetime-local" step="1" value={date} onChange={e => setDate(e.target.value)}/></label>
      <label>Transaction type<select aria-label="Transaction type" value={type} onChange={e => setType(e.target.value as "DEBIT" | "CREDIT")}><option value="DEBIT">Debit</option><option value="CREDIT">Credit</option></select></label>
      <label>Payment method<select aria-label="Payment method" value={payment} onChange={e => setPayment(e.target.value as PaymentMethod)}>{PAYMENT_METHODS.map(method => <option key={method} value={method}>{human(method)}</option>)}</select></label>
    </fieldset>
    {error && <p className="inline-error" role="alert">{error}</p>}
    <div className="review-edit-actions"><button type="button" className="secondary-button" disabled={busy} onClick={cancel}>Cancel</button><button className="primary-button" type="submit" disabled={busy}>{busy ? "Saving…" : "Save changes"}</button></div>
  </form>;
}

export default function ReviewPage({ revision, onChanged, onAuthExpired, onBusy, externalBusy }: {
  revision: number; onChanged: () => void; onAuthExpired: () => void;
  onBusy: (value: boolean) => void; externalBusy: boolean;
}) {
  const [rows, setRows] = useState<PendingTransaction[] | null>(null);
  const [loadError, setLoadError] = useState("");
  const [message, setMessage] = useState<{ kind: "success" | "error"; text: string } | null>(null);
  const [search, setSearch] = useState("");
  const [filter, setFilter] = useState("ALL");
  const [direction, setDirection] = useState("ALL");
  const [editing, setEditing] = useState<number | null>(null);
  const [confirmation, setConfirmation] = useState<{ id: number; version: number; kind: "approve" | "reject" } | null>(null);
  const [busyId, setBusyId] = useState<number | null>(null);
  const [recoveryBusy, setRecoveryBusy] = useState(false);
  const [recoverConfirm, setRecoverConfirm] = useState(false);
  const [nextRecoveryAfterId, setNextRecoveryAfterId] = useState<number | null>(null);
  const lock = useRef(false);
  const [reload, setReload] = useState(0);
  const authCallback = useRef(onAuthExpired);
  authCallback.current = onAuthExpired;

  useEffect(() => {
    const controller = new AbortController();
    setLoadError(""); setRows(null); setConfirmation(null); setEditing(null); setRecoverConfirm(false);
    api.pending(controller.signal).then(result => {
      if (!controller.signal.aborted) setRows(result.filter(isReviewable));
    }).catch(err => {
      if (controller.signal.aborted) return;
      if (err instanceof AuthRequired) authCallback.current();
      else setLoadError(err instanceof ApiError ? err.message : "Could not load pending transactions. Try again.");
    });
    return () => controller.abort();
  }, [revision, reload]);

  async function perform(row: PendingTransaction, kind: "approve" | "reject" | "edit", body?: PendingTransactionEdit) {
    if (lock.current || externalBusy || recoverConfirm || !isReviewable(row)) return;
    // The inline confirmation is tied to this exact row and version.
    if (kind !== "edit" && (!confirmation || confirmation.id !== row.id ||
        confirmation.version !== row.version || confirmation.kind !== kind)) return;
    if (kind === "edit" && !body) return;
    setConfirmation(null);
    lock.current = true; onBusy(true); setBusyId(row.id); setMessage(null);
    try {
      if (kind === "edit" && body) {
        const result = await api.editPending(row.id, body);
        setRows(previous => previous?.map(item => item.id === result.id ? result : item).filter(isReviewable) ?? null);
        setMessage({kind:"success",text:"Transaction updated. Review it again before approving."});
        setEditing(null);
      } else if (kind === "approve") {
        const result = await api.approvePending(row.id, row.version);
        if (result.status !== "APPROVED" || result.synthetic !== false) throw new ApiError("Unexpected approval response. Refresh to check the latest status.");
        setRows(previous => previous?.filter(item => item.id !== row.id) ?? null);
        setMessage({kind:"success",text:"Transaction approved and added to your ledger."});
      } else if (kind === "reject") {
        const result = await api.rejectPending(row.id, row.version);
        if (result.status !== "REJECTED" || result.synthetic !== false) throw new ApiError("Unexpected rejection response. Refresh to check the latest status.");
        setRows(previous => previous?.filter(item => item.id !== row.id) ?? null);
        setMessage({kind:"success",text:"Transaction rejected."});
      }
      onChanged();
    } catch (err) {
      if (err instanceof AuthRequired) onAuthExpired();
      else {
        const conflict = err instanceof ApiError && err.status === 409;
        setMessage({kind:"error",text:err instanceof ApiError ? err.message + (conflict ? " The list has been refreshed; check the new details before trying again." : "") : "Review could not be confirmed. Refresh before retrying."});
        if (conflict) { setEditing(null); setReload(v => v + 1); onChanged(); }
      }
    } finally { lock.current = false; setBusyId(null); onBusy(false); }
  }

  async function recoverDetails() {
    if (lock.current || externalBusy || editing !== null || confirmation !== null || !recoverConfirm) return;
    lock.current = true; setRecoverConfirm(false); setRecoveryBusy(true); onBusy(true); setMessage(null);
    try {
      const result = await api.recoverPending(nextRecoveryAfterId ?? 0);
      setNextRecoveryAfterId(result.nextAfterId ?? null);
      const totals = `${result.scanned} checked · ${result.updated} improved · ${result.unchanged} unchanged · ${result.conflicts} conflicts · ${result.unsupported} unsupported · ${result.failed} failed.`;
      const details = ` Timing: ${result.timingUpdated}, merchant: ${result.merchantsUpdated}, category: ${result.categoriesUpdated}.`;
      const extra = result.status === "RECONNECT_REQUIRED"
        ? " Reconnect Google in Connections, then retry."
        : result.nextAfterId != null ? " Select Improve next batch to continue."
        : result.status === "PARTIAL" ? " Review the results and retry if needed."
        : " No transactions were approved.";
      setMessage({kind: result.status === "COMPLETED" ? "success" : "error", text: totals + details + extra});
    } catch (err) {
      if (err instanceof AuthRequired) onAuthExpired();
      else setMessage({kind: "error", text: err instanceof ApiError ? err.message + " Refresh before retrying." : "Recovery did not return a result. Some records may have been updated; refresh before retrying."});
    } finally {
      setReload(v => v + 1); onChanged();
      lock.current = false; setRecoveryBusy(false); onBusy(false);
    }
  }

  const blocked = busyId !== null || externalBusy || recoveryBusy || recoverConfirm;
  const filtered = (rows ?? []).filter(row =>
    (filter === "ALL" || filter === row.extractionMethod) &&
    (direction === "ALL" || direction === row.transactionType) &&
    [row.merchant, row.category, row.paymentMethod].some(value => (value || "").toLowerCase().includes(search.trim().toLowerCase()))
  );
  const methods = [...new Set((rows ?? []).map(row => row.extractionMethod))];
  return <section className="panel review-panel">
    <div className="panel-heading"><div><h2>Awaiting your review {rows !== null && <span className="review-count">{rows.length}</span>}</h2><p>Verify each entry against your bank alert before approving it.</p></div><div className="heading-actions">
      <button className="primary-button" disabled={blocked || editing !== null || confirmation !== null || !rows?.length} onClick={() => setRecoverConfirm(true)}><Sparkles size={16}/>{recoveryBusy ? "Improving…" : nextRecoveryAfterId !== null ? "Improve next batch" : "Improve transaction details"}</button>
      <button className="secondary-button" disabled={blocked || editing !== null} title={editing !== null ? "Save or cancel your edits first" : "Refresh pending transactions"} onClick={() => { setConfirmation(null); setReload(v => v+1); onChanged();}}><RefreshCw size={16}/> Refresh</button>
    </div></div>
    {recoverConfirm && <div className="mt-3 rounded-xl border border-[#d4eadc] bg-[#f0f8f4] p-4" role="group" aria-label="Confirm transaction recovery">
      <strong>Improve existing pending transactions?</strong>
      <p className="mt-2 text-sm">FinPilot will reread original Gmail alerts for up to 20 untouched pending entries. Amounts, manually edited entries and confirmed records will not be changed. Recovered details will still need your review.</p>
      <div className="review-card-actions">
        <button className="secondary-button" autoFocus onClick={() => setRecoverConfirm(false)}>Cancel</button>
        <button className="primary-button" disabled={externalBusy || recoveryBusy} onClick={recoverDetails}><Sparkles size={16}/> Start recovery</button>
      </div>
    </div>}
    {recoveryBusy && <div className="notice notice-success" role="status"><RefreshCw size={16} className="spin"/><span>Checking original Gmail alerts. Keep this page open; retries may take a few minutes.</span></div>}
    {message && <div className={"notice review-message notice-" + message.kind} role={message.kind === "error" ? "alert" : "status"}>{message.kind === "success" ? <CheckCircle size={18}/> : <CircleAlert size={18}/>}<span>{message.text}</span><button className="icon-button" aria-label="Dismiss review message" onClick={() => setMessage(null)}><X size={16}/></button></div>}
    {loadError ? <div className="inline-error" role="alert">{loadError}<button className="text-button" onClick={() => setReload(v=>v+1)}>Try again</button></div> :
    rows === null ? <div className="loading-panel" role="status"><RefreshCw className="spin" size={18}/> Loading pending transactions…</div> : <>
      <div className="table-filters review-filters">
        <label className="search-field"><Search size={17}/><input aria-label="Search pending transactions" placeholder="Search merchant, category or payment" value={search} disabled={blocked || editing !== null} onChange={e=>{setConfirmation(null); setSearch(e.target.value);}}/></label>
        <select value={direction} aria-label="Pending transaction type" disabled={blocked || editing !== null} onChange={e=>{setConfirmation(null); setDirection(e.target.value);}}><option value="ALL">All types</option><option value="DEBIT">Debits</option><option value="CREDIT">Credits</option></select>
        <select value={filter} aria-label="Extraction method" disabled={blocked || editing !== null} onChange={e=>{setConfirmation(null); setFilter(e.target.value);}}><option value="ALL">All extraction methods</option>{methods.map(method=><option key={method} value={method}>{human(method)}</option>)}</select>
      </div>
      {filtered.length === 0 ? <div className="empty"><div className="empty-icon"><Inbox size={27}/></div><strong>{rows.length ? "No matching transactions" : "You're all caught up"}</strong><p>{rows.length ? "Change your search or filters." : "New transaction alerts will appear here after synchronization."}</p></div> :
      <div className="review-list">{filtered.map(row => <article className="review-card" key={row.id}>
        <div className="review-card-main"><div className={"merchant-icon review-card-icon " + (row.transactionType === "CREDIT" ? "credit" : "")}>{row.transactionType === "CREDIT" ? <ArrowDownLeft size={22}/> : <ArrowUpRight size={22}/>}</div>
          <div className="review-card-description"><strong>{row.merchant}</strong><p><TransactionTime date={row.transactionDate} source={row.transactionTimeSource} inline /> · {human(row.paymentMethod)}</p><div className="review-labels"><span className="category-pill">{human(row.category)}</span><span className={"review-method " + (row.extractionMethod === "GEMINI" ? "review-ai" : "")}>{human(row.extractionMethod)}</span><span className="review-source">{human(row.source)}</span></div></div>
          <div className="review-card-total"><strong className={row.transactionType === "CREDIT" ? "text-positive" : ""}>{row.transactionType === "CREDIT" ? "+" : "−"}{money(row.amount)}</strong><small>{human(row.transactionType)}</small></div>
        </div>
        {editing === row.id ? <EditForm key={row.id + ":" + row.version} row={row} busy={blocked} save={body => perform(row,"edit",body)} cancel={()=>setEditing(null)}/> :
        confirmation?.id === row.id && confirmation.version === row.version ?
        <div className={"mt-3 rounded-xl border p-3 sm:p-4 " + (confirmation.kind === "approve" ? "border-[#d4eadc] bg-[#f0f8f4]" : "border-[#f0d7cd] bg-[#fff6f2]")}
          role="group" aria-label={confirmation.kind === "approve" ? "Confirm transaction approval" : "Confirm transaction rejection"}
          onKeyDown={event => { if (event.key === "Escape") setConfirmation(null); }}>
          <div className="flex items-start gap-3">
            <span className={"shrink-0 rounded-lg p-2 " + (confirmation.kind === "approve" ? "bg-[#deefe6] text-[#087c65]" : "bg-[#fce6df] text-[#a84534]")}>
              {confirmation.kind === "approve" ? <Check size={18}/> : <CircleAlert size={18}/>}
            </span>
            <div className="min-w-0 flex-1">
              <strong className="block text-sm font-semibold">{confirmation.kind === "approve" ? "Approve this transaction?" : "Reject this transaction?"}</strong>
              <p className="mt-1 text-xs leading-relaxed text-[#52665b]">{confirmation.kind === "approve"
                ? "This adds the verified transaction to your confirmed ledger."
                : "This excludes the transaction from your financial records."}</p>
            </div>
          </div>
          <div className="review-card-actions">
            <button autoFocus className="secondary-button" disabled={blocked} onClick={() => setConfirmation(null)}>Cancel</button>
            <button className={confirmation.kind === "approve" ? "primary-button" : "danger-button"} disabled={blocked}
              onClick={() => perform(row, confirmation.kind)} aria-label={(confirmation.kind === "approve" ? "Confirm approval of " : "Confirm rejection of ") + row.merchant}>
              {confirmation.kind === "approve" ? <Check size={16}/> : <X size={16}/>}
              {confirmation.kind === "approve" ? "Confirm approval" : "Confirm rejection"}
            </button>
          </div>
        </div> :
        <div className="review-card-actions">
          <button className="secondary-button" disabled={blocked || editing !== null || confirmation !== null} onClick={()=>setEditing(row.id)} aria-label={"Edit " + row.merchant}><Pencil size={15}/> Edit</button>
          <button className="danger-button" disabled={blocked || editing !== null || confirmation !== null} onClick={()=>setConfirmation({id:row.id, version:row.version, kind:"reject"})} aria-label={"Reject " + row.merchant}><X size={16}/> Reject</button>
          <button className="primary-button" disabled={blocked || editing !== null || confirmation !== null} onClick={()=>setConfirmation({id:row.id, version:row.version, kind:"approve"})} aria-label={"Approve " + row.merchant}><Check size={17}/> {busyId === row.id ? "Working…" : "Approve"}</button>
        </div>}
      </article>)}</div>}
      <p className="footnote">{filtered.length} of {rows.length} pending transactions · All dates displayed in IST</p>
    </>}
  </section>;
}
