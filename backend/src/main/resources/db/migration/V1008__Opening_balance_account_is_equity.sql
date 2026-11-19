-- Account 2900 holds the opening member balances until the accountants post the real assets behind them
-- (bank, money market funds, investments, loan book). It is not a liability the sacco owes anyone, and it
-- carries a debit balance, so it is shown as equity ("Opening balance equity") instead of a liability.
-- Only the label and grouping change - no amounts and no postings. Safe to run more than once.
UPDATE gl_accounts
   SET name = 'Opening balance equity (to be cleared)',
       account_type = 'EQUITY'
 WHERE code = '2900'
   AND (account_type <> 'EQUITY' OR name <> 'Opening balance equity (to be cleared)');
