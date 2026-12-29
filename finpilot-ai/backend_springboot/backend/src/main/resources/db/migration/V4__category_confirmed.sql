-- Additive only. Marks payments whose category the user saved themselves, so that
-- a later choice for the same person or store never changes them.
ALTER TABLE pending_transactions
    ADD COLUMN category_confirmed BOOLEAN NOT NULL DEFAULT FALSE;

-- Earlier edits were not recorded. Treat any changed, categorized row as the user's own choice.
UPDATE pending_transactions SET category_confirmed = TRUE
WHERE COALESCE(version, 0) > 0 AND category <> 'UNCATEGORIZED';
