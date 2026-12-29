-- A signed-in phone app uses the same revocable tokens as SMS devices. An SMS token still only sends messages.
ALTER TABLE device_tokens ADD COLUMN kind VARCHAR(8) NOT NULL DEFAULT 'SMS'
    CONSTRAINT ck_device_tokens_kind CHECK (kind IN ('SMS', 'APP'));

-- One-time codes that carry a finished Google sign-in from the phone's browser to the app.
CREATE TABLE app_sign_ins (
    code_hash VARCHAR(64) PRIMARY KEY,
    owner_key VARCHAR(512) NOT NULL REFERENCES app_users(owner_key) ON DELETE CASCADE,
    challenge VARCHAR(64) NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL
);
