-- Credit card statements can now be read.
ALTER TABLE statement_imports ADD COLUMN card BOOLEAN NOT NULL DEFAULT FALSE;

-- Emails that were refused only because they were card statements can be opened now.
-- The old check time makes the next sync try them again with the profile and saved passwords.
UPDATE statement_emails
SET status = 'PASSWORD_REQUIRED', dismissed_at = NULL, checked_at = TIMESTAMPTZ '2000-01-01 00:00:00+00'
WHERE status = 'CARD_STATEMENT';
