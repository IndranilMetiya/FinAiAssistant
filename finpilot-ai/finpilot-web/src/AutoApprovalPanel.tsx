import { useEffect, useRef, useState } from "react";
import { CircleAlert, RefreshCw, ShieldCheck } from "lucide-react";
import {
  api, ApiError, AuthRequired, human, money,
  type AutoApprovalMode, type AutoApprovalSettings, type AutoApprovalPreview,
} from "./api";

type Props = {
  gmail: boolean;
  onAuthExpired: () => void;
  onBusy: (busy: boolean) => void;
  externalBusy: boolean;
  verificationRevision?: number;
};

const reasons: Record<string, string> = {
  UNKNOWN_MERCHANT: "Merchant not identified",
  CATEGORY_UNKNOWN: "Category not trusted for automatic approval",
  UNSUPPORTED_SOURCE: "Not a Gmail transaction",
  UNSUPPORTED_EXTRACTION: "Not locally rule-extracted",
  UNSUPPORTED_CURRENCY: "Currency not supported",
  UNSUPPORTED_TYPE: "Not an expense debit",
  UNSUPPORTED_PAYMENT: "Payment method not supported",
  AMOUNT_OUTSIDE_LIMIT: "Amount outside your limit",
  TIME_NOT_BANK_REPORTED: "Exact bank-reported time unavailable",
  PREVIOUSLY_EDITED: "Previously changed or recovered",
  ELIGIBLE: "Passed verification at import",
  AMOUNT_EVIDENCE_REQUIRED: "Amount evidence was not matched",
  SOURCE_NOT_VERIFIED: "Independent signature verification unavailable",
  POSSIBLE_DUPLICATE: "Possible repeated bank transaction",
  LEARNED_CATEGORY_CHANGED: "Learned category differs from the bank extraction",
  IMPORT_DECISION_REVIEW: "Original import requires review",
  SOURCE_EVIDENCE_UNAVAILABLE: "Passed preliminary checks; source evidence still required",
};

export default function AutoApprovalPanel({ gmail, onAuthExpired, onBusy, externalBusy, verificationRevision }: Props) {
  const authRef = useRef(onAuthExpired);
  authRef.current = onAuthExpired;
  const [settings, setSettings] = useState<AutoApprovalSettings | null>(null);
  const [consent, setConsent] = useState(false);
  const [mode, setMode] = useState<AutoApprovalMode>("OFF");
  const [limit, setLimit] = useState("2000");
  const [preview, setPreview] = useState<AutoApprovalPreview | null>(null);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState<"save" | "preview" | "known" | null>(null);
  const running = useRef(false);
  const [error, setError] = useState("");
  const [saved, setSaved] = useState(false);
  const [revision, setRevision] = useState(0);

  function handleError(err: unknown) {
    if (err instanceof AuthRequired) authRef.current();
    else setError(err instanceof ApiError ? err.message : "Could not complete the request. Try again.");
  }

  function applySettings(value: AutoApprovalSettings) {
    setSettings(value);
    setMode(value.mode);
    setLimit(String(value.maxAmount));
  }

  useEffect(() => {
    const controller = new AbortController();
    setLoading(true);
    setError("");
    api.autoApprovalSettings(controller.signal).then(value => {
      if (!controller.signal.aborted) applySettings(value);
    }).catch(err => {
      if (!controller.signal.aborted) handleError(err);
    }).finally(() => {
      if (!controller.signal.aborted) setLoading(false);
    });
    return () => controller.abort();
  }, [revision, verificationRevision]);

  const validLimit = /^\d+(?:\.\d{1,2})?$/.test(limit) &&
    Number(limit) > 0 && Number(limit) <= 10000;
  const changed = settings !== null &&
    (mode !== settings.mode || Number(limit) !== Number(settings.maxAmount));
  const locked = loading || !!busy || externalBusy;

  async function run(kind: "save" | "preview" | "known") {
    if (locked || running.current || !settings) return;
    if (kind === "save" && (!changed || !validLimit || (mode === "AUTOMATIC" && (!settings.automaticPostingAvailable || !consent)))) return;
    if (kind === "preview" && (changed || settings.mode === "OFF")) return;
    running.current = true;
    setBusy(kind);
    onBusy(true);
    setError("");
    setSaved(false);
    setPreview(null);
    try {
      if (kind === "known") {
        // Keeps any unsaved mode or limit the user is editing.
        setSettings(await api.trustKnownMerchants(!settings.trustKnownMerchants));
      } else if (kind === "save") {
        applySettings(await api.saveAutoApprovalSettings(mode, limit));
        setSaved(true);
      } else {
        setPreview(await api.autoApprovalPreview());
      }
    } catch (err) {
      handleError(err);
    } finally {
      running.current = false;
      setBusy(null);
      onBusy(false);
    }
  }

  return <section className="panel connection-panel" style={{ gridColumn: "1 / -1" }}>
    <div className="panel-heading">
      <div className="connection-title">
        <span className="gmail-icon"><ShieldCheck size={25}/></span>
        <div><h2>Smart automatic approval</h2><p>Approval preferences and eligibility checks</p></div>
      </div>
    </div>
    {loading ? <p role="status">Loading preferences…</p> : !settings ? <>
      {error && <p className="inline-error" role="alert">{error}</p>}
      <button className="secondary-button" disabled={externalBusy} onClick={() => setRevision(v => v + 1)}>Retry</button>
    </> : <>
      <label className="known-stores">
        <input type="checkbox" checked={!!settings.trustKnownMerchants} disabled={locked || settings.trustKnownMerchants === undefined} onChange={() => void run("known")}/>
        <span><strong>Approve stores I have already reviewed</strong>
        New payments up to {money(settings.maxAmount)} are approved with your saved category. Possible duplicates{gmail ? ", money received, and emails that are not from a bank" : " and money received"} still wait for you.</span>
      </label>
      {gmail && <p className="connection-desc">For stores you have not reviewed yet, only verified ICICI credit card alerts can be approved automatically:</p>}
      <form onSubmit={e => { e.preventDefault(); void run("save"); }}>
        <fieldset className="review-form-grid" disabled={locked} style={{ margin: "16px 0" }}>
          {gmail && <label>Approval mode
            <select value={mode} onChange={e => { setMode(e.target.value as AutoApprovalMode); setPreview(null); setSaved(false); setConsent(false); }}>
              <option value="OFF">Off — manual review</option>
              <option value="PREVIEW">Preview — no automatic posting</option>
              <option value="AUTOMATIC" disabled={!settings.automaticPostingAvailable}>Automatic — verified new alerts</option>
            </select>
          </label>}
          <label>Maximum per transaction (INR)
            <input type="number" min="0.01" max="10000" step="0.01" required value={limit}
              onChange={e => { setLimit(e.target.value); setPreview(null); setSaved(false); }}/>
          </label>
        </fieldset>
        {!validLimit && <p className="inline-error" role="alert">Enter an amount between ₹0.01 and ₹10,000, with at most two decimal places.</p>}
        {gmail && !settings.automaticPostingAvailable && <p className="connection-desc">Automatic posting needs the server switch and a genuine supported bank alert that passes signature verification. Keep Preview enabled and run the historical check.</p>}
        {mode === "AUTOMATIC" && <label style={{ display: "flex", gap: 8, alignItems: "flex-start", margin: "14px 0", fontSize: 13 }}>
          <input type="checkbox" checked={consent} onChange={e => setConsent(e.target.checked)} disabled={locked}/>
          I understand eligible new alerts will enter my confirmed ledger without manual approval.
        </label>}
        <div className="connection-actions">
          <button type="submit" className="primary-button" disabled={locked || !changed || !validLimit || (mode === "AUTOMATIC" && (!settings.automaticPostingAvailable || !consent))}>{busy === "save" ? "Saving…" : "Save preferences"}</button>
          {gmail && <button type="button" className="secondary-button" disabled={locked || changed || settings.mode === "OFF"}
            onClick={() => void run("preview")}><RefreshCw size={16} className={busy === "preview" ? "spin" : ""}/>{busy === "preview" ? "Checking…" : "Run preview"}</button>}
        </div>
      </form>
      {gmail && changed && <p className="connection-desc">Save your changes before running preview.</p>}
      {saved && <p role="status" className="notice notice-success" style={{ marginTop: 16 }}>Preferences saved.</p>}
      {error && <p role="alert" className="inline-error" style={{ marginTop: 16 }}>{error}</p>}
      {preview && <div style={{ marginTop: 24 }} aria-live="polite">
        <div className="panel-heading"><div><h2>Preview results</h2><p>Current real pending transactions · limit {money(preview.maxAmount)}</p></div></div>
        <div className="run-metrics" style={{ gridTemplateColumns: "repeat(auto-fit, minmax(130px, 1fr))" }}>
          <div><span>Pending checked</span><strong>{preview.totalPending}</strong></div>
          <div><span>Passed preliminary checks</span><strong>{preview.preliminaryPassed}</strong></div>
          <div><span>Eligible at import</span><strong>{preview.eligibleForAutomaticApproval}</strong></div>
        </div>
        <div className="connection-details" style={{ gridTemplateColumns: "minmax(0, 1fr)" }}>
          {Object.entries(preview.reasonCounts).map(([reason, count]) => <div key={reason} style={{ flexDirection: "row", justifyContent: "space-between", alignItems: "center" }}>
            <span>{reasons[reason] || human(reason)}</span><strong>{count}</strong>
          </div>)}
          {preview.totalPending === 0 && <span>No pending transactions to check.</span>}
        </div>
        <div className="secure-note"><CircleAlert size={18}/><p>Preview does not approve any transaction. Eligibility is a historical snapshot; only new verified alerts can post automatically.</p></div>
      </div>}
    </>}
  </section>;
}
