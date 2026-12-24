-- The applications to test the betas (ADR-0014 §2, §5). A row goes when the person is invited or rejected, or after 90
-- days. Times are Unix seconds.
CREATE TABLE applications (
  id TEXT PRIMARY KEY,
  email TEXT NOT NULL COLLATE NOCASE,
  platform TEXT NOT NULL CHECK (platform IN ('ios', 'android')),
  created_at INTEGER NOT NULL,
  -- When a person accepted it. It stays only while the invitation has not worked.
  accepted_at INTEGER,
  -- Why the last invitation did not work.
  failure TEXT,
  UNIQUE (email, platform)
);
