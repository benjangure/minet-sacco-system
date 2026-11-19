-- HR login name (e.g. "wakaee") learned the first time a member signs in through the HR API.
-- Lets members afterwards sign in with their Employee ID (payroll number) alone.
ALTER TABLE members ADD COLUMN hr_username VARCHAR(100) NULL;
CREATE INDEX idx_members_hr_username ON members (hr_username);
