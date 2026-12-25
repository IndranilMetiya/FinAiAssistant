import React from "react";
import { createRoot } from "react-dom/client";
import App from "./App";
import AdminApp from "./AdminApp";
import { resolveAdminRoute } from "./admin-api";
import "./styles.css";
import "./admin.css";

const isAdmin = resolveAdminRoute();
if (isAdmin) document.title = "FinPilot | Admin";
createRoot(document.getElementById("root")!).render(
  <React.StrictMode>{isAdmin ? <AdminApp/> : <App/>}</React.StrictMode>
);
