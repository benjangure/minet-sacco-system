-- A negative loan balance in a migration file (the member has paid MORE than the loan owed) is not a loan:
-- it is money the sacco owes the member. It is imported as a held overpayment, posted as an opening balance
-- (Dr Opening balance equity 2900, Cr Loan overpayments payable 2107), like the other opening balances.

SET @s = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE loan_migration_items ADD COLUMN overpayment_id BIGINT NULL', 'SELECT 1')
          FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'loan_migration_items' AND COLUMN_NAME = 'overpayment_id');
PREPARE st FROM @s; EXECUTE st; DEALLOCATE PREPARE st;

INSERT IGNORE INTO gl_posting_rules (rule_key, label, debit_code, credit_code, enabled, sort_order) VALUES
('OPENING_OVERPAYMENT', 'Opening loan overpayment (negative loan balance migrated as money owed to the member)', '2900', '2107', 1, 110);
