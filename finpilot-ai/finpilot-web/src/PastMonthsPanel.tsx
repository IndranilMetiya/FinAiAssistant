import { useRef, useState } from "react";
import { X } from "lucide-react";
import { nextPage, runPages } from "./batchOperations";
import { api, ApiError, AuthRequired, monthLabel, previousMonth, type PastStatements } from "./api";

const empty = { scanned: 0, review: 0, autoApproved: 0, alreadyRecorded: 0, investments: 0 };

/** Fetches alerts, investment confirmations and statement payments of one earlier month. */
export default function PastMonthsPanel({ externalBusy, onBusy, onAuthExpired, onClose, onFetched, openReview }: {
  externalBusy: boolean; onBusy: (value: boolean) => void; onAuthExpired: () => void; onClose: () => void;
  onFetched: (month: string) => void; openReview: () => void;
}) {
  const [month, setMonth] = useState(previousMonth);
  const [totals, setTotals] = useState(empty);
  const [statements, setStatements] = useState<PastStatements | null>(null);
  const [cursor, setCursor] = useState<string | null>(null);
  const [state, setState] = useState<"ready" | "running" | "paused" | "done">("ready");
  const [stopping, setStopping] = useState(false);
  const [notice, setNotice] = useState("");
  const [error, setError] = useState("");
  const stop = useRef(false);
  const lock = useRef(false);
  const running = state === "running";

  function choose(value: string) {
    if (!value) return;
    setMonth(value); setTotals(empty); setStatements(null); setCursor(null); setState("ready"); setNotice(""); setError("");
  }

  async function fetchMonth() {
    if (lock.current || externalBusy || state === "done") return;
    lock.current = true; stop.current = false; setStopping(false); setState("running"); onBusy(true); setNotice(""); setError("");
    let finished = false, expired = false;
    try {
      const outcome = await runPages({
        start: cursor,
        request: token => api.fetchPastAlerts(month, token),
        decide: page => page.failed ? { kind: "retry", message: "Some emails could not be read. Continue to try them again." } : nextPage(page.nextPageToken),
        onPage: page => setTotals(t => ({ scanned: t.scanned + page.scanned, review: t.review + page.review, autoApproved: t.autoApproved + page.autoApproved,
          alreadyRecorded: t.alreadyRecorded + page.alreadyRecorded, investments: t.investments + page.investments })),
        onCursor: setCursor, shouldStop: () => stop.current,
      });
      if (outcome.kind === "complete") { setStatements(await api.fetchPastStatements(month)); finished = true; }
      else setNotice(outcome.message);
    } catch (err) {
      if (err instanceof AuthRequired) { expired = true; onAuthExpired(); }
      else setError((err instanceof ApiError ? err.message : "Could not fetch this month.") + " Select Continue to carry on from here.");
    } finally {
      lock.current = false; setStopping(false); setState(finished ? "done" : "paused"); onBusy(false);
      if (!expired) onFetched(month);
    }
  }

  const label = monthLabel(month);
  const toReview = totals.review + (statements?.payments ?? 0);
  return <section className="panel connection-panel" style={{ marginBottom: 18 }}>
    <div className="panel-heading"><div><h2>Fetch a past month</h2><p>Sync now covers this month only. Choose an earlier month to add its payments.</p></div>
      <button className="icon-button" disabled={running} aria-label="Close past months" onClick={onClose}><X size={18}/></button></div>
    <div className="connection-actions" style={{ marginTop: 14, alignItems: "center" }}>
      <label className="month-field"><input type="month" aria-label="Past month" min="2004-01" max={previousMonth()} value={month} disabled={running || externalBusy} onChange={e => choose(e.target.value)}/></label>
      <button className="primary-button" disabled={running || externalBusy || state === "done" || month > previousMonth()} onClick={() => void fetchMonth()}>
        {running ? "Fetching…" : state === "done" ? label + " fetched" : state === "paused" ? "Continue" : "Fetch " + label}</button>
      {running && <button className="secondary-button" disabled={stopping} onClick={() => { stop.current = true; setStopping(true); }}>{stopping ? "Stopping…" : "Stop"}</button>}
      {!running && toReview > 0 && <button className="secondary-button" disabled={externalBusy} onClick={openReview}>Open Review</button>}
    </div>
    {running && <p className="connection-desc" role="status">Reading alerts, investments and statements for {label}. Keep this page open.</p>}
    {(totals.scanned > 0 || state === "done") && <div className="run-metrics" style={{ gridTemplateColumns: "repeat(auto-fit, minmax(130px, 1fr))" }} aria-live="polite">
      <div><span>Emails checked</span><strong>{totals.scanned}</strong></div>
      <div><span>New from alerts</span><strong>{totals.review + totals.autoApproved}</strong></div>
      <div><span>New from statements</span><strong>{statements?.payments ?? 0}</strong></div>
      <div><span>Investment confirmations</span><strong>{totals.investments}</strong></div>
      <div><span>Already recorded</span><strong>{totals.alreadyRecorded}</strong></div>
    </div>}
    {notice && <p className="connection-desc" role="status">{notice}</p>}
    {error && <p className="inline-error" role="alert">{error}</p>}
  </section>;
}
