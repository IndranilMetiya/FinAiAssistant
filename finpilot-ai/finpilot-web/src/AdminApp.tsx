import { useEffect, useRef, useState, type FormEvent, type ReactNode } from "react";
import { Activity, ArrowLeft, ArrowRight, Check, CheckCircle, ChevronLeft, ChevronRight, CircleAlert, ClipboardList, Crown, FlaskConical, LockKeyhole, LogOut, Menu, RefreshCw, Search, Settings2, ShieldCheck, Users, X } from "lucide-react";
import { api, ApiError, AuthRequired, dateLabel, human, type User } from "./api";
import { adminApi, loginAdmin, type AccessMode, type AdminUser, type GrantAudit, type GrantType, type Membership, type MembershipSummary, type Policy, type UserPage } from "./admin-api";

type Tab="users"|"policy"|"audit";
type Auth="checking"|"signedout"|"ready"|"denied"|"error";
type Data={ users:UserPage; grants:Membership[]; summary:MembershipSummary; policy:Policy; audit:GrantAudit[] };
const tabs=[{id:"users" as const,label:"Users & memberships",Icon:Users},{id:"policy" as const,label:"Platform access",Icon:Settings2},{id:"audit" as const,label:"Grant audit",Icon:ClipboardList}];
const modeName=(mode:AccessMode)=>mode==="OPEN_ACCESS"?"Open access":mode==="MEMBERSHIP_REQUIRED"?"Membership required":"Unknown policy";
const displayDate=(value:string|null)=>value?dateLabel(value,true):"—";

function Brand(){return <div className="admin-brand"><span><Activity size={23} strokeWidth={2.6}/></span><div>finpilot<span>.</span><small>ADMIN CONSOLE</small></div></div>}
function GrantBadge({grant}:{grant:Membership|undefined}){
  return <span className={"admin-pill "+(grant?.grantType==="PRO"?"pill-pro":grant?.grantType==="TESTER"?"pill-tester":"pill-neutral")}>{grant?.grantType==="PRO"?"Pro":grant?.grantType==="TESTER"?"Tester":"No grant"}</span>
}
function GmailAccess({user,disabled,change}:{user:AdminUser;disabled:boolean;change:(allowed:boolean)=>void}){
  return <div className="admin-gmail"><span className={"admin-pill "+(user.gmailConnected?"pill-tester":"pill-neutral")}>{user.gmailConnected?"Connected":user.gmailAccess?"Allowed":"Off"}</span>
    {user.role==="SUPER_ADMIN"?<small>Always allowed</small>:<button className="text-button" disabled={disabled} onClick={()=>change(!user.gmailAccess)} aria-label={(user.gmailAccess?"Remove Gmail access for ":"Allow Gmail for ")+user.email}>{user.gmailAccess?"Remove":"Allow"}</button>}</div>
}
function AuthPage({auth,error,isSignedIn,retry,signOut,busy}:{auth:Auth;error:string;isSignedIn:boolean;retry:()=>void;signOut:()=>void;busy:boolean}){
  return <div className="admin-login"><section className="admin-login-art"><Brand/><div className="admin-login-copy"><ShieldCheck size={58} strokeWidth={1.5}/><h1>Manage FinPilot, securely.</h1><p>Manage accounts, complimentary memberships and platform access without viewing personal financial records.</p></div><span className="admin-login-footer">Restricted administration workspace</span></section>
    <section className="admin-login-main"><div className="admin-login-card"><Brand/><div className="admin-auth-icon"><LockKeyhole size={25}/></div>
    <h2>{auth==="checking"?"Checking access":auth==="denied"?"Access denied":auth==="error"?"Connection unavailable":"Administrator sign in"}</h2>
    <p>{auth==="checking"?"Verifying your authenticated account.":auth==="denied"?"Your account does not have Super Admin access.":auth==="error"?error:"Sign in with an authorized administrator Google account."}</p>
    {auth==="checking"?<div className="loading-line"><RefreshCw className="spin" size={18}/> Please wait…</div>:auth==="denied"?<button className="admin-primary" disabled={busy} onClick={signOut}>Sign out and switch account</button>:auth==="error"?<button className="admin-primary" onClick={retry}>Try again</button>:<button className="google-button" onClick={loginAdmin}><span className="google-g">G</span> Continue with Google <ArrowRight size={18}/></button>}
    {isSignedIn&&auth==="error"&&<button className="admin-secondary" disabled={busy} onClick={signOut}>Sign out</button>}
    {auth!=="checking"&&error&&auth!=="error"&&<p className="inline-error">{error}</p>}
    <a href="/" className="admin-back"><ArrowLeft size={16}/> Back to personal FinPilot</a>
    </div></section></div>
}
function Metric({label,value,detail,icon}:{label:string;value:string|number;detail:string;icon:ReactNode}){
  return <section className="admin-stat"><div className="admin-stat-head">{label}<span>{icon}</span></div><strong>{value}</strong><small>{detail}</small></section>
}
function MembershipEditor({user,grant,busy,onClose,onGrant,onRevoke}:{user:AdminUser;grant?:Membership;busy:boolean;onClose:()=>void;onGrant:(grantType:GrantType,days:number)=>void;onRevoke:()=>void}){
  const [type,setType]=useState<GrantType>(grant?.grantType??"TESTER");
  const [days,setDays]=useState("90");
  const [revoke,setRevoke]=useState(false);
  const [formError,setFormError]=useState("");
  function submit(event:FormEvent){event.preventDefault();const duration=Number(days);
    if(busy||revoke)return;
    if(!/^\d+$/.test(days)||!Number.isInteger(duration)||duration<1||duration>365){setFormError("Enter a duration from 1 to 365 days.");return;}
    setFormError("");onGrant(type,duration);
  }
  return <section className="admin-edit" aria-label="Manage membership"><div className="admin-section-head"><div><h2>Manage membership</h2><p>{user.name||"Unnamed user"} · {user.email} · ID {user.id}</p></div><button className="icon-button" disabled={busy} onClick={onClose} aria-label="Close membership editor"><X size={20}/></button></div>
    <div className="admin-current"><span>Current complimentary grant <GrantBadge grant={grant}/></span><span>Expiry: <strong>{displayDate(grant?.expiresAt??null)}</strong></span></div>
    {!revoke?<form onSubmit={submit}><div className="admin-form-grid">
      <label>Grant type<select value={type} disabled={busy} onChange={e=>setType(e.target.value as GrantType)}><option value="TESTER">Tester</option><option value="PRO">Pro</option></select></label>
      <label>Duration in days<input aria-label="Duration in days" required type="number" min={1} max={365} step={1} value={days} disabled={busy} onChange={e=>setDays(e.target.value)}/></label>
    </div><p className="admin-help">Saving replaces any existing complimentary grant and restarts its expiry. It does not create a payment or change the user's admin role.</p>
    {formError&&<p className="inline-error" role="alert">{formError}</p>}
    <div className="admin-action-row"><button type="button" className="admin-secondary" onClick={onClose} disabled={busy}>Cancel</button>{grant?.grantType&&<button type="button" className="admin-danger" disabled={busy} onClick={()=>setRevoke(true)}>Revoke access</button>}<button type="submit" className="admin-primary" disabled={busy}>{busy?"Saving…":"Grant access"}</button></div></form>:
    <div className="admin-confirm warn"><div><strong>Revoke this complimentary grant?</strong><p>In open access mode the user can still access free features. The user account is not deleted.</p></div><div className="admin-action-row"><button className="admin-secondary" disabled={busy} onClick={()=>setRevoke(false)}>Cancel</button><button className="admin-danger filled" disabled={busy} onClick={onRevoke}>{busy?"Revoking…":"Confirm revocation"}</button></div></div>}
  </section>
}

function AdminWorkspace({user,signOut,onAuthFailure,logoutBusy}:{user:User;signOut:()=>void;onAuthFailure:(err:unknown)=>boolean;logoutBusy:boolean}){
  const [tab,setTab]=useState<Tab>("users");
  const [page,setPage]=useState(0);
  const [revision,setRevision]=useState(0);
  const [data,setData]=useState<Data|null>(null);
  const [loading,setLoading]=useState(true);
  const [error,setError]=useState("");
  const [notice,setNotice]=useState<{kind:"success"|"error";text:string}|null>(null);
  const [search,setSearch]=useState("");
  const [selected,setSelected]=useState<number|null>(null);
  const [desiredMode,setDesiredMode]=useState<AccessMode|null>(null);
  const [busy,setBusy]=useState(false);
  const lock=useRef(false);
  const [mobileOpen,setMobileOpen]=useState(false);
  const authFailureRef=useRef(onAuthFailure);authFailureRef.current=onAuthFailure;
  useEffect(()=>{
    const ac=new AbortController();setLoading(true);setError("");
    Promise.all([adminApi.users(page,ac.signal),adminApi.summary(ac.signal),adminApi.policy(ac.signal),adminApi.audit(ac.signal)]).then(async ([users,summary,policy,audit])=>{
      const grants=await adminApi.memberships(users.content.map(u=>u.id),ac.signal);
      if(ac.signal.aborted)return;setData({users,grants,summary,policy,audit});setLoading(false);
    }).catch(err=>{if(ac.signal.aborted)return;setData(null);setLoading(false);
      if(!authFailureRef.current(err))setError(err instanceof ApiError?err.message:"Could not load admin data.");
    });
    return ()=>ac.abort();
  },[page,revision]);
  function selectTab(next:Tab){if(busy)return;setSelected(null);setDesiredMode(null);setTab(next);setMobileOpen(false);}
  function refresh(){setSelected(null);setDesiredMode(null);setRevision(v=>v+1);}
  async function mutate(operation:()=>Promise<unknown>, success:string) {
    if(lock.current||loading||logoutBusy)return;lock.current=true;setBusy(true);setNotice(null);
    try {await operation();setNotice({kind:"success",text:success});refresh();}
    catch(err){if(!authFailureRef.current(err))setNotice({kind:"error",text:err instanceof ApiError?err.message:"The update could not be confirmed. Refresh before retrying."});}
    finally{lock.current=false;setBusy(false);}
  }
  const blocked=busy||loading||logoutBusy;
  function changeGmail(u:AdminUser,allowed:boolean){
    if(!allowed&&!window.confirm("Remove Gmail access for "+u.email+"?"+(u.gmailConnected?" Their Gmail is disconnected and stops syncing.":"")+" Their transactions are kept."))return;
    return mutate(()=>adminApi.gmail(u.id,allowed),allowed?u.email+" can now connect Gmail from Connections.":"Gmail access removed for "+u.email+".");
  }
  const selectedUser=data?.users.content.find(u=>u.id===selected);
  const grants=new Map(data?.grants.map(g=>[g.userId,g]));
  const shown=(data?.users.content??[]).filter(u=>[u.name,u.email,u.role,String(u.id)].some(value=>(value||"").toLowerCase().includes(search.trim().toLowerCase())));
  return <div className="admin-shell">
    {mobileOpen&&<button className="admin-scrim" onClick={()=>setMobileOpen(false)} aria-label="Close navigation"/>}
    <aside className={"admin-sidebar "+(mobileOpen?"open":"")}><Brand/><nav aria-label="Admin navigation">{tabs.map(t=><button key={t.id} disabled={busy} className={tab===t.id?"active":""} onClick={()=>selectTab(t.id)}><t.Icon size={19}/>{t.label}</button>)}</nav>
    <div className="admin-sidebar-bottom"><a href="/"><ArrowLeft size={18}/> Personal FinPilot</a><div className="admin-profile"><div className="admin-avatar">{(user.name||user.email||"A").charAt(0).toUpperCase()}</div><div><strong>{user.name||"Administrator"}</strong><small>Super Admin</small></div><button disabled={busy||logoutBusy} onClick={signOut} aria-label="Sign out" title="Sign out"><LogOut size={18}/></button></div></div></aside>
    <main className="admin-main"><header className="admin-topbar"><div><button className="admin-mobile-menu icon-button" onClick={()=>setMobileOpen(true)} aria-label="Open admin navigation"><Menu size={23}/></button><span>Administration</span><ChevronRight size={15}/><strong>{tabs.find(t=>t.id===tab)?.label}</strong></div><span className="admin-secure"><ShieldCheck size={16}/> Super Admin</span></header>
    <div className="admin-content"><div className="admin-heading"><div><h1>{tab==="users"?"Users & memberships":tab==="policy"?"Platform access":"Grant audit"}</h1><p>{tab==="users"?"Manage registered accounts and complimentary access.":tab==="policy"?"Control the platform's access policy.":"Recent recorded membership grants and revocations."}</p></div><button className="admin-secondary" disabled={blocked} onClick={refresh}><RefreshCw className={loading?"spin":""} size={16}/> Refresh</button></div>
    {notice&&<div className={"notice notice-"+notice.kind} role={notice.kind==="error"?"alert":"status"}>{notice.kind==="success"?<CheckCircle size={18}/>:<CircleAlert size={18}/>}<span>{notice.text}</span><button className="icon-button" onClick={()=>setNotice(null)} aria-label="Dismiss notification"><X size={16}/></button></div>}
    {error?<section className="admin-panel error-panel"><CircleAlert size={25}/><h2>Admin data unavailable</h2><p>{error} Check that the new admin read controller is installed and Spring Boot is running.</p><button className="admin-primary" onClick={refresh}>Try again</button></section>:!data||loading?<div className="loading-panel" role="status"><RefreshCw className="spin" size={20}/> Loading administration data…</div>:<>
      {tab==="users"&&<>
      <div className="admin-metrics">
        <Metric label="Registered users" value={data.users.totalElements} detail="All accounts" icon={<Users size={19}/>}/>
        <Metric label="Active Pro grants" value={data.summary.activePro} detail="Complimentary · not paid plans" icon={<Crown size={19}/>}/>
        <Metric label="Active tester grants" value={data.summary.activeTester} detail="Unexpired tester access" icon={<FlaskConical size={19}/>}/>
        <Metric label="Platform policy" value={modeName(data.policy.accessMode)} detail={data.policy.accessMode==="OPEN_ACCESS"?"Free access currently configured":"Membership requirement configured"} icon={<Settings2 size={19}/>}/>
      </div>
      <section className="admin-panel"><div className="admin-section-head"><div><h2>Registered users</h2><p>{data.users.totalElements} total · search this page</p></div></div>
        <div className="admin-table-tools"><label className="search-field"><Search size={17}/><input aria-label="Search users on this page" placeholder="Search by name, email, role or ID" value={search} onChange={e=>{setSearch(e.target.value);setSelected(null);}} disabled={busy}/></label><span>Page {data.users.number+1} of {Math.max(1,data.users.totalPages)}</span></div>
        {shown.length===0?<div className="empty"><Users size={30}/><strong>No matching users</strong><p>Search this page or move to another page.</p></div>:<div className="table-scroll"><table className="admin-table"><thead><tr><th>User</th><th>Role</th><th>Active grant</th><th>Expires</th><th>Gmail</th><th>Last seen</th><th>Action</th></tr></thead><tbody>{shown.map(u=><tr key={u.id}><td><div className="admin-user-cell"><span className="admin-user-avatar">{(u.name||u.email||"U").charAt(0).toUpperCase()}</span><div><strong>{u.name||"Unnamed user"}</strong><small>{u.email}</small><small>ID {u.id} · Joined {displayDate(u.createdAt)}</small></div></div></td><td><span className={"admin-pill "+(u.role==="SUPER_ADMIN"?"pill-admin":"pill-neutral")}>{human(u.role)}</span></td><td><GrantBadge grant={grants.get(u.id)}/></td><td>{displayDate(grants.get(u.id)?.expiresAt??null)}</td><td><GmailAccess user={u} disabled={blocked} change={allowed=>void changeGmail(u,allowed)}/></td><td>{displayDate(u.lastSeenAt)}</td><td><button className="admin-secondary" disabled={blocked} onClick={()=>setSelected(u.id)} aria-label={"Manage "+u.email}>Manage</button></td></tr>)}</tbody></table></div>}
        <div className="admin-pagination"><span>{data.users.content.length} users on this page</span><div><button className="admin-secondary" disabled={blocked||data.users.first} onClick={()=>{setPage(v=>v-1);setSearch("");setSelected(null);}}><ChevronLeft size={16}/> Previous</button><button className="admin-secondary" disabled={blocked||data.users.last} onClick={()=>{setPage(v=>v+1);setSearch("");setSelected(null);}}>Next <ChevronRight size={16}/></button></div></div>
      </section>
      {selectedUser&&<MembershipEditor key={selectedUser.id} user={selectedUser} grant={grants.get(selectedUser.id)} busy={blocked} onClose={()=>setSelected(null)} onGrant={(type,days)=>mutate(()=>adminApi.grant(selectedUser.id,type,days),"Complimentary "+human(type)+" access granted.")} onRevoke={()=>mutate(()=>adminApi.revoke(selectedUser.id),"Complimentary access revoked.")}/>}
      <p className="admin-footnote"><ShieldCheck size={16}/> This view shows account metadata and complimentary grants only. No Gmail messages or personal financial records are exposed.</p>
      </>}
      {tab==="policy"&&<section className="admin-panel policy-panel"><div className="admin-section-head"><div><h2>Current access policy</h2><p>Last updated {displayDate(data.policy.updatedAt)}{data.policy.updatedBy!==null?" · Admin ID "+data.policy.updatedBy:""}</p></div><span className={"admin-pill "+(data.policy.accessMode==="OPEN_ACCESS"?"pill-open":"pill-pro")}>{modeName(data.policy.accessMode)}</span></div>
        <div className="policy-options">{(["OPEN_ACCESS","MEMBERSHIP_REQUIRED"] as AccessMode[]).map(mode=><div className={"policy-option "+(mode===data.policy.accessMode?"current":"")} key={mode}><div className="policy-icon">{mode==="OPEN_ACCESS"?<Users size={25}/>:<LockKeyhole size={25}/>}</div><div><h3>{modeName(mode)}</h3><p>{mode==="OPEN_ACCESS"?"The configured launch policy: make premium access available to everyone.":"Configure premium access to require membership. Complimentary grants remain available."}</p></div>{mode===data.policy.accessMode?<span className="admin-pill pill-open"><Check size={14}/> Current</span>:<button className="admin-secondary" disabled={blocked} onClick={()=>setDesiredMode(mode)}>Select</button>}</div>)}</div>
        {desiredMode&&desiredMode!==data.policy.accessMode&&<div className="admin-confirm warn"><div><strong>Change platform policy to {modeName(desiredMode)}?</strong><p>This change affects the platform policy for all users. Actual premium endpoint enforcement and billing must be implemented and verified separately.</p></div><div className="admin-action-row"><button className="admin-secondary" disabled={blocked} onClick={()=>setDesiredMode(null)}>Cancel</button><button className="admin-primary" disabled={blocked} onClick={()=>mutate(()=>adminApi.setPolicy(desiredMode),"Platform access policy updated.")}>{busy?"Saving…":"Confirm policy change"}</button></div></div>}
        <div className="admin-policy-note"><CircleAlert size={18}/><p>Payment collection is not integrated. The supplied service stores and audits the policy; this screen does not guarantee that every premium API currently enforces it.</p></div>
      </section>}
      {tab==="audit"&&<section className="admin-panel"><div className="admin-section-head"><div><h2>Membership audit log</h2><p>Latest 50 recorded membership actions</p></div><ClipboardList size={21} className="muted"/></div>
        {data.audit.length===0?<div className="empty"><ClipboardList size={30}/><strong>No grant audit entries</strong><p>Grants and revocations will appear here after they are recorded.</p></div>:<div className="table-scroll"><table className="admin-table"><thead><tr><th>Action</th><th>Grant type</th><th>Actor ID</th><th>Target user ID</th><th>Expiry</th><th>Recorded at</th></tr></thead><tbody>{data.audit.map(e=><tr key={e.id}><td><span className={"admin-pill "+(e.actionType==="GRANT"?"pill-open":"pill-neutral")}>{human(e.actionType)}</span></td><td>{human(e.grantType)}</td><td>{e.actorId}</td><td>{e.targetUserId}</td><td>{displayDate(e.expiresAt)}</td><td>{displayDate(e.createdAt)}</td></tr>)}</tbody></table></div>}
        <p className="admin-help">This is the existing membership audit table. Platform access policy changes are recorded separately; the current policy's last update is shown in Platform access.</p>
      </section>}
    </>}
    </div></main>
  </div>
}

export default function AdminApp(){
  const [auth,setAuth]=useState<Auth>("checking");
  const [user,setUser]=useState<User|null>(null);
  const [error,setError]=useState("");
  const [revision,setRevision]=useState(0);
  const [busy,setBusy]=useState(false);
  function authFailure(err:unknown){
    if(err instanceof AuthRequired){setUser(null);setAuth("signedout");setError("");return true;}
    if(err instanceof ApiError&&err.status===403){setAuth("denied");setError("");return true;}
    return false;
  }
  useEffect(()=>{const ac=new AbortController();setAuth("checking");setError("");
    api.me(ac.signal).then(profile=>{if(ac.signal.aborted)return;setUser(profile);
      setAuth(profile.role==="SUPER_ADMIN"?"ready":"denied");
    }).catch(err=>{if(ac.signal.aborted)return;if(!authFailure(err)){setAuth("error");setError(err instanceof ApiError?err.message:"Cannot connect to Spring Boot.");}});
    return ()=>ac.abort();
  },[revision]);
  async function signOut(){if(busy)return;setBusy(true);setError("");try{await api.logout();setUser(null);setAuth("signedout");}catch(err){if(!(err instanceof AuthRequired)){setError("Unable to sign out. Try again.");}else{setUser(null);setAuth("signedout");}}finally{setBusy(false);}}
  if(auth!=="ready"||!user)return <AuthPage auth={auth} error={error} isSignedIn={!!user} retry={()=>setRevision(v=>v+1)} signOut={signOut} busy={busy}/>;
  return <><AdminWorkspace user={user} signOut={signOut} onAuthFailure={authFailure} logoutBusy={busy}/>{error&&<div className="admin-toast inline-error" role="alert">{error}</div>}</>;
}
