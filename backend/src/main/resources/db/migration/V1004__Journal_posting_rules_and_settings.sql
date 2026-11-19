-- Automatic postings: which GL accounts each kind of system transaction debits and credits.
-- Account codes are resolved against gl_accounts when a transaction is posted, so the
-- accountants can change a rule at any time without a code change.

CREATE TABLE IF NOT EXISTS gl_posting_rules (
  rule_key VARCHAR(40) NOT NULL PRIMARY KEY,
  label VARCHAR(150) NOT NULL,
  debit_code VARCHAR(30) NOT NULL,
  credit_code VARCHAR(30) NOT NULL,
  enabled TINYINT(1) NOT NULL DEFAULT 1,
  sort_order INT NOT NULL DEFAULT 100
);

-- {LOAN} = the loan account of the loan's product (see gl_loan_product_accounts)
INSERT IGNORE INTO gl_posting_rules (rule_key, label, debit_code, credit_code, enabled, sort_order) VALUES
('DEPOSIT_SAVINGS',    'Savings / deposit received',           '1301', '2001', 1, 10),
('DEPOSIT_SHARES',     'Share capital received',               '1301', '3001', 1, 20),
('DEPOSIT_OTHER',      'Other contribution received',          '1301', '2001', 1, 30),
('WITHDRAWAL_SAVINGS', 'Savings withdrawn',                    '2001', '1301', 1, 40),
('WITHDRAWAL_SHARES',  'Share capital refunded',               '3001', '1301', 1, 50),
('WITHDRAWAL_OTHER',   'Other contribution withdrawn',         '2001', '1301', 1, 60),
('SHARE_TRANSFER_OUT', 'Share transfer - giving member',       '3001', '2199', 1, 70),
('SHARE_TRANSFER_IN',  'Share transfer - receiving member',    '2199', '3001', 1, 80),
('LOAN_DISBURSEMENT',  'Loan disbursed to member',             '{LOAN}', '1301', 1, 90),
('LOAN_REPAYMENT',     'Loan repayment received (total)',      '1301', '{LOAN}', 1, 100),
('LOAN_INTEREST',      'Interest portion of a repayment',      '{LOAN}', '4002', 1, 110),
('LOAN_DEFAULT_DEBIT', 'Guarantor savings used for a default', '2001', '{LOAN}', 1, 120),
('ENTRANCE_FEE',       'Entrance fee',                         '1301', '4001', 1, 130),
('BANK_CHARGE',        'Bank charge',                          '5302', '1301', 1, 140),
-- used when the loan product has no account of its own (the debit_code is the account)
('LOAN_DEFAULT_ACCOUNT','Loan account used when the product has none', '1201', '1201', 1, 150);

CREATE TABLE IF NOT EXISTS gl_loan_product_accounts (
  loan_product_id BIGINT NOT NULL PRIMARY KEY,
  gl_code VARCHAR(30) NOT NULL
);

CREATE TABLE IF NOT EXISTS journal_settings (
  setting_key VARCHAR(60) NOT NULL PRIMARY KEY,
  setting_value VARCHAR(255) NOT NULL DEFAULT ''
);

INSERT IGNORE INTO journal_settings (setting_key, setting_value) VALUES
('approver_roles', 'ADMIN,TREASURER'),   -- who may approve/reject (never the creator)
('locked_through', '');                  -- entries dated on or before this date are refused (period close)
