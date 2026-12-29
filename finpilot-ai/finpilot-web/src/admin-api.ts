import { ApiError, AuthRequired, googleLogin } from "./api";

export type GrantType = "PRO" | "TESTER";
export type AccessMode = "OPEN_ACCESS" | "MEMBERSHIP_REQUIRED";
export interface AdminUser { id: number; name: string; email: string; role: string; createdAt: string | null; lastSeenAt: string | null; gmailAccess: boolean; gmailConnected: boolean; }
export interface UserPage { content: AdminUser[]; number: number; size: number; totalPages: number; totalElements: number; first: boolean; last: boolean; }
export interface Membership { userId: number; grantType: GrantType | null; expiresAt: string | null; }
export interface MembershipSummary { activePro: number; activeTester: number; }
export interface Policy { accessMode: AccessMode; updatedBy: number | null; updatedAt: string | null; }
export interface FeatureAccess { userId: number; membership: string; proEnabled: boolean; tester: boolean; expiresAt: string | null; accessMode: string; }
export interface GrantAudit { id: number; actorId: number; targetUserId: number; actionType: string; grantType: string | null; expiresAt: string | null; createdAt: string | null; }

async function json<T>(path: string, options: RequestInit = {}): Promise<T> {
  const res = await fetch(path, { ...options, cache:"no-store", credentials:"same-origin", redirect:"manual", headers:{Accept:"application/json",...options.headers} });
  if (res.status === 401 || res.status === 302 || res.type === "opaqueredirect") throw new AuthRequired("Sign in again.");
  const isJson = res.headers.get("content-type")?.includes("json");
  if (!res.ok) {
    const body = isJson ? await res.json().catch(()=>null) : null;
    throw new ApiError(body?.message || body?.detail || (res.status === 403 ? "Super Admin access required." : "Request failed: HTTP " + res.status),res.status);
  }
  if (!isJson) throw new ApiError("Expected JSON from Spring Boot.");
  return await res.json() as T;
}
async function wrapped<T>(path: string, options?: RequestInit) {
  const data = await json<{success:boolean;message?:string;data:T}>(path, options);
  if (!data.success) throw new ApiError(data.message || "The server did not complete the request.");
  return data.data;
}
async function post<T>(path: string, params: Record<string,string>) {
  const csrf = await json<{headerName:string;token:string}>("/api/v1/auth/csrf");
  return wrapped<T>(path + "?" + new URLSearchParams(params),{method:"POST", headers:{[csrf.headerName]:csrf.token}});
}
export const adminApi = {
  users: (page: number, signal?: AbortSignal) => wrapped<UserPage>("/api/v1/admin/users?page="+page+"&size=20",{signal}),
  memberships: (ids: number[], signal?: AbortSignal) => ids.length
    ? wrapped<Membership[]>("/api/v1/admin/memberships?userIds="+encodeURIComponent(ids.join(",")),{signal})
    : Promise.resolve([] as Membership[]),
  summary: (signal?: AbortSignal) => wrapped<MembershipSummary>("/api/v1/admin/membership-summary",{signal}),
  policy: (signal?: AbortSignal) => wrapped<Policy>("/api/v1/admin/platform-access",{signal}),
  setPolicy: (accessMode: AccessMode) => post<Policy>("/api/v1/admin/platform-access",{accessMode}),
  grant: (userId: number, grantType: GrantType, durationDays: number) => post<FeatureAccess>("/api/v1/admin/feature-grants",{userId:String(userId),grantType,durationDays:String(durationDays)}),
  gmail: (userId: number, allowed: boolean) => post<boolean>("/api/v1/admin/gmail-access",{userId:String(userId),allowed:String(allowed)}),
  revoke: (userId: number) => post<FeatureAccess>("/api/v1/admin/feature-grants/revoke",{userId:String(userId)}),
  audit: (signal?: AbortSignal) => wrapped<GrantAudit[]>("/api/v1/admin/grant-audit?limit=50",{signal}),
};

// This marker remembers only the requested UI destination after the existing
// backend OAuth success redirect to /. It grants no access and contains no token.
const RETURN_KEY="finpilot.admin-return";
export function loginAdmin() {
  try { sessionStorage.setItem(RETURN_KEY, "1"); } catch { /* direct /admin remains available */ }
  googleLogin();
}
export function resolveAdminRoute() {
  let requested = false;
  try {
    requested = sessionStorage.getItem(RETURN_KEY) === "1";
    sessionStorage.removeItem(RETURN_KEY);
  } catch { /* no storage needed to open the route directly */ }
  if (requested && window.location.pathname === "/") history.replaceState(null,"","/admin");
  return window.location.pathname === "/admin" || window.location.pathname.startsWith("/admin/");
}
