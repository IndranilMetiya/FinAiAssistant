import { useEffect, useRef, useState, type FormEvent } from "react";
import { FileText } from "lucide-react";
import { api, ApiError, AuthRequired, dateLabel, statementName, type StatementImport, type StatementResult } from "./api";

export default function StatementPanel({ gmail, externalBusy, onBusy, onAuthExpired, onImported, openReview }: {
  gmail: boolean; externalBusy: boolean; onBusy: (value: boolean) => void; onAuthExpired: () => void;
  onImported: () => void; openReview: () => void;
}) {
  const [file, setFile] = useState<File | null>(null);
  const [password, setPassword] = useState("");
  const [remember, setRemember] = useState(true);
  const [result, setResult] = useState<StatementResult | null>(null);
  const [history, setHistory] = useState<StatementImport[]>([]);
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const lock = useRef(false);
  const input = useRef<HTMLInputElement>(null);
  const passwordInput = useRef<HTMLInputElement>(null);
  const authCallback = useRef(onAuthExpired);
  authCallback.current = onAuthExpired;
  const disabled = busy || externalBusy;

  useEffect(() => {
    const controller = new AbortController();
    api.statements(controller.signal).then(setHistory).catch(err => {
      if (controller.signal.aborted) return;
      if (err instanceof AuthRequired) authCallback.current();
      else setError("Could not load your earlier statements. Restart the backend if you just updated it.");
    });
    return () => controller.abort();
  }, []);

  async function upload(event: FormEvent) {
    event.preventDefault();
    if (!file || lock.current || externalBusy) return;
    if (file.size > 5_000_000) { setError("The statement must be smaller than 5 MB."); return; }
    lock.current = true; setBusy(true); onBusy(true); setError(""); setResult(null);
    let wrongPassword = false;
    try {
      const outcome = await api.uploadStatement(file, password, remember);
      setResult(outcome);
      setPassword("");
      if (outcome.status === "READ") {
        setFile(null);
        if (input.current) input.current.value = "";
        onImported();
        setHistory(await api.statements());
      } else wrongPassword = outcome.status.startsWith("PASSWORD_");
    } catch (err) {
      if (err instanceof AuthRequired) onAuthExpired();
      else setError(err instanceof ApiError ? err.message : "Upload failed. Check the backend and try again.");
    } finally {
      lock.current = false; setBusy(false); onBusy(false);
      if (wrongPassword) setTimeout(() => passwordInput.current?.focus());
    }
  }

  const read = result?.status === "READ";
  const toReview = (result?.added ?? 0) + (result?.possibleDuplicates ?? 0);
  return <section className="panel connection-panel" style={{ gridColumn: "1 / -1" }}>
    <div className="panel-heading"><div><h2>Bank and credit card statements</h2><p>Finds payments your bank never sent an alert for.</p></div><FileText size={20}/></div>
    <form onSubmit={upload}>
      <p className="connection-desc">Upload the PDF statement of a bank account or credit card. Payments you already have are matched, not added again. The file is not saved.{gmail && " Statements your bank emails are found by Sync now."}</p>
      <fieldset className="review-form-grid" disabled={disabled} style={{ marginTop: 14 }}>
        <label>PDF statement<input ref={input} type="file" accept="application/pdf,.pdf" onChange={e => { setFile(e.target.files?.[0] ?? null); setResult(null); setError(""); }}/></label>
        <label>Password, if it has one<input ref={passwordInput} type="password" autoComplete="off" maxLength={128} value={password} onChange={e => setPassword(e.target.value)}/></label>
      </fieldset>
      {password && <label className="remember" style={{ marginTop: 12 }}><input type="checkbox" checked={remember} disabled={disabled} onChange={e => setRemember(e.target.checked)}/> Keep this password, encrypted, for next month</label>}
      <div className="connection-actions" style={{ marginTop: 14 }}>
        <button className="primary-button" disabled={disabled || !file}>{busy ? "Reading statement…" : "Read statement"}</button>
        {read && toReview > 0 && <button type="button" className="secondary-button" disabled={disabled} onClick={openReview}>Review {toReview} payments</button>}
      </div>
    </form>
    {error && <p className="inline-error" role="alert">{error}</p>}
    {result && !read && <div className="notice notice-warning" role="alert" style={{ margin: "14px 0 0" }}><span>{result.message}</span></div>}
    {result && read && <div role="status">
      <p className="connection-desc"><strong>{statementName(result)}</strong>, {dateLabel(result.periodFrom)} to {dateLabel(result.periodTo)}</p>
      {result.verified === false && <div className="notice notice-warning" role="alert"><span>{result.message}</span></div>}
      <div className="run-metrics" style={{ gridTemplateColumns: "repeat(auto-fit, minmax(130px, 1fr))" }}>
        <div><span>New, to review</span><strong>{result.added}</strong></div>
        <div><span>Approved, known stores</span><strong>{result.autoApproved}</strong></div>
        <div><span>Possible duplicates</span><strong>{result.possibleDuplicates}</strong></div>
        <div><span>Already recorded</span><strong>{result.alreadyRecorded}</strong></div>
      </div>
      {result.unread.length > 0 && <details className="notice notice-warning" style={{ display: "block" }}>
        <summary>{result.unread.length} {result.unread.length === 1 ? "row" : "rows"} did not match the running balance and {result.unread.length === 1 ? "was" : "were"} not added</summary>
        <ul className="unread-rows">{result.unread.map((row, i) => <li key={i}>{dateLabel(row.date)}: {row.description}</li>)}</ul>
      </details>}
    </div>}
    {history.length > 0 && <div className="table-scroll"><table><thead><tr><th>Statement</th><th>Period</th><th>Added</th><th>Already recorded</th><th>Not read</th></tr></thead>
      <tbody>{history.map(row => <tr key={row.id}><td>{statementName(row)}</td>
        <td className="nowrap">{dateLabel(row.periodFrom)} to {dateLabel(row.periodTo)}</td>
        <td>{row.added + row.autoApproved + row.possibleDuplicates}</td><td>{row.alreadyRecorded}</td><td>{row.unread}</td></tr>)}</tbody></table></div>}
  </section>;
}
