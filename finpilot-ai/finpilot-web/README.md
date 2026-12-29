# FinPilot Web — local integration, v0.1

This is a standalone React / TypeScript / Vite frontend for your existing Spring Boot and FastAPI project. It does not contain or replace the Java or Python applications. No real transactions, OAuth credentials, or synthetic account data are bundled.

## 1. Prerequisites

- Node.js 22.12+ (Node 24 LTS also works), npm.
- Spring Boot on http://localhost:8080 with the `local` profile active.
- FastAPI on port 8000, PostgreSQL running.
- Use **localhost** in Chrome consistently for both frontend and Google sign-in. Do not mix localhost and 127.0.0.1 in the address bar.

## 2. Backend integration (one class and one configuration line)

1. Copy `backend-integration/FrontendCsrfController.java` into the backend source package `com.finagent.backend.controller`. This authenticated local endpoint returns the session CSRF header and token, never Google credentials.
2. In your existing `SecurityConfig.java` change only the OAuth login success target for local development:

   ```java
   .defaultSuccessUrl("http://localhost:5173/", true)
   ```

   Preserve your existing authorization rules, admin checks, offline authorization resolver and CSRF settings. Keep Google's registered redirect URI as `http://localhost:8080/login/oauth2/code/google`. The frontend does not handle Google OAuth callbacks. The browser signs in directly at the backend, then returns to the frontend. On startup the frontend calls /api/v1/auth/me, which registers / updates the logged-in user.

   If you prefer not to change this line yet, after Google redirects you to the existing login-success JSON, manually open http://localhost:5173 again.

3. Keep the scheduler setting you tested. Enable sync manually if the user grants Google permission and chooses to enable it. The UI does not initiate scans automatically.

4. Restart Spring Boot. Do not disable CSRF or enable unrestricted CORS. The Vite dev proxy keeps application requests on the frontend browser origin; session cookies are scoped to localhost, not to a port. This setup assumes ordinary localhost session cookies, not cross-site/production cookie settings.

## 3. Run the frontend

Extract the ZIP next to your existing backend and ai-service directories. Open a terminal in the finpilot-web folder.

```bash
node --version
npm ci
cp .env.example .env.local
npm run dev
```

Open **http://localhost:5173** in Chrome. Use the backend's existing Google OAuth account. If your browser has an active localhost session you may go straight to the dashboard.

To check the frontend build:

```bash
npm run build
```

## 4. What is connected

- Google session login via /oauth2/authorization/google
- User profile via /api/v1/auth/me
- Dashboard summary/categories/monthly trend/recent transactions/sync status
- Month selection, graphs from real API data, transaction search and debit/credit filter (up to 100 recent confirmed transactions)
- Gmail enable, disable, reconnect and Sync Now via the existing local-only endpoints
- POST logout protected with session CSRF
- Honest empty states: pending items do not enter totals until approved.

There is no fake demo mode and no storage of financial data in browser localStorage. If a request fails, the application displays an error rather than zero-balancing the account.

## 5. Next integration

The pending transaction approval/edit/reject UI and separate admin portal are not yet connected; their exact existing backend routes and request DTOs must be supplied first. This release is a local frontend only, not a deployed site. The review count is visible in the overview; complete reviews using your existing backend workflow. Reconnect Google if the persisted grant is invalid. The `local` profile is required for sync actions and the provided CSRF endpoint. For production, separate local test controllers from stable authenticated APIs, serve the UI and API on a single HTTPS origin, and review Google restricted-scope requirements and data handling before deploying.

## Troubleshooting

- **Login opens a JSON page:** either make the success URL change in step 2 or return to localhost:5173 manually.
- **Expected JSON / 502:** start Spring Boot, verify port 8080, and use localhost rather than 127.0.0.1 for the browser.
- **403 on Sync Now or logout:** confirm the CSRF controller was copied and `local` profile is active. Do not switch off CSRF.
- **Enable sync fails / 409:** click Reconnect Google, grant Gmail permission, and enable sync again.
- **Empty charts:** if all real transactions are still pending, that is correct. Approve a verified real transaction and reload.
- **Vite port conflict:** the app deliberately uses port 5173 so the login redirect is predictable; stop the other service before retrying.
