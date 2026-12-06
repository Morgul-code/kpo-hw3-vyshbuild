package ru.hse.vyshbuild.gateway.client;

import java.util.HashSet;
import org.springframework.http.MediaType;
import ru.hse.vyshbuild.contracts.analysis.AnalysisRequest;
import ru.hse.vyshbuild.contracts.artifact.ArtifactResponse;
import ru.hse.vyshbuild.contracts.report.BuildReportResponse;
import ru.hse.vyshbuild.contracts.report.BuildStatus;
import ru.hse.vyshbuild.contracts.report.CheckStatus;
import ru.hse.vyshbuild.contracts.submission.SubmissionMetadata;
import tools.jackson.databind.JsonNode;

final class ResponseContracts {
    private ResponseContracts() {
    }

    static boolean artifact(ArtifactResponse artifact) {
        return artifact != null && artifact.artifactId() != null
                && filename(artifact.originalFilename()) && mediaType(artifact.contentType())
                && artifact.size() >= 0 && artifact.storedAt() != null;
    }

    static boolean report(BuildReportResponse report, JsonNode wire) {
        if (report == null || report.reportId() == null || report.submissionId() == null || report.artifactId() == null
                || !metadata(report.metadata()) || report.completedAt() == null || report.status() == null
                || report.checks().isEmpty() || !wire.has("successful") || !wire.get("successful").isBoolean()
                || wire.get("successful").booleanValue() != (report.status() == BuildStatus.PASSED)) {
            return false;
        }
        var codes = new HashSet<String>();
        if (!report.checks().stream().allMatch(check -> check != null && text(check.code(), 128)
                && codes.add(check.code()) && check.status() != null && text(check.message(), 2000))) {
            return false;
        }
        boolean failed = report.checks().stream().anyMatch(check -> check.status() == CheckStatus.FAILED);
        boolean passed = report.checks().stream().anyMatch(check -> check.status() == CheckStatus.PASSED);
        return report.status() == (passed && !failed ? BuildStatus.PASSED : BuildStatus.FAILED);
    }

    static void request(AnalysisRequest request) {
        if (request == null || request.submissionId() == null || request.artifactId() == null || !metadata(request.metadata())) {
            throw new IllegalArgumentException("Invalid analysis request");
        }
    }

    static void assignment(String assignment) {
        if (!text(assignment, 128) || assignment.equals(".") || assignment.equals("..")
                || assignment.indexOf('/') >= 0 || assignment.indexOf('\\') >= 0 || assignment.indexOf(';') >= 0
                || assignment.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid assignment path identifier");
        }
    }

    static boolean filename(String name) {
        return text(name, 255) && !name.equals(".") && !name.equals("..")
                && name.indexOf('/') < 0 && name.indexOf('\\') < 0 && name.indexOf(':') < 0
                && name.codePoints().noneMatch(Character::isISOControl);
    }

    private static boolean mediaType(String value) {
        if (!text(value, 255) || value.codePoints().anyMatch(Character::isISOControl)) {
            return false;
        }
        try {
            var type = MediaType.parseMediaType(value);
            return !type.isWildcardType() && !type.isWildcardSubtype();
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private static boolean metadata(SubmissionMetadata metadata) {
        return metadata != null && text(metadata.studentId(), 128) && text(metadata.assignmentId(), 128);
    }

    private static boolean text(String text, int limit) {
        return text != null && !text.isBlank() && text.length() <= limit;
    }
}
