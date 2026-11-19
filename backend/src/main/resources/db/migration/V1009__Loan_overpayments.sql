-- Loan overpayments: money received on a loan beyond what was owed. It is NOT a negative loan: it is held as a
-- liability to the member ("Loan overpayments payable", 2107) until the treasurer refunds it (the default) or,
-- at the member's request, moves it to the member's savings.

CREATE TABLE IF NOT EXISTS loan_overpayments (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  member_id BIGINT NOT NULL,
  loan_id BIGINT NULL,
  loan_number VARCHAR(50) NULL,
  amount DECIMAL(19,2) NOT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'HELD',          -- HELD | REFUNDED | MOVED_TO_SAVINGS
  source VARCHAR(30) NOT NULL DEFAULT 'REPAYMENT',     -- REPAYMENT | BULK_UPLOAD | MANUAL
  note VARCHAR(500) NULL,
  received_date DATE NOT NULL,
  created_by BIGINT NULL,
  created_at DATETIME NOT NULL,
  settled_by BIGINT NULL,
  settled_at DATETIME NULL,
  settlement_note VARCHAR(500) NULL,
  savings_transaction_id BIGINT NULL,
  INDEX idx_lo_member (member_id),
  INDEX idx_lo_status (status)
);

-- The ledger account that holds what the sacco owes the member (only added if missing)
INSERT INTO gl_accounts (code, name, account_type, balance_calculation_type, calculation_config,
                         is_active, display_order, created_at, updated_at, normal_balance, section_label, period_sensitive)
SELECT '2107', 'Loan overpayments payable', 'LIABILITY', 'MANUAL_ENTRY', JSON_OBJECT('type','manual'),
       1, 609, NOW(), NOW(), 'CREDIT', 'Payables and accrued expenses', 0
FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM gl_accounts WHERE code = '2107');

-- What each step debits and credits (the accountants can change these in GL Configuration)
INSERT IGNORE INTO gl_posting_rules (rule_key, label, debit_code, credit_code, enabled, sort_order) VALUES
('LOAN_OVERPAYMENT',       'Loan overpayment received (held for the member)',                    '1301', '2107', 1, 106),
('OVERPAYMENT_RECLASS',    'Loan overpayment already on the loan account: move it to payable',   '{LOAN}', '2107', 1, 107),
('OVERPAYMENT_REFUND',     'Loan overpayment refunded to the member',                            '2107', '1301', 1, 108),
('OVERPAYMENT_TO_SAVINGS', 'Loan overpayment moved to the member''s savings',                    '2107', '2001', 1, 109);
