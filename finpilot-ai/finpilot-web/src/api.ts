import type { TransactionTimeSource } from "./TransactionTime";

export type Money = number | string;
export interface User { id: number; name: string; email: string; picture?: string; role: string; gmailAccess?: boolean; }
export interface Summary {
  month: string; currency: string; timezone: string;
  recordedCredits: Money; recordedDebits: Money; totalExpenses: Money;
  transfersIn: Money; transfersOut: Money; netCashFlow: Money;
  transactionCount: number; pendingReviewCount: number;
  investmentsIn?: Money; investmentsOut?: Money; investmentNoticeCount?: number; investmentNotices?: InvestmentNotice[];
  refunds: Money; cardBillPayments: Money; investmentsAwaitingDebit?: Money;
}
export interface InvestmentNotice { id: number; institution: string; noticeType: string; receivedAt: string; }
export interface Category { category: string; amount: Money; transactionCount: number; }
export interface Trend { month: string; recordedCredits: Money; recordedDebits: Money; totalExpenses: Money; investments?: Money; }
export interface MerchantTotal { merchant: string; amount: Money; transactionCount: number; }
export interface AllTime {
  firstMonth: string | null; lastMonth: string | null; transactionCount: number;
  recordedCredits: Money; recordedDebits: Money; totalExpenses: Money; investments: Money;
  categories: Category[]; trend: Trend[]; merchants: MerchantTotal[];
}
export interface Transaction {
  automaticallyApproved?: boolean;
  /** Came from an alert or statement, so it can go back to Review. */
  reviewable?: boolean;
  transactionTimeSource?: TransactionTimeSource | null;
  id: number; merchant: string; amount: Money; category: string | null;
  paymentMethod: string | null; transactionType: string; source: string | null; transactionDate: string;
  version: number; upiId: string | null; sources: string | null;
}
export const PAYMENT_METHODS = ["UPI", "CREDIT_CARD", "DEBIT_CARD", "BANK_TRANSFER", "WALLET", "CASH", "OTHER", "CARD", "NET_BANKING", "UNKNOWN"] as const;
export type PaymentMethod = typeof PAYMENT_METHODS[number];
export interface PendingTransaction {
  transactionTimeSource?: TransactionTimeSource | null;
  id: number; version: number; sourceMessageId: string; amount: Money; currency: string;
  merchant: string; transactionDate: string; transactionType: "DEBIT" | "CREDIT";
  paymentMethod: PaymentMethod; source: string; category: string; extractionMethod: string;
  status: string; synthetic: boolean; createdAt: string;
  upiId: string | null; referenceNumber: string | null; accountLast4: string | null;
}
export interface PendingTransactionEdit {
  version: number; amount: number; merchant: string; category: string;
  transactionDate: string; transactionType: "DEBIT" | "CREDIT"; paymentMethod: PaymentMethod;
}
export interface PendingRecoveryResponse {
  status: "COMPLETED" | "PARTIAL" | "RECONNECT_REQUIRED";
  scanned: number; updated: number; unchanged: number; conflicts: number;
  unsupported: number; failed: number; timingUpdated: number;
  merchantsUpdated: number; categoriesUpdated: number; nextAfterId: number | null;
}
export interface ApprovalResponse {
  pendingTransactionId: number; approvedTransactionId: number | null;
  version: number; status: string; reviewedAt: string; synthetic: boolean;
}
export interface SyncStatus { syncEnabled: boolean; lastSyncStatus: string; enabledAt: string | null; lastSyncAt: string | null; }
export interface SyncRun { earlierPayments?: number; statementsRead?: number; statementPayments?: number; autoApproved?: number; status: string; scanned: number; importedForReview: number; duplicates: number; unsupported: number; failed: number; }
export interface Dashboard { summary: Summary; categories: Category[]; trend: Trend[]; recent: Transaction[]; sync: SyncStatus; }
interface Envelope<T> { success: boolean; message?: string; data: T; }
interface Csrf { headerName: string; token: string; }

export class AuthRequired extends Error {}
export class ApiError extends Error {
  constructor(message: string, public status = 0) { super(message); }
}
export const backendOrigin = (import.meta.env.VITE_BACKEND_ORIGIN || (window.location.hostname === "localhost" ? "http://localhost:8080" : window.location.origin)).replace(/\/$/, "");
/** With connectGmail, Google also asks for permission to read bank emails. */
export function googleLogin(connectGmail = false) {
  window.location.assign(backendOrigin + "/oauth2/authorization/google" + (connectGmail ? "?reconnect=true" : ""));
}

async function request<T>(path: string, options: RequestInit = {}): Promise<T> {
  const response = await fetch(path, {
    ...options, credentials: "same-origin", redirect: "manual", cache: "no-store",
    headers: { Accept: "application/json", ...options.headers }
  });
  if (response.status === 401 || response.type === "opaqueredirect" || response.status === 302) {
    throw new AuthRequired("Your session has expired. Please sign in again.");
  }
  const isJson = response.headers.get("content-type")?.includes("json");
  if (!response.ok) {
    const body = isJson ? await response.json().catch(() => null) : null;
    throw new ApiError(body?.message || body?.detail || ("Request failed: HTTP " + response.status), response.status);
  }
  if (!isJson) throw new ApiError("Expected a JSON response. Check the Spring Boot server and local profile.");
  return await response.json() as T;
}

async function wrapped<T>(path: string, signal?: AbortSignal): Promise<T> {
  const response = await request<Envelope<T>>(path, { signal });
  if (!response.success) throw new ApiError(response.message || "The server could not complete the request.");
  return response.data;
}

async function csrf(): Promise<Csrf> {
  return request<Csrf>("/api/v1/auth/csrf");
}

async function post<T>(path: string): Promise<T> {
  const { headerName, token } = await csrf();
  return request<T>(path, { method: "POST", headers: { [headerName]: token } });
}

async function reviewWrite<T>(path: string, method: "POST" | "PUT" | "DELETE", body?: unknown): Promise<T> {
  const { headerName, token } = await csrf();
  const response = await request<Envelope<T>>(path, {
    method,
    headers: { [headerName]: token, ...(body ? { "Content-Type": "application/json" } : {}) },
    ...(body ? { body: JSON.stringify(body) } : {}),
  });
  if (!response.success) throw new ApiError(response.message || "The review could not be completed.");
  return response.data;
}

export interface PossibleDuplicate { merchant: string; amount: Money; transactionDate: string; source: string; confirmed: boolean; }
export interface ReviewDetail { pendingId: number; sources: string | null; duplicate: PossibleDuplicate | null; }
export interface SmsInput { body: string; receivedAt: string | null; }
export interface SmsResult {
  status: "IMPORTED" | "POSSIBLE_DUPLICATE" | "LINKED" | "ALREADY_IMPORTED" | "UNSUPPORTED";
  pendingId: number | null; message: string;
}
export interface StatementResult {
  status: string; message: string; card?: boolean; verified?: boolean; bank: string | null; accountLast4: string | null;
  periodFrom: string | null; periodTo: string | null;
  added: number; autoApproved: number; possibleDuplicates: number; alreadyRecorded: number;
  unread: { date: string; description: string }[];
}
export interface StatementImport {
  id: number; card?: boolean; bank: string | null; accountLast4: string | null; periodFrom: string; periodTo: string;
  added: number; autoApproved: number; possibleDuplicates: number; alreadyRecorded: number; unread: number; importedAt: string;
}
export interface PastAlertPage {
  scanned: number; review: number; autoApproved: number; alreadyRecorded: number; investments: number; failed: number; nextPageToken: string | null;
}
export interface PastStatements { statements: number; payments: number; leftOut: number; }
export interface StatementAlert {
  id: number; sender: string | null; receivedAt: string | null; status: string; message: string; passwordHint: string | null;
}
/** Phone, birth date and PAN arrive masked. */
export interface Profile {
  name: string | null; phone: string | null; birthDate: string | null; pan: string | null;
  savedPasswords: { id: number; label: string; createdAt: string }[];
}
/** A missing field keeps its value; an empty one removes it. */
export interface ProfileUpdate { name?: string; phone?: string; birthDate?: string; pan?: string; }
export interface Device { id: number; name: string; createdAt: string; lastUsedAt: string | null; }
export interface NewDevice { id: number; name: string; token: string; }

export type AutoApprovalMode = "OFF" | "PREVIEW" | "AUTOMATIC";
export interface AutoApprovalSettings {
  mode: AutoApprovalMode; maxAmount: Money; automaticPostingAvailable: boolean; trustKnownMerchants?: boolean;
}
export interface AutoApprovalPreview {
  mode: AutoApprovalMode; maxAmount: Money; totalPending: number;
  preliminaryPassed: number; eligibleForAutomaticApproval: number;
  reasonCounts: Record<string, number>;
}

export interface ManualExpenseInput {
  requestId: string; merchant: string; amount: string; category: string;
  paymentMethod: string; transactionDate: string; allowPossibleDuplicate: boolean;
}
export interface HistoricalResult {
  id: number; version: number | null; merchant: string; amount: Money; status: string;
  checkStatus: string; amountEvidenceStatus: string; sourceVerificationStatus: string;
  proposedMerchant: string | null; proposedCategory: string | null; proposedDate: string | null;
  proposedTimeSource: string | null; applyAvailable: boolean;
}
export interface HistoricalPage { results: HistoricalResult[]; nextAfterId: number | null; }
export interface MerchantPreference { merchant: string; category: string; }
export interface CommunitySettings { optedIn: boolean; }
export interface CommunitySuggestion { category: string; source: "PERSONAL" | "MASTER" | "COMMUNITY" | "LOCAL_RULE" | "UNCATEGORIZED"; }
export interface CommunityCandidate { id: number; version: number; merchant: string; category: string; contributed: boolean; }
export interface InvestmentDetail {
  id: number; institution: string; noticeType: string; receivedAt: string;
  extractionStatus: string | null; extractionSource: string | null; pdfStatus: string | null;
  schemeName: string | null; amount: Money | null; transactionDate: string | null;
  nav: Money | null; units: Money | null; matchedTransactionId: number | null;
}
export interface InvestmentScanPage { results: {id: number; status: string}[]; nextAfterId: number | null; }
export interface DebitMatch { id: number; merchant: string; amount: Money; transactionDate: string; category: string | null; }

export const api = {
  categories: (month: string, signal?: AbortSignal) =>
    wrapped<Category[]>("/api/v1/dashboard/categories?month=" + encodeURIComponent(month), signal),
  allTime: (signal?: AbortSignal) => wrapped<AllTime>("/api/v1/dashboard/all-time", signal),
  editTransaction: (id: number, body: PendingTransactionEdit) =>
    reviewWrite<boolean>("/api/v1/transactions/" + id, "PUT", body),
  deleteTransaction: (id: number, version: number) =>
    reviewWrite<boolean>("/api/v1/transactions/" + id + "?version=" + version, "DELETE"),
  reviewDetails: (signal?: AbortSignal) =>
    wrapped<ReviewDetail[]>("/api/v1/reconciliation/pending", signal),
  mergeDuplicate: (id: number, version: number) =>
    reviewWrite<boolean>("/api/v1/reconciliation/pending/" + id + "/merge?version=" + version, "POST"),
  keepSeparate: (id: number, version: number) =>
    reviewWrite<boolean>("/api/v1/reconciliation/pending/" + id + "/keep-separate?version=" + version, "POST"),
  importSms: (input: SmsInput) => reviewWrite<SmsResult>("/api/v1/sms/import", "POST", input),
  statements: (signal?: AbortSignal) => wrapped<StatementImport[]>("/api/v1/statements", signal),
  uploadStatement: async (file: File, password: string, remember: boolean): Promise<StatementResult> => {
    const { headerName, token } = await csrf();
    const body = new FormData();
    body.append("file", file);
    if (password) { body.append("password", password); body.append("remember", String(remember)); }
    const response = await request<Envelope<StatementResult>>("/api/v1/statements", { method: "POST", headers: { [headerName]: token }, body });
    return response.data;
  },
  statementAlerts: (signal?: AbortSignal) => wrapped<StatementAlert[]>("/api/v1/statements/emails", signal),
  retryStatement: (id: number, password: string | null, remember: boolean) =>
    reviewWrite<StatementResult>("/api/v1/statements/emails/" + id + "/retry", "POST", { password, remember }),
  dismissStatementAlert: (id: number) => reviewWrite<boolean>("/api/v1/statements/emails/" + id + "/dismiss", "POST"),
  profile: (signal?: AbortSignal) => wrapped<Profile>("/api/v1/profile", signal),
  saveProfile: (update: ProfileUpdate) => reviewWrite<Profile>("/api/v1/profile", "PUT", update),
  forgetPassword: (id: number) => reviewWrite<Profile>("/api/v1/profile/passwords/" + id, "DELETE"),
  fetchPastAlerts: (month: string, pageToken: string | null) =>
    reviewWrite<PastAlertPage>("/api/v1/past-months/" + month + "/alerts" + (pageToken ? "?" + new URLSearchParams({ pageToken }) : ""), "POST"),
  fetchPastStatements: (month: string) => reviewWrite<PastStatements>("/api/v1/past-months/" + month + "/statements", "POST"),
  trustKnownMerchants: (enabled: boolean) =>
    reviewWrite<AutoApprovalSettings>("/api/v1/auto-approval/known-merchants?enabled=" + enabled, "POST"),
  devices: (signal?: AbortSignal) => wrapped<Device[]>("/api/v1/devices", signal),
  createDevice: (name: string) => reviewWrite<NewDevice>("/api/v1/devices", "POST", { name }),
  revokeDevice: (id: number) => reviewWrite<boolean>("/api/v1/devices/" + id, "DELETE"),
  addManualExpense: (input: ManualExpenseInput) =>
    reviewWrite<{id:number; alreadySaved:boolean}>("/api/v1/intelligence/manual-expense", "POST", input),
  analyzeHistory: (afterId: number) =>
    reviewWrite<HistoricalPage>("/api/v1/intelligence/history/analyze?afterId="+afterId+"&limit=5","POST"),
  applyHistory: (id: number, version: number | null) =>
    reviewWrite<boolean>("/api/v1/intelligence/history/"+id+"/apply","POST",{version}),
  merchantPreferences: () => wrapped<MerchantPreference[]>("/api/v1/intelligence/learning"),
  testMerchantLearning: (merchant: string) =>
    wrapped<string>("/api/v1/intelligence/learning/test?"+new URLSearchParams({merchant})),
  communitySettings: (signal?: AbortSignal) =>
    wrapped<CommunitySettings>("/api/v1/intelligence/community/settings",signal),
  saveCommunitySettings: (optedIn:boolean) =>
    reviewWrite<CommunitySettings>("/api/v1/intelligence/community/settings","POST",{optedIn}),
  communitySuggestion: (merchant:string,paymentMethod:string) =>
    wrapped<CommunitySuggestion>("/api/v1/intelligence/community/suggestion?"+new URLSearchParams({merchant,paymentMethod})),
  communityCandidates: () =>
    wrapped<CommunityCandidate[]>("/api/v1/intelligence/community/candidates"),
  confirmCommunityCategory: (id:number,version:number) =>
    reviewWrite<boolean>("/api/v1/intelligence/community/confirm/"+id,"POST",{version}),
  applySharedPending: () =>
    reviewWrite<number>("/api/v1/intelligence/community/apply-pending","POST"),
  analyzeInvestments: (afterId: number) =>
    reviewWrite<InvestmentScanPage>("/api/v1/intelligence/investments/analyze?afterId="+afterId+"&limit=3","POST"),
  investments: (month: string, signal?: AbortSignal) =>
    wrapped<InvestmentDetail[]>("/api/v1/intelligence/investments?month="+encodeURIComponent(month),signal),
  investmentMatches: (id: number) => wrapped<DebitMatch[]>("/api/v1/intelligence/investments/"+id+"/matches"),
  matchInvestment: (id: number, transactionId: number) =>
    reviewWrite<boolean>("/api/v1/intelligence/investments/"+id+"/match","POST",{transactionId}),

  returnToReview: (transactionId: number) =>
    reviewWrite<boolean>("/api/v1/auto-approval/reopen/" + transactionId, "POST"),
  autoApprovalSettings: (signal?: AbortSignal) =>
    wrapped<AutoApprovalSettings>("/api/v1/auto-approval/settings", signal),
  saveAutoApprovalSettings: (mode: AutoApprovalMode, maxAmount: string) =>
    reviewWrite<AutoApprovalSettings>("/api/v1/auto-approval/settings?" +
      new URLSearchParams({ mode, maxAmount }).toString(), "POST"),
  autoApprovalPreview: () =>
    wrapped<AutoApprovalPreview>("/api/v1/auto-approval/preview"),
  me: (signal?: AbortSignal) => wrapped<User>("/api/v1/auth/me", signal),
  dashboard: async (month: string, signal?: AbortSignal): Promise<Dashboard> => {
    const q = encodeURIComponent(month);
    const [summary, categories, trend, recent, sync] = await Promise.all([
      wrapped<Summary>("/api/v1/dashboard/summary?month=" + q, signal),
      wrapped<Category[]>("/api/v1/dashboard/categories?month=" + q, signal),
      wrapped<Trend[]>("/api/v1/dashboard/monthly-trend?months=6&month=" + q, signal),
      wrapped<Transaction[]>("/api/v1/dashboard/recent-transactions?limit=100&month=" + q, signal),
      wrapped<SyncStatus>("/api/v1/dashboard/sync-status", signal),
    ]);
    return { summary, categories, trend, recent, sync };
  },
  pending: (signal?: AbortSignal) => wrapped<PendingTransaction[]>("/api/v1/pending-transactions", signal),
  editPending: (id: number, body: PendingTransactionEdit) =>
    reviewWrite<PendingTransaction>("/api/v1/pending-transactions/" + id, "PUT", body),
  approvePending: (id: number, version: number) =>
    reviewWrite<ApprovalResponse>("/api/v1/pending-transactions/" + id + "/approve?version=" + version, "POST"),
  rejectPending: (id: number, version: number) =>
    reviewWrite<PendingTransaction>("/api/v1/pending-transactions/" + id + "/reject?version=" + version, "POST"),
  recoverPending: (afterId = 0) => reviewWrite<PendingRecoveryResponse>(
    "/api/v1/pending-transactions/recover?afterId=" + afterId + "&limit=20", "POST"),
  syncNow: () => post<SyncRun>("/api/v1/gmail/sync-now"),
  disableSync: () => post<SyncStatus>("/api/v1/gmail/sync-connection/disable"),
  logout: async () => {
    const { headerName, token } = await csrf();
    const response = await fetch("/logout", {
      method: "POST", credentials: "same-origin", redirect: "manual",
      headers: { [headerName]: token }, cache: "no-store"
    });
    if (!response.ok && response.type !== "opaqueredirect" && response.status !== 302) {
      throw new ApiError("Could not sign out. Try again.", response.status);
    }
  },
};

export function statementName(row: { bank: string | null; card?: boolean; accountLast4: string | null }): string {
  return (row.bank ?? "Bank") + (row.card ? " credit card" : " account") + (row.accountLast4 ? " ending " + row.accountLast4 : "");
}

/** Tries every locked statement from Gmail again with the profile and saved passwords. */
export async function retryLockedStatements(): Promise<{ tried: number; opened: number }> {
  const waiting = (await api.statementAlerts()).filter(alert => alert.status.startsWith("PASSWORD_"));
  let opened = 0;
  for (const alert of waiting) if ((await api.retryStatement(alert.id, null, false)).status === "READ") opened++;
  return { tried: waiting.length, opened };
}

export function monthNow(): string {
  const parts = new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Kolkata", year: "numeric", month: "2-digit" }).formatToParts();
  return parts.find(p => p.type === "year")!.value + "-" + parts.find(p => p.type === "month")!.value;
}
export function previousMonth(): string {
  const [year, month] = monthNow().split("-").map(Number);
  return month === 1 ? (year - 1) + "-12" : year + "-" + String(month - 1).padStart(2, "0");
}
export function monthLabel(month: string, compact = false): string {
  return new Intl.DateTimeFormat("en-IN", { month: compact ? "short" : "long", year: compact ? undefined : "numeric", timeZone: "UTC" }).format(new Date(month + "-01T00:00:00Z"));
}
export function money(value: Money, compact = false): string {
  const formatted = new Intl.NumberFormat("en-IN", {
    style: "currency", currency: "INR", notation: compact ? "compact" : "standard",
    maximumFractionDigits: compact ? 1 : 2, minimumFractionDigits: 0
  }).format(Number(value));
  return compact ? formatted.replace(/T$/, "k") : formatted;
}
export function dateLabel(date: string | null, includeTime = false) {
  if (!date) return "Not yet synced";
  const value = new Date(date);
  if (Number.isNaN(value.getTime())) return "Unknown date";
  return new Intl.DateTimeFormat("en-IN", {
    timeZone: "Asia/Kolkata", day: "numeric", month: "short", year: "numeric",
    ...(includeTime ? { hour: "numeric", minute: "2-digit" } : {})
  }).format(value);
}
export function human(value: string | null | undefined): string {
  if (!value) return "—";
  return value.replaceAll("_", " ").toLowerCase().replace(/\b\w/g, letter => letter.toUpperCase());
}
/** "GMAIL,SMS" becomes "Gmail + SMS". */
export function sourceNames(value: string | null | undefined): string {
  if (!value) return "—";
  return value.split(",").map(name => name === "SMS" ? name : name === "PDF" ? "Statement" : human(name)).join(" + ");
}
