-- Migration V151: Create password reset tokens table for password reset functionality

CREATE TABLE IF NOT EXISTS password_reset_tokens (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    token VARCHAR(255) NOT NULL UNIQUE,
    token_hash VARCHAR(255) NOT NULL UNIQUE,
    reset_type ENUM('STAFF', 'MEMBER') NOT NULL,
    email_address VARCHAR(100) NOT NULL,
    is_used BOOLEAN DEFAULT FALSE,
    used_at TIMESTAMP NULL,
    expires_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    created_by BIGINT,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    
    INDEX idx_user_id (user_id),
    INDEX idx_token_hash (token_hash),
    INDEX idx_expires_at (expires_at),
    INDEX idx_reset_type (reset_type),
    INDEX idx_created_at (created_at),
    
    CONSTRAINT fk_password_reset_tokens_user FOREIGN KEY (user_id) 
        REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT fk_password_reset_tokens_created_by FOREIGN KEY (created_by) 
        REFERENCES users(id) ON DELETE SET NULL
);

-- Add comment
ALTER TABLE password_reset_tokens COMMENT = 'Stores password reset tokens for both staff and member portals with expiration and usage tracking';

-- Create index for finding active tokens by user and type (if not exists)
CREATE INDEX IF NOT EXISTS idx_active_tokens ON password_reset_tokens(user_id, reset_type, is_used, expires_at);
