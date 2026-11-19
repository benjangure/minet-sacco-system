-- Optional per-row date on bulk contribution uploads (blank = the day it is processed)
ALTER TABLE bulk_transaction_items ADD COLUMN transaction_date DATE NULL;
