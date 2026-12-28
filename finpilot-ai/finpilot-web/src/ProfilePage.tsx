import { useEffect, useRef, useState, type FormEvent } from "react";
import { Pencil, Trash2 } from "lucide-react";
import { api, ApiError, AuthRequired, dateLabel, retryLockedStatements, type Profile, type ProfileUpdate } from "./api";

type Field = keyof ProfileUpdate;
const fields: { id: Field; label: string; hint: string; type?: string; inputMode?: "tel"; max: number }[] = [
  { id: "name", label: "Name on your bank account", hint: "For example: Asha Kumar", max: 120 },
  { id: "phone", label: "Mobile number registered with your bank", hint: "10 digits", type: "tel", inputMode: "tel", max: 20 },
  { id: "birthDate", label: "Date of birth", hint: "", type: "date", max: 10 },
  { id: "pan", label: "PAN", hint: "For example: ABCDE1234F", max: 14 },
];
const blank = { name: "", phone: "", birthDate: "", pan: "" };

export default function ProfilePage({ email, externalBusy, onBusy, onAuthExpired, onImported }: {
  email: string; externalBusy: boolean; onBusy: (value: boolean) => void; onAuthExpired: () => void; onImported: () => void;
}) {
  const [profile, setProfile] = useState<Profile | null>(null);
  const [editing, setEditing] = useState(false);
  const [draft, setDraft] = useState<Record<Field, string>>(blank);
  const [message, setMessage] = useState("");
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const lock = useRef(false);
  const authCallback = useRef(onAuthExpired);
  authCallback.current = onAuthExpired;
  const disabled = busy || externalBusy;

  useEffect(() => {
    const controller = new AbortController();
    api.profile(controller.signal).then(value => { setProfile(value); setEditing(fields.every(f => !value[f.id])); }).catch(err => {
      if (controller.signal.aborted) return;
      if (err instanceof AuthRequired) authCallback.current();
      else setError("Could not load your profile. Restart the backend if you just updated it.");
    });
    return () => controller.abort();
  }, []);

  async function run(work: () => Promise<void>) {
    if (lock.current || externalBusy) return;
    lock.current = true; setBusy(true); onBusy(true); setError(""); setMessage("");
    try { await work(); }
    catch (err) {
      if (err instanceof AuthRequired) onAuthExpired();
      else setError(err instanceof ApiError ? err.message : "Could not save. Check the backend and try again.");
    } finally { lock.current = false; setBusy(false); onBusy(false); }
  }

  function save(event: FormEvent) {
    event.preventDefault();
    const update: ProfileUpdate = {};
    for (const { id } of fields) if (draft[id].trim()) update[id] = draft[id].trim();
    if (Object.keys(update).length === 0) { setMessage(""); setError("Enter something to save first."); return; }
    void run(async () => {
      setProfile(await api.saveProfile(update));
      setDraft(blank);
      setEditing(false);
      setMessage("Profile saved.");
      try {
        const { tried, opened } = await retryLockedStatements();
        if (tried) setMessage("Profile saved. " + opened + " of " + tried + " locked " + (tried === 1 ? "statement" : "statements") + " opened.");
        if (tried) onImported();
      } catch (err) {
        if (err instanceof AuthRequired) throw err;
        setMessage("Profile saved. Locked statements could not be tried now" + (err instanceof ApiError ? ": " + err.message : "."));
      }
    });
  }

  return <div className="connections-grid">
    <section className="panel connection-panel" style={{ gridColumn: "1 / -1" }}>
      <div className="panel-heading"><div><h2>Your details</h2><p>{email}</p></div>{profile && !editing && <button className="secondary-button" disabled={disabled} onClick={() => { setMessage(""); setError(""); setEditing(true); }}><Pencil size={15}/> Edit</button>}</div>
      <p className="connection-desc">Banks lock statements with a password made from these details. FinPilot uses them only to open your own statements. Everything is optional, encrypted in your database and never sent to an AI service.</p>
      {profile && !editing && <dl className="profile-values">{fields.map(f => <div key={f.id}><dt>{f.label}</dt>
        <dd>{profile[f.id] ?? <span className="muted">Not added</span>}</dd></div>)}</dl>}
      {editing && <form onSubmit={save}>
        <fieldset className="review-form-grid" disabled={disabled || !profile} style={{ marginTop: 14 }}>
          {fields.map(f => <div key={f.id} className="profile-field">
            <label>{f.label}<input type={f.type ?? "text"} inputMode={f.inputMode} autoComplete="off" maxLength={f.max} placeholder={profile?.[f.id] ? "Leave empty to keep the saved one" : f.hint}
              value={draft[f.id]} onChange={e => setDraft({ ...draft, [f.id]: e.target.value })}/></label>
            {profile?.[f.id] && <p className="form-hint">Saved: {profile[f.id]} <button type="button" className="text-button" aria-label={"Remove " + f.label}
              onClick={() => void run(async () => { setProfile(await api.saveProfile({ [f.id]: "" })); setDraft({ ...draft, [f.id]: "" }); setMessage(f.label + " removed."); })}>Remove</button></p>}
          </div>)}
        </fieldset>
        <div className="connection-actions" style={{ marginTop: 14 }}><button className="primary-button" disabled={disabled || !profile}>{busy ? "Working…" : "Save profile"}</button>
          {fields.some(f => profile?.[f.id]) && <button type="button" className="secondary-button" disabled={disabled} onClick={() => { setDraft(blank); setError(""); setEditing(false); }}>Cancel</button>}</div>
      </form>}
      {message && <p className="connection-desc" role="status">{message}</p>}
      {error && <p className="inline-error" role="alert">{error}</p>}
    </section>
    <section className="panel connection-panel" style={{ gridColumn: "1 / -1" }}>
      <div className="panel-heading"><div><h2>Saved statement passwords</h2><p>Tried automatically on your next statements.</p></div></div>
      {!profile?.savedPasswords.length ? <p className="connection-desc">None saved. When you type a statement password, you can choose to keep it.</p> :
        <div className="table-scroll"><table><thead><tr><th>Bank</th><th>Saved</th><th/></tr></thead><tbody>{profile.savedPasswords.map(p => <tr key={p.id}>
          <td>{p.label}</td><td className="nowrap">{dateLabel(p.createdAt)}</td>
          <td className="amount-cell"><button className="text-button" disabled={disabled} aria-label={"Delete password for " + p.label}
            onClick={() => void run(async () => { setProfile(await api.forgetPassword(p.id)); setMessage("Password deleted."); })}><Trash2 size={15}/> Delete</button></td></tr>)}</tbody></table></div>}
    </section>
  </div>;
}
