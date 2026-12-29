import { useEffect, useRef, useState, type FormEvent } from "react";
import { MessageSquareText } from "lucide-react";
import { api, ApiError, AuthRequired, dateLabel, type Device, type NewDevice, type SmsResult } from "./api";

export default function SmsPanel({ externalBusy, onBusy, onAuthExpired, onImported, openReview }: {
  externalBusy: boolean; onBusy: (value: boolean) => void; onAuthExpired: () => void;
  onImported: () => void; openReview: () => void;
}) {
  const [text, setText] = useState("");
  const [received, setReceived] = useState("");
  const [result, setResult] = useState<SmsResult | null>(null);
  const [devices, setDevices] = useState<Device[] | null>(null);
  const [name, setName] = useState("");
  const [created, setCreated] = useState<NewDevice | null>(null);
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const lock = useRef(false);
  const authCallback = useRef(onAuthExpired);
  authCallback.current = onAuthExpired;
  const disabled = busy || externalBusy;

  useEffect(() => {
    const controller = new AbortController();
    api.devices(controller.signal).then(setDevices).catch(err => {
      if (controller.signal.aborted) return;
      if (err instanceof AuthRequired) authCallback.current();
      else setError("Could not load your phones. Refresh the page to try again.");
    });
    return () => controller.abort();
  }, []);

  async function run(work: () => Promise<void>) {
    if (lock.current || externalBusy) return;
    lock.current = true; setBusy(true); onBusy(true); setError("");
    try { await work(); }
    catch (err) {
      if (err instanceof AuthRequired) onAuthExpired();
      else setError(err instanceof ApiError ? err.message : "Request failed. Check the backend and try again.");
    } finally { lock.current = false; setBusy(false); onBusy(false); }
  }

  function add(event: FormEvent) {
    event.preventDefault();
    setResult(null);
    void run(async () => {
      const outcome = await api.importSms({ body: text, receivedAt: received ? received + ":00+05:30" : null });
      setResult(outcome);
      if (outcome.status !== "UNSUPPORTED") { setText(""); setReceived(""); }
      if (outcome.status !== "UNSUPPORTED" && outcome.status !== "ALREADY_IMPORTED") onImported();
    });
  }

  function addDevice(event: FormEvent) {
    event.preventDefault();
    void run(async () => {
      setCreated(await api.createDevice(name));
      setName("");
      setDevices(await api.devices());
    });
  }

  function remove(device: Device) {
    if (!window.confirm("Remove " + device.name + "? It will no longer be able to send messages.")) return;
    void run(async () => {
      await api.revokeDevice(device.id);
      setCreated(current => current?.id === device.id ? null : current);
      setDevices(await api.devices());
    });
  }

  const inReview = result?.status === "IMPORTED" || result?.status === "POSSIBLE_DUPLICATE";
  return <section className="panel connection-panel" style={{ gridColumn: "1 / -1" }}>
    <div className="panel-heading"><div><h2>Bank messages (SMS)</h2><p>Payments your bank tells you about by message.</p></div><MessageSquareText size={20}/></div>
    <form onSubmit={add}>
      <p className="connection-desc">Paste one bank SMS. FinPilot saves the payment details for your review, not the message itself.</p>
      <fieldset className="review-form-grid" disabled={disabled} style={{ marginTop: 14 }}>
        <label style={{ gridColumn: "1 / -1" }}>Message<textarea required maxLength={2000} value={text} onChange={e => setText(e.target.value)}/></label>
        <label>Received at (IST, optional)<input type="datetime-local" value={received} onChange={e => setReceived(e.target.value)}/></label>
      </fieldset>
      <div className="connection-actions" style={{ marginTop: 14 }}>
        <button className="primary-button" disabled={disabled || !text.trim()}>{busy ? "Working…" : "Add message"}</button>
        {inReview && <button type="button" className="secondary-button" disabled={disabled} onClick={openReview}>Open review</button>}
      </div>
    </form>
    {result && <div className={"notice notice-" + (inReview || result.status === "LINKED" ? "success" : "warning")} role="status" style={{ margin: "14px 0 0" }}><span>{result.message}</span></div>}
    {error && <p className="inline-error" role="alert">{error}</p>}

    <div style={{ borderTop: "1px solid var(--border)", marginTop: 20, paddingTop: 20 }}>
      <div className="panel-heading"><div><h2>Phones</h2><p>Each phone gets its own token, which can only send messages to your account.</p></div></div>
      {created && <div className="secure-note" style={{ marginTop: 14 }} role="status"><div style={{ minWidth: 0 }}>
        <strong>Token for {created.name}</strong><code className="device-token">{created.token}</code>
        <p>Copy it now. It is not shown again.</p>
        <button type="button" className="text-button" onClick={() => setCreated(null)}>I have copied it</button>
      </div></div>}
      {devices !== null && devices.length > 0 && <div className="table-scroll"><table><thead><tr><th>Phone</th><th>Added</th><th>Last message</th><th/></tr></thead>
        <tbody>{devices.map(device => <tr key={device.id}><td>{device.name}</td><td>{dateLabel(device.createdAt)}</td>
          <td>{device.lastUsedAt ? dateLabel(device.lastUsedAt, true) : "Never"}</td>
          <td className="amount-cell"><button className="text-button" disabled={disabled} aria-label={"Remove " + device.name} onClick={() => remove(device)}>Remove</button></td></tr>)}</tbody></table></div>}
      <form onSubmit={addDevice}>
        <fieldset className="review-form-grid" disabled={disabled} style={{ marginTop: 14 }}>
          <label>Phone name<input required maxLength={80} value={name} onChange={e => setName(e.target.value)}/></label>
        </fieldset>
        <div className="connection-actions" style={{ marginTop: 14 }}><button className="secondary-button" disabled={disabled || !name.trim()}>Add phone</button></div>
      </form>
    </div>
  </section>;
}
