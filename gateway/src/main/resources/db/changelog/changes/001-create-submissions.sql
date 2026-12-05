--liquibase formatted sql

--changeset vyshbuild:001-create-submissions
CREATE TABLE submissions (
    id UUID NOT NULL PRIMARY KEY,
    student_id VARCHAR(128) NOT NULL,
    assignment_id VARCHAR(128) NOT NULL,
    submitted_at TIMESTAMP(9) WITH TIME ZONE NOT NULL,
    status VARCHAR(16) NOT NULL,
    artifact_id UUID,
    report_id UUID,
    version BIGINT NOT NULL,
    CONSTRAINT chk_submissions_student_nonblank CHECK (CHAR_LENGTH(TRIM(student_id)) > 0),
    CONSTRAINT chk_submissions_assignment_nonblank CHECK (CHAR_LENGTH(TRIM(assignment_id)) > 0),
    CONSTRAINT chk_submissions_version_nonnegative CHECK (version >= 0),
    CONSTRAINT chk_submissions_status CHECK (status IN ('RECEIVED', 'STORED', 'ANALYZING', 'COMPLETED', 'ERROR')),
    CONSTRAINT chk_submissions_state_references CHECK (
        (status = 'RECEIVED' AND artifact_id IS NULL AND report_id IS NULL)
        OR (status IN ('STORED', 'ANALYZING') AND artifact_id IS NOT NULL AND report_id IS NULL)
        OR (status = 'COMPLETED' AND artifact_id IS NOT NULL AND report_id IS NOT NULL)
        OR (status = 'ERROR' AND report_id IS NULL)
    )
);

CREATE INDEX idx_submissions_assignment_time_id ON submissions (assignment_id, submitted_at, id);

--rollback DROP TABLE submissions;
