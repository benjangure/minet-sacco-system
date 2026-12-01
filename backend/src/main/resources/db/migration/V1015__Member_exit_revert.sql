-- Reverting an approved member exit: what the exit changed, and who undid it and why.
ALTER TABLE member_exits ADD COLUMN IF NOT EXISTS settlement_snapshot LONGTEXT NULL;
ALTER TABLE member_exits ADD COLUMN IF NOT EXISTS reverted_by BIGINT NULL;
ALTER TABLE member_exits ADD COLUMN IF NOT EXISTS reverted_at DATETIME NULL;
ALTER TABLE member_exits ADD COLUMN IF NOT EXISTS revert_reason TEXT NULL;
