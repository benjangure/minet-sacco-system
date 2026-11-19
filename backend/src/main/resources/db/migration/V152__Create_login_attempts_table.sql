-- Migration V152: Create login attempts table for account lockout mechanism

CREATE TABLE IF NOT EXISTS login_attempts (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    username VARCHAR(50) NOT NULL,
    attempt_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    success BOOLEAN DEFAULT FALSE,
    ip_address VARCHAR(45),
    user_agent VARCHAR(500),
    failure_reason VARCHAR(255),
    
    INDEX idx_user_id (user_id),
    INDEX idx_username (username),
    INDEX idx_attempt_time (attempt_time),
    INDEX idx_success (success),
    INDEX idx_user_attempts (user_id, attempt_time),
    
    CONSTRAINT fk_login_attempts_user FOREIGN KEY (user_id) 
        REFERENCES users(id) ON DELETE CASCADE
);

-- Add comment
ALTER TABLE login_attempts COMMENT = 'Tracks login attempts for security auditing and account lockout mechanism';

-- Add account_locked and locked_until fields to users table
ALTER TABLE users 
ADD COLUMN IF NOT EXISTS account_locked BOOLEAN DEFAULT FALSE,
ADD COLUMN IF NOT EXISTS locked_until TIMESTAMP NULL,
ADD COLUMN IF NOT EXISTS failed_login_attempts INT DEFAULT 0;

-- Create indexes if they don't exist
CREATE INDEX IF NOT EXISTS idx_account_locked ON users(account_locked);
CREATE INDEX IF NOT EXISTS idx_locked_until ON users(locked_until);
