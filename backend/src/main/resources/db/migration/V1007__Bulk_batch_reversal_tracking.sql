-- Everything needed to reverse a bulk upload exactly. Each ALTER only runs when the column is missing,
-- so the migration is safe even if someone already added a column by hand.

SET @s = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE bulk_member_items ADD COLUMN reversal_snapshot TEXT NULL', 'SELECT 1')
          FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bulk_member_items' AND COLUMN_NAME = 'reversal_snapshot');
PREPARE st FROM @s; EXECUTE st; DEALLOCATE PREPARE st;

SET @s = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE bulk_transaction_items ADD COLUMN reversal_snapshot TEXT NULL', 'SELECT 1')
          FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bulk_transaction_items' AND COLUMN_NAME = 'reversal_snapshot');
PREPARE st FROM @s; EXECUTE st; DEALLOCATE PREPARE st;

SET @s = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE bulk_batches ADD COLUMN reversed_at DATETIME NULL', 'SELECT 1')
          FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bulk_batches' AND COLUMN_NAME = 'reversed_at');
PREPARE st FROM @s; EXECUTE st; DEALLOCATE PREPARE st;

SET @s = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE bulk_batches ADD COLUMN reversed_by VARCHAR(100) NULL', 'SELECT 1')
          FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bulk_batches' AND COLUMN_NAME = 'reversed_by');
PREPARE st FROM @s; EXECUTE st; DEALLOCATE PREPARE st;

SET @s = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE bulk_batches ADD COLUMN reversal_reason VARCHAR(500) NULL', 'SELECT 1')
          FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'bulk_batches' AND COLUMN_NAME = 'reversal_reason');
PREPARE st FROM @s; EXECUTE st; DEALLOCATE PREPARE st;
