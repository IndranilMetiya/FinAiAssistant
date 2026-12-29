-- Gmail is an option that an administrator switches on per user. People who already connected it keep it.
ALTER TABLE app_users ADD COLUMN gmail_allowed BOOLEAN NOT NULL DEFAULT FALSE;
UPDATE app_users SET gmail_allowed = TRUE WHERE id IN (SELECT user_id FROM gmail_connections);
