CREATE TABLE applications (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    student_id BIGINT NOT NULL,
    job_id BIGINT NOT NULL,
    resume_id BIGINT NOT NULL,
    status VARCHAR(30) NOT NULL DEFAULT 'APPLIED' CHECK (status IN ('APPLIED', 'UNDER_REVIEW', 'SHORTLISTED', 'REJECTED', 'INTERVIEW_SCHEDULED', 'SELECTED', 'NOT_SELECTED', 'WITHDRAWN')),
    version BIGINT NOT NULL DEFAULT 0,
    applied_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    UNIQUE (student_id, job_id),
    INDEX ix_applications_job_status (job_id, status),
    INDEX ix_applications_student_applied (student_id, applied_at),
    FOREIGN KEY (student_id) REFERENCES student_profiles (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    FOREIGN KEY (job_id) REFERENCES job_postings (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    FOREIGN KEY (resume_id, student_id) REFERENCES resumes (id, student_id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE application_status_history (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    application_id BIGINT NOT NULL,
    from_status VARCHAR(30) NULL CHECK (from_status IN ('APPLIED', 'UNDER_REVIEW', 'SHORTLISTED', 'REJECTED', 'INTERVIEW_SCHEDULED', 'SELECTED', 'NOT_SELECTED', 'WITHDRAWN')),
    to_status VARCHAR(30) NOT NULL CHECK (to_status IN ('APPLIED', 'UNDER_REVIEW', 'SHORTLISTED', 'REJECTED', 'INTERVIEW_SCHEDULED', 'SELECTED', 'NOT_SELECTED', 'WITHDRAWN')),
    changed_by BIGINT,
    note VARCHAR(500),
    changed_at DATETIME(3) NOT NULL,
    CHECK ((from_status IS NULL) = (to_status = 'APPLIED')),
    CHECK (from_status IS NOT NULL OR changed_by IS NOT NULL),
    INDEX ix_history_timeline (application_id, changed_at),
    FOREIGN KEY (application_id) REFERENCES applications (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    FOREIGN KEY (changed_by) REFERENCES users (id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE interviews (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    application_id BIGINT NOT NULL,
    round_number SMALLINT NOT NULL CHECK (round_number >= 1),
    round_name VARCHAR(100) NOT NULL,
    scheduled_at DATETIME(3) NOT NULL,
    duration_minutes SMALLINT NOT NULL DEFAULT 60 CHECK (duration_minutes BETWEEN 15 AND 480),
    mode VARCHAR(10) NOT NULL CHECK (mode IN ('ONLINE', 'OFFLINE')),
    meeting_link VARCHAR(500),
    venue VARCHAR(255),
    status VARCHAR(20) NOT NULL DEFAULT 'SCHEDULED' CHECK (status IN ('SCHEDULED', 'COMPLETED', 'CANCELLED', 'NO_SHOW')),
    created_by BIGINT NOT NULL,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    CHECK ((mode = 'ONLINE' AND meeting_link IS NOT NULL AND CHAR_LENGTH(TRIM(meeting_link)) > 0 AND venue IS NULL)
        OR (mode = 'OFFLINE' AND venue IS NOT NULL AND CHAR_LENGTH(TRIM(venue)) > 0 AND meeting_link IS NULL)),
    UNIQUE (application_id, round_number),
    INDEX ix_interviews_time (scheduled_at),
    INDEX ix_interviews_application_status (application_id, status),
    FOREIGN KEY (application_id) REFERENCES applications (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    FOREIGN KEY (created_by) REFERENCES users (id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE notifications (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    type VARCHAR(40) NOT NULL CHECK (type IN ('COMPANY_APPROVED', 'COMPANY_REJECTED', 'JOB_PUBLISHED', 'APPLICATION_SUBMITTED', 'APPLICATION_WITHDRAWN', 'APPLICATION_STATUS_CHANGED', 'INTERVIEW_SCHEDULED', 'INTERVIEW_RESCHEDULED', 'INTERVIEW_CANCELLED', 'DRIVE_CLOSED', 'JOB_CANCELLED')),
    message VARCHAR(500) NOT NULL,
    related_type VARCHAR(20) NULL CHECK (related_type IN ('JOB', 'APPLICATION', 'INTERVIEW', 'DRIVE', 'COMPANY')),
    related_id BIGINT,
    is_read BOOLEAN NOT NULL DEFAULT FALSE CHECK (is_read IN (0, 1)),
    created_at DATETIME(3) NOT NULL,
    CHECK ((related_type IS NULL) = (related_id IS NULL)),
    INDEX ix_notifications_unread (user_id, is_read, created_at),
    FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
