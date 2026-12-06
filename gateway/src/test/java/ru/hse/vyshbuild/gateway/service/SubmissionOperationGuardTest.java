package ru.hse.vyshbuild.gateway.service;

import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SubmissionOperationGuardTest {
    private final SubmissionOperationGuard guard = new SubmissionOperationGuard();

    @Test
    void rejectsDuplicateButAllowsIndependentSubmissions() {
        var id = UUID.randomUUID();
        try (var first = guard.acquire(id); var other = guard.acquire(UUID.randomUUID())) {
            assertThat(guard.isActive(id)).isTrue();
            var failure = assertThrows(SubmissionConflictException.class, () -> guard.acquire(id));
            assertThat(failure.getSubmissionId()).isEqualTo(id);
            assertThat(failure.getReason()).isEqualTo(SubmissionConflictException.Reason.IN_PROGRESS);
        }
        assertThat(guard.isActive(id)).isFalse();
    }

    @Test
    void staleCloseCannotReleaseNewOperation() {
        var id = UUID.randomUUID();
        var first = guard.acquire(id);
        first.close();
        try (var second = guard.acquire(id)) {
            first.close();
            assertThat(guard.isActive(id)).isTrue();
            assertThrows(SubmissionConflictException.class, () -> guard.acquire(id));
        }
        assertThat(guard.isActive(id)).isFalse();
    }
}
