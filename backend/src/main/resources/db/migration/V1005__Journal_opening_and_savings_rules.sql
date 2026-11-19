-- More automatic posting rules found in the money-flow audit.
-- 2900 is a suspense account: opening balances loaded through member records debit/credit it,
-- and the accountants' opening journal entry takes the other side, so it nets to zero.

INSERT IGNORE INTO gl_posting_rules (rule_key, label, debit_code, credit_code, enabled, sort_order) VALUES
('OPENING_DEPOSIT',        'Opening member savings (migration / opening balance)', '2900', '2001', 1, 15),
('OPENING_SHARES',         'Opening share capital (migration / opening balance)',  '2900', '3001', 1, 25),
('OPENING_LOAN',           'Opening loan balance (migrated loan, no cash paid)',   '{LOAN}', '2900', 1, 95),
('SHARE_CAPITAL_ON_JOIN',  'Share capital paid by a newly added member',           '1301', '3001', 1, 26),
('LOAN_REPAYMENT_SAVINGS', 'Loan repaid by deducting from the member savings',     '2001', '{LOAN}', 1, 105);
