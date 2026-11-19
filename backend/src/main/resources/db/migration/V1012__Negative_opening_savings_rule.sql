-- A member whose savings start BELOW zero (a negative opening balance in a registration upload) is booked as the
-- mirror of an opening deposit: debit member deposits, credit opening balance equity.
INSERT IGNORE INTO gl_posting_rules (rule_key, label, debit_code, credit_code, enabled, sort_order) VALUES
('OPENING_DEPOSIT_NEG', 'Opening member savings - NEGATIVE balance (member starts below zero)', '2001', '2900', 1, 16);
