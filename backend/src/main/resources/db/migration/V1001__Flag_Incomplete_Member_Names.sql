-- V1001: Flag members whose full_name appears incomplete (single word / no space)
-- These are members added through the UI between V146 and V1001 where only
-- the first name was stored in full_name due to the lastName setter being a no-op.
--
-- This migration adds a nullable flag column so admins can identify and fix
-- affected records via the Member edit dialog in the admin UI.
--
-- NOTE: The last_name column was dropped by V146 so names cannot be auto-recovered.
--       Affected members must be corrected manually through the edit dialog.

-- Step 1: Add a flag column to mark records needing review (safe if already exists)
SET @col_exists = (
    SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'members'
      AND COLUMN_NAME = 'name_needs_review'
);

SET @sql = IF(@col_exists = 0,
    'ALTER TABLE members ADD COLUMN name_needs_review TINYINT(1) NOT NULL DEFAULT 0 COMMENT ''1 = full_name may be incomplete; admin should verify/correct via edit dialog''',
    'SELECT "Column name_needs_review already exists" AS message'
);
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- Step 2: Mark members whose full_name has no space (likely only a first name stored)
--         Exclude members whose name is intentionally a single word (rare but possible)
--         by also checking that first_name equals full_name (no last name was ever merged in)
UPDATE members
SET name_needs_review = 1
WHERE full_name NOT LIKE '% %'        -- no space = single word
  AND (first_name = full_name OR first_name IS NULL)  -- first_name column matches, meaning lastName was never combined
  AND id > 0;

-- Step 3: Add index on the flag for efficient admin queries
SET @index_exists = (
    SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'members'
      AND INDEX_NAME = 'idx_members_name_needs_review'
);

SET @sql = IF(@index_exists = 0,
    'CREATE INDEX idx_members_name_needs_review ON members(name_needs_review)',
    'SELECT "Index already exists" AS message'
);
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- To see all affected members, run:
-- SELECT id, member_number, employee_id, full_name, first_name, email FROM members WHERE name_needs_review = 1;
-- To clear the flag after fixing a member:
-- UPDATE members SET name_needs_review = 0 WHERE id = <id>;
