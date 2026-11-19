-- Double-entry journal: every posting is a balanced set of debit/credit lines.
-- Posted (APPROVED) entries are never edited or deleted; mistakes are corrected by a reversing entry.

CREATE TABLE IF NOT EXISTS journal_entries (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  entry_number VARCHAR(30) NULL UNIQUE,
  entry_date DATE NOT NULL,
  description VARCHAR(500) NOT NULL,
  reference VARCHAR(100) NULL,
  source_type VARCHAR(40) NOT NULL DEFAULT 'MANUAL',
  source_id VARCHAR(60) NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
  total_amount DECIMAL(19,2) NOT NULL,
  reverses_entry_id BIGINT NULL,
  reversed_by_entry_id BIGINT NULL,
  created_by BIGINT NOT NULL,
  created_at DATETIME NOT NULL,
  approved_by BIGINT NULL,
  approved_at DATETIME NULL,
  rejection_reason VARCHAR(500) NULL,
  INDEX idx_je_status (status),
  INDEX idx_je_date (entry_date),
  INDEX idx_je_source (source_type, source_id)
);

CREATE TABLE IF NOT EXISTS journal_lines (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  journal_entry_id BIGINT NOT NULL,
  line_no INT NOT NULL,
  gl_account_id INT NOT NULL,
  debit DECIMAL(19,2) NOT NULL DEFAULT 0.00,
  credit DECIMAL(19,2) NOT NULL DEFAULT 0.00,
  narration VARCHAR(255) NULL,
  member_id BIGINT NULL,
  CONSTRAINT fk_jl_entry FOREIGN KEY (journal_entry_id) REFERENCES journal_entries(id),
  CONSTRAINT fk_jl_account FOREIGN KEY (gl_account_id) REFERENCES gl_accounts(id),
  CONSTRAINT chk_jl_one_side CHECK ((debit > 0 AND credit = 0) OR (credit > 0 AND debit = 0)),
  INDEX idx_jl_account (gl_account_id),
  INDEX idx_jl_member (member_id)
);

-- History of every step (created, approved, rejected, reversed) for the money trail.
CREATE TABLE IF NOT EXISTS journal_entry_history (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  journal_entry_id BIGINT NOT NULL,
  action VARCHAR(30) NOT NULL,
  actor_id BIGINT NOT NULL,
  actor_name VARCHAR(150) NULL,
  note VARCHAR(500) NULL,
  created_at DATETIME NOT NULL,
  INDEX idx_jh_entry (journal_entry_id)
);
