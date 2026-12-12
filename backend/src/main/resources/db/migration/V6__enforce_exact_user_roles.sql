-- Compare stored bytes so role names match Java enum constants exactly.
ALTER TABLE users ADD CONSTRAINT ck_users_role_exact
    CHECK (CAST(role AS BINARY) IN ('STUDENT', 'RECRUITER', 'ADMIN'));
