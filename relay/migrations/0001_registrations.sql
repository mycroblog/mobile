-- The registrations of the push relay (ADR-0005 §5): one per account subscription of a device. It keeps only what
-- ADR-0005 §2 allows: the device token, the sender, and the times. Times are Unix seconds.
CREATE TABLE registrations (
  -- The opaque registration ID that the endpoint URL holds.
  id TEXT PRIMARY KEY,
  -- SHA-256 of the bearer secret the device changes its registration with, base64url.
  secret_hash TEXT NOT NULL,
  platform TEXT NOT NULL CHECK (platform IN ('apns', 'fcm')),
  token TEXT NOT NULL,
  -- The VAPID public key of the account's server (uncompressed P-256, base64url); until it is set, pushes are refused.
  vapid_key TEXT,
  created_at INTEGER NOT NULL,
  -- When APNs or FCM reported the token gone; pushes are then answered 410 until the device sets a new token.
  ended_at INTEGER,
  last_push_at INTEGER,
  -- The sender of the last push: the "sub" claim of its VAPID token, when it gave one.
  last_sender TEXT
);
