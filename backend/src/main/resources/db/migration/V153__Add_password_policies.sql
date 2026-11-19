-- Migration V153: Add password expiration and rotation policies

-- Add password policy fields to users table
ALTER TABLE users 
ADD COLUMN IF NOT EXISTS password_changed_at TIMESTAMP NULL,
ADD COLUMN IF NOT EXISTS password_expires_at TIMESTAMP NULL,
ADD COLUMN IF NOT EXISTS password_expiration_warning_sent BOOLEAN DEFAULT FALSE;

-- Create index if it doesn't exist
CREATE INDEX IF NOT EXISTS idx_password_expires_at ON users(password_expires_at);

-- Create password history table to track password changes and prevent reuse
CREATE TABLE IF NOT EXISTS password_history (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    changed_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    changed_by_user_id BIGINT,
    
    INDEX idx_user_id (user_id),
    INDEX idx_changed_at (changed_at),
    
    CONSTRAINT fk_password_history_user FOREIGN KEY (user_id) 
        REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT fk_password_history_changed_by FOREIGN KEY (changed_by_user_id) 
        REFERENCES users(id) ON DELETE SET NULL
);

-- Add comment
ALTER TABLE password_history COMMENT = 'Tracks password change history to enforce password rotation policy and prevent reuse';

-- Create password policy settings table
CREATE TABLE IF NOT EXISTS password_policy_settings (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    setting_key VARCHAR(100) NOT NULL UNIQUE,
    setting_value VARCHAR(255) NOT NULL,
    description VARCHAR(500),
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    
    INDEX idx_setting_key (setting_key)
);

-- Add comment
ALTER TABLE password_policy_settings COMMENT = 'Stores configurable password policy settings';

-- Insert default password policy settings
INSERT IGNORE INTO password_policy_settings (setting_key, setting_value, description) VALUES
('PASSWORD_EXPIRATION_DAYS', '90', 'Number of days before password expires'),
('PASSWORD_HISTORY_COUNT', '5', 'Number of previous passwords to remember and prevent reuse'),
('PASSWORD_MIN_LENGTH', '8', 'Minimum password length'),
('PASSWORD_REQUIRE_UPPERCASE', 'true', 'Require at least one uppercase letter'),
('PASSWORD_REQUIRE_LOWERCASE', 'true', 'Require at least one lowercase letter'),
('PASSWORD_REQUIRE_NUMBER', 'true', 'Require at least one number'),
('PASSWORD_REQUIRE_SPECIAL_CHAR', 'true', 'Require at least one special character'),
('EXPIRATION_WARNING_DAYS', '14', 'Number of days before expiration to start warning users');
