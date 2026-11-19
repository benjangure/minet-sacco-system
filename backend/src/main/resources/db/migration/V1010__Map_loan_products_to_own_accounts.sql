-- Each loan type gets its own ledger account, so the trial balance shows Normal loan, Emergency loan 1 and
-- Emergency loan 2 on separate lines. Only products that are not mapped yet are touched (INSERT IGNORE),
-- and only when the ledger account exists, so a mapping chosen by the accountants is never overwritten.

INSERT IGNORE INTO gl_loan_product_accounts (loan_product_id, gl_code)
SELECT p.id, '1201' FROM loan_products p
 WHERE LOWER(TRIM(p.name)) = 'normal loan'
   AND EXISTS (SELECT 1 FROM gl_accounts WHERE code = '1201');

INSERT IGNORE INTO gl_loan_product_accounts (loan_product_id, gl_code)
SELECT p.id, '1202' FROM loan_products p
 WHERE LOWER(TRIM(p.name)) = 'emergency loan 1'
   AND EXISTS (SELECT 1 FROM gl_accounts WHERE code = '1202');

INSERT IGNORE INTO gl_loan_product_accounts (loan_product_id, gl_code)
SELECT p.id, '1203' FROM loan_products p
 WHERE LOWER(TRIM(p.name)) = 'emergency loan 2'
   AND EXISTS (SELECT 1 FROM gl_accounts WHERE code = '1203');
