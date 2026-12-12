CREATE TABLE users (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    full_name VARCHAR(120) NOT NULL,
    email VARCHAR(150) NOT NULL UNIQUE CHECK (BINARY email = BINARY LOWER(email)),
    password_hash VARCHAR(255) NOT NULL,
    role VARCHAR(20) NOT NULL CHECK (role IN ('STUDENT', 'RECRUITER', 'ADMIN')),
    active BOOLEAN NOT NULL DEFAULT TRUE CHECK (active IN (0, 1)),
    must_change_password BOOLEAN NOT NULL DEFAULT FALSE CHECK (must_change_password IN (0, 1)),
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE refresh_tokens (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    token_hash CHAR(64) NOT NULL UNIQUE,
    expires_at DATETIME(3) NOT NULL,
    revoked_at DATETIME(3),
    revoked_reason VARCHAR(20) NULL CHECK (revoked_reason IN ('ROTATED', 'LOGOUT', 'PASSWORD_CHANGE', 'DEACTIVATED', 'REUSE_DETECTED')),
    created_at DATETIME(3) NOT NULL,
    CHECK ((revoked_at IS NULL) = (revoked_reason IS NULL)),
    INDEX ix_tokens_user_revoked (user_id, revoked_at),
    FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE student_profiles (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL UNIQUE,
    registration_number VARCHAR(50) NOT NULL UNIQUE,
    phone VARCHAR(15),
    department_id BIGINT,
    degree VARCHAR(100),
    graduation_year SMALLINT,
    cgpa DECIMAL(4,2) CHECK (cgpa BETWEEN 0 AND 10),
    tenth_percentage DECIMAL(5,2) CHECK (tenth_percentage BETWEEN 0 AND 100),
    twelfth_percentage DECIMAL(5,2) CHECK (twelfth_percentage BETWEEN 0 AND 100),
    active_backlogs SMALLINT CHECK (active_backlogs >= 0),
    skills TEXT,
    academic_verified BOOLEAN NOT NULL DEFAULT FALSE CHECK (academic_verified IN (0, 1)),
    verified_at DATETIME(3),
    verified_by BIGINT,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    CHECK (academic_verified = (verified_at IS NOT NULL) AND academic_verified = (verified_by IS NOT NULL)),
    FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    FOREIGN KEY (department_id) REFERENCES departments (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    FOREIGN KEY (verified_by) REFERENCES users (id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE companies (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    recruiter_user_id BIGINT NOT NULL UNIQUE,
    company_name VARCHAR(150) NOT NULL UNIQUE,
    company_email VARCHAR(150) NOT NULL,
    contact_phone VARCHAR(15) NOT NULL,
    website VARCHAR(255),
    industry VARCHAR(100) NOT NULL,
    description TEXT,
    approval_status VARCHAR(20) NOT NULL DEFAULT 'PENDING' CHECK (approval_status IN ('PENDING', 'APPROVED', 'REJECTED')),
    rejection_reason VARCHAR(500),
    reviewed_by BIGINT,
    reviewed_at DATETIME(3),
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    CHECK ((approval_status = 'PENDING') = (reviewed_by IS NULL)
       AND (approval_status = 'PENDING') = (reviewed_at IS NULL)),
    CHECK ((approval_status = 'REJECTED' AND rejection_reason IS NOT NULL AND CHAR_LENGTH(TRIM(rejection_reason)) > 0)
        OR (approval_status <> 'REJECTED' AND rejection_reason IS NULL)),
    INDEX ix_company_approval (approval_status),
    FOREIGN KEY (recruiter_user_id) REFERENCES users (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    FOREIGN KEY (reviewed_by) REFERENCES users (id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
