-- Reversed uploads set their batch and rows to status REVERSED; the original CHECK constraints did not allow it.
-- Drop those status CHECKs (idempotent: only drops what exists).
SET @sql = (SELECT IF(COUNT(*) > 0, 'ALTER TABLE bulk_transaction_items DROP CONSTRAINT chk_item_status', 'SELECT 1')
            FROM information_schema.table_constraints
            WHERE table_schema = DATABASE() AND table_name = 'bulk_transaction_items'
              AND constraint_type = 'CHECK' AND constraint_name = 'chk_item_status');
PREPARE st FROM @sql;
EXECUTE st;
DEALLOCATE PREPARE st;

SET @sql = (SELECT IF(COUNT(*) > 0, 'ALTER TABLE bulk_batches DROP CONSTRAINT chk_batch_status', 'SELECT 1')
            FROM information_schema.table_constraints
            WHERE table_schema = DATABASE() AND table_name = 'bulk_batches'
              AND constraint_type = 'CHECK' AND constraint_name = 'chk_batch_status');
PREPARE st FROM @sql;
EXECUTE st;
DEALLOCATE PREPARE st;
