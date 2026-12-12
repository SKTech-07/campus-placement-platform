CREATE TABLE drives (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(150) NOT NULL,
    description TEXT,
    start_date DATE NOT NULL,
    end_date DATE NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'ACTIVE', 'CLOSED')),
    created_by BIGINT NOT NULL,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    CHECK (end_date >= start_date),
    INDEX ix_drive_status (status),
    FOREIGN KEY (created_by) REFERENCES users (id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE job_postings (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    company_id BIGINT NOT NULL,
    drive_id BIGINT,
    title VARCHAR(150) NOT NULL,
    job_role VARCHAR(100) NOT NULL,
    description TEXT NOT NULL,
    required_skills TEXT,
    employment_type VARCHAR(20) NOT NULL CHECK (employment_type IN ('FULL_TIME', 'INTERNSHIP', 'PART_TIME', 'CONTRACT')),
    location VARCHAR(150) NOT NULL,
    salary_min DECIMAL(12,2) CHECK (salary_min >= 0),
    salary_max DECIMAL(12,2) CHECK (salary_max >= 0),
    salary_period VARCHAR(10) NULL CHECK (salary_period IN ('YEARLY', 'MONTHLY')),
    min_cgpa DECIMAL(4,2) CHECK (min_cgpa BETWEEN 0 AND 10),
    min_tenth_percentage DECIMAL(5,2) CHECK (min_tenth_percentage BETWEEN 0 AND 100),
    min_twelfth_percentage DECIMAL(5,2) CHECK (min_twelfth_percentage BETWEEN 0 AND 100),
    max_active_backlogs SMALLINT CHECK (max_active_backlogs >= 0),
    graduation_year SMALLINT,
    application_deadline DATETIME(3) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'PUBLISHED', 'CLOSED', 'CANCELLED')),
    published_at DATETIME(3),
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    CHECK (salary_min <= salary_max),
    CHECK ((salary_period IS NULL) = (salary_min IS NULL AND salary_max IS NULL)),
    CHECK (status = 'CANCELLED' OR ((status = 'DRAFT') = (published_at IS NULL))),
    INDEX ix_jobs_status_deadline (status, application_deadline),
    INDEX ix_jobs_company_status (company_id, status),
    FOREIGN KEY (company_id) REFERENCES companies (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    FOREIGN KEY (drive_id) REFERENCES drives (id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE job_eligible_departments (
    job_id BIGINT NOT NULL,
    department_id BIGINT NOT NULL,
    PRIMARY KEY (job_id, department_id),
    FOREIGN KEY (job_id) REFERENCES job_postings (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    FOREIGN KEY (department_id) REFERENCES departments (id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE resumes (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    student_id BIGINT NOT NULL,
    original_file_name VARCHAR(255) NOT NULL,
    storage_key VARCHAR(500) NOT NULL UNIQUE,
    content_type VARCHAR(100) NOT NULL CHECK (content_type = 'application/pdf'),
    size_bytes BIGINT NOT NULL CHECK (size_bytes BETWEEN 1 AND 5242880),
    is_default BOOLEAN NOT NULL DEFAULT FALSE CHECK (is_default IN (0, 1)),
    default_marker TINYINT GENERATED ALWAYS AS (CASE WHEN is_default THEN 1 ELSE NULL END) STORED,
    uploaded_at DATETIME(3) NOT NULL,
    UNIQUE (id, student_id),
    UNIQUE (student_id, default_marker),
    FOREIGN KEY (student_id) REFERENCES student_profiles (id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
