--liquibase formatted sql

--changeset vyshbuild:001-create-build-reports
CREATE TABLE build_reports (
    id UUID NOT NULL PRIMARY KEY,
    submission_id UUID NOT NULL,
    artifact_id UUID NOT NULL,
    student_id VARCHAR(128) NOT NULL,
    assignment_id VARCHAR(128) NOT NULL,
    completed_at TIMESTAMP(9) WITH TIME ZONE NOT NULL,
    status VARCHAR(16) NOT NULL,
    CONSTRAINT uq_build_reports_submission UNIQUE (submission_id),
    CONSTRAINT chk_build_reports_student_nonblank CHECK (CHAR_LENGTH(TRIM(student_id)) > 0),
    CONSTRAINT chk_build_reports_assignment_nonblank CHECK (CHAR_LENGTH(TRIM(assignment_id)) > 0),
    CONSTRAINT chk_build_reports_status CHECK (status IN ('PASSED', 'FAILED'))
);

CREATE TABLE report_checks (
    report_id UUID NOT NULL,
    check_order INTEGER NOT NULL,
    check_code VARCHAR(128) NOT NULL,
    status VARCHAR(16) NOT NULL,
    message VARCHAR(2000) NOT NULL,
    CONSTRAINT pk_report_checks PRIMARY KEY (report_id, check_order),
    CONSTRAINT fk_report_checks_report FOREIGN KEY (report_id) REFERENCES build_reports (id) ON DELETE CASCADE,
    CONSTRAINT uq_report_checks_code UNIQUE (report_id, check_code),
    CONSTRAINT chk_report_checks_order CHECK (check_order >= 0),
    CONSTRAINT chk_report_checks_code_nonblank CHECK (CHAR_LENGTH(TRIM(check_code)) > 0),
    CONSTRAINT chk_report_checks_message_nonblank CHECK (CHAR_LENGTH(TRIM(message)) > 0),
    CONSTRAINT chk_report_checks_status CHECK (status IN ('PASSED', 'FAILED', 'SKIPPED'))
);

CREATE INDEX idx_build_reports_assignment_time_id ON build_reports (assignment_id, completed_at, id);

--rollback DROP TABLE report_checks;
--rollback DROP TABLE build_reports;
