package ru.hse.vyshbuild.gateway.service;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.stereotype.Component;

@Component
public class SubmissionOperationGuard {
    private final ConcurrentMap<UUID, Object> active = new ConcurrentHashMap<>();

    public boolean isActive(UUID submissionId) {
        return active.containsKey(submissionId);
    }

    // Локальная защита одного Gateway: файловая H2 не допускает несколько процессов-владельцев.
    // После перезапуска незавершённые сдачи можно восстановить; Analyze дедуплицирует по submissionId.
    public Operation acquire(UUID submissionId) {
        var token = new Object();
        if (active.putIfAbsent(submissionId, token) != null) {
            throw new SubmissionConflictException(submissionId, SubmissionConflictException.Reason.IN_PROGRESS);
        }
        return () -> active.remove(submissionId, token);
    }

    @FunctionalInterface
    public interface Operation extends AutoCloseable {
        @Override
        void close();
    }
}
