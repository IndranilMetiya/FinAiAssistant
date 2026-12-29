import { useEffect, useRef, useState, type FormEvent } from "react";
import { Bell, X } from "lucide-react";
import { api, ApiError, AuthRequired, dateLabel, statementName, retryLockedStatements, type StatementAlert } from "./api";

const locked = (alert: StatementAlert) => alert.status.startsWith("PASSWORD_");

export default function NotificationBell({ revision, externalBusy, onBusy, onAuthExpired, onImported, openProfile }: {
  revision: number; externalBusy: boolean; onBusy: (value: boolean) => void; onAuthExpired: () => void;
  onImported: () => void; openProfile: () => void;
}) {
  const [alerts, setAlerts] = useState<StatementAlert[]>([]);
  const [open, setOpen] = useState(false);
  const [message, setMessage] = useState("");
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const lock = useRef(false);
  const button = useRef<HTMLButtonElement>(null);
  const authCallback = useRef(onAuthExpired);
  authCallback.current = onAuthExpired;
  const disabled = busy || externalBusy;

  useEffect(() => {
    const controller = new AbortController();
    api.statementAlerts(controller.signal).then(setAlerts).catch(err => {
      if (!controller.signal.aborted && err instanceof AuthRequired) authCallback.current();
    });
    return () => controller.abort();
  }, [revision]);

  useEffect(() => {
    if (!open) return;
    const close = (event: KeyboardEvent) => { if (event.key === "Escape") { setOpen(false); button.current?.focus(); } };
    window.addEventListener("keydown", close);
    return () => window.removeEventListener("keydown", close);
  }, [open]);

  async function run(work: () => Promise<void>) {
    if (lock.current || externalBusy) return;
    lock.current = true; setBusy(true); onBusy(true); setError(""); setMessage("");
    try { await work(); setAlerts(await api.statementAlerts()); }
    catch (err) {
      if (err instanceof AuthRequired) onAuthExpired();
      else setError(err instanceof ApiError ? err.message : "Could not finish. Check the backend and try again.");
    } finally { lock.current = false; setBusy(false); onBusy(false); }
  }

  const lockedCount = alerts.filter(locked).length;
  return <div className="bell">
    <button ref={button} className="icon-button" aria-expanded={open} aria-label={alerts.length ? alerts.length + " notifications" : "Notifications"} onClick={() => setOpen(v => !v)}>
      <Bell size={20}/>{alerts.length > 0 && <span className="bell-count">{alerts.length}</span>}</button>
    {open && <section className="bell-panel" aria-label="Notifications">
      <div className="panel-heading"><div><h2>Notifications</h2><p>Statements from Gmail that need your help</p></div><button className="icon-button" aria-label="Close notifications" onClick={() => { setOpen(false); button.current?.focus(); }}><X size={18}/></button></div>
      {message && <p className="connection-desc" role="status">{message}</p>}
      {error && <p className="inline-error" role="alert">{error}</p>}
      {alerts.length === 0 && <p className="connection-desc">Nothing needs your attention.</p>}
      {lockedCount > 0 && <div className="connection-actions" style={{ marginTop: 10 }}>
        <button className="secondary-button" disabled={disabled} onClick={() => { setOpen(false); openProfile(); }}>Update profile</button>
        <button className="secondary-button" disabled={disabled} onClick={() => void run(async () => {
          const { tried, opened } = await retryLockedStatements();
          setMessage(opened + " of " + tried + " locked " + (tried === 1 ? "statement" : "statements") + " opened.");
          if (opened) onImported();
        })}>{busy ? "Working…" : "Try locked again"}</button></div>}
      <ul>{alerts.map(alert => <AlertItem key={alert.id} alert={alert} disabled={disabled}
        dismiss={() => run(async () => { await api.dismissStatementAlert(alert.id); })}
        retry={(password, remember) => run(async () => {
          const result = await api.retryStatement(alert.id, password, remember);
          if (result.status !== "READ") { setError(result.message); return; }
          const added = result.added + result.autoApproved + result.possibleDuplicates;
          setMessage("Opened " + statementName(result) + ". " + added + " new " + (added === 1 ? "payment" : "payments") + ", " + result.alreadyRecorded + " already recorded." + (added ? " New payments are in Review." : ""));
          if (result.verified === false) setError(result.message);
          onImported();
        })}/>)}</ul>
    </section>}
  </div>;
}

function AlertItem({ alert, disabled, retry, dismiss }: {
  alert: StatementAlert; disabled: boolean; retry: (password: string, remember: boolean) => Promise<void>; dismiss: () => Promise<void>;
}) {
  const [password, setPassword] = useState("");
  const [remember, setRemember] = useState(true);
  function submit(event: FormEvent) {
    event.preventDefault();
    if (password) void retry(password, remember).then(() => setPassword(""));
  }
  return <li>
    <strong>{alert.sender ?? "Bank"} statement</strong>
    <small>{alert.receivedAt ? "Received " + dateLabel(alert.receivedAt) : ""}</small>
    <p>{alert.message}</p>
    {locked(alert) && alert.passwordHint && <p className="form-hint">From the email: “{alert.passwordHint}”</p>}
    {locked(alert) && <form onSubmit={submit}>
      <input type="password" autoComplete="off" maxLength={128} aria-label={"Password for " + (alert.sender ?? "bank") + " statement"} placeholder="Statement password"
        value={password} disabled={disabled} onChange={e => setPassword(e.target.value)}/>
      <button className="primary-button" disabled={disabled || !password}>Open</button>
      <label className="remember"><input type="checkbox" checked={remember} disabled={disabled} onChange={e => setRemember(e.target.checked)}/> Keep it, encrypted, for next month</label>
    </form>}
    <button className="text-button" disabled={disabled} onClick={() => void dismiss()}>Dismiss</button>
  </li>;
}
