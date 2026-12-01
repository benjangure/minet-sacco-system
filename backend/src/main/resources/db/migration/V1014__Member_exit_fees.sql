-- Member exit settlement: exit type, fee percentage and the amounts actually settled.
ALTER TABLE member_exits ADD COLUMN IF NOT EXISTS exit_type VARCHAR(40) NULL;
ALTER TABLE member_exits ADD COLUMN IF NOT EXISTS fee_rate DECIMAL(6,3) NULL;
ALTER TABLE member_exits ADD COLUMN IF NOT EXISTS exit_fee DECIMAL(19,2) NULL;
ALTER TABLE member_exits ADD COLUMN IF NOT EXISTS deposit_required DECIMAL(19,2) NULL;
ALTER TABLE member_exits ADD COLUMN IF NOT EXISTS deposit_received DECIMAL(19,2) NULL;
ALTER TABLE member_exits ADD COLUMN IF NOT EXISTS other_refund DECIMAL(19,2) NULL;

-- Default exit fee, as a percentage of the outstanding loan. The treasurer can change these on screen.
INSERT IGNORE INTO journal_settings (setting_key, setting_value) VALUES
('exit_fee_stay_pct', '5'),
('exit_fee_leave_pct', '1');
