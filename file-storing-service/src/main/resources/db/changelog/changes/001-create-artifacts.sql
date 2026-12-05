--liquibase formatted sql

--changeset vyshbuild:001-create-artifacts
CREATE TABLE artifacts (
    id UUID NOT NULL PRIMARY KEY,
    original_filename VARCHAR(255) NOT NULL,
    content_type VARCHAR(255) NOT NULL,
    size_bytes BIGINT NOT NULL,
    stored_at TIMESTAMP(9) WITH TIME ZONE NOT NULL,
    CONSTRAINT chk_artifacts_size_nonnegative CHECK (size_bytes >= 0),
    CONSTRAINT chk_artifacts_filename_nonblank CHECK (CHAR_LENGTH(TRIM(original_filename)) > 0),
    CONSTRAINT chk_artifacts_content_type_nonblank CHECK (CHAR_LENGTH(TRIM(content_type)) > 0)
);

--rollback DROP TABLE artifacts;
