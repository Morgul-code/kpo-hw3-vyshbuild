package ru.hse.vyshbuild.gateway.client;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import ru.hse.vyshbuild.contracts.report.BuildReportResponse;
import ru.hse.vyshbuild.contracts.report.BuildStatus;
import ru.hse.vyshbuild.contracts.report.CheckResult;
import ru.hse.vyshbuild.contracts.report.CheckStatus;
import ru.hse.vyshbuild.contracts.submission.SubmissionMetadata;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

class ResponseContractsTest {
    private final JsonMapper mapper = JsonMapper.builder().build();

    @ParameterizedTest
    @MethodSource("checkCombinations")
    @DisplayName("Статус отчёта должен соответствовать проверкам, даже если successful согласован со статусом")
    void requiresStatusDerivedFromChecks(List<CheckStatus> statuses, BuildStatus expected) {
        var checks = IntStream.range(0, statuses.size())
                .mapToObj(index -> new CheckResult("CHECK_" + index, statuses.get(index), "Проверка"))
                .toList();
        for (var status : BuildStatus.values()) {
            var report = report(status, checks);
            var wire = mapper.readTree(mapper.writeValueAsBytes(report));

            assertThat(ResponseContracts.report(report, wire))
                    .as("status=%s, checks=%s", status, statuses).isEqualTo(status == expected);
        }
    }

    static Stream<Arguments> checkCombinations() {
        return Stream.of(
                Arguments.of(List.of(CheckStatus.PASSED), BuildStatus.PASSED),
                Arguments.of(List.of(CheckStatus.PASSED, CheckStatus.PASSED), BuildStatus.PASSED),
                Arguments.of(List.of(CheckStatus.PASSED, CheckStatus.SKIPPED), BuildStatus.PASSED),
                Arguments.of(List.of(CheckStatus.SKIPPED, CheckStatus.PASSED), BuildStatus.PASSED),
                Arguments.of(List.of(CheckStatus.FAILED), BuildStatus.FAILED),
                Arguments.of(List.of(CheckStatus.FAILED, CheckStatus.SKIPPED), BuildStatus.FAILED),
                Arguments.of(List.of(CheckStatus.PASSED, CheckStatus.FAILED), BuildStatus.FAILED),
                Arguments.of(List.of(CheckStatus.SKIPPED), BuildStatus.FAILED),
                Arguments.of(List.of(CheckStatus.SKIPPED, CheckStatus.SKIPPED), BuildStatus.FAILED)
        );
    }

    @ParameterizedTest
    @EnumSource(BuildStatus.class)
    void stillRejectsEmptyChecks(BuildStatus status) {
        var report = report(status, List.of());
        assertThat(ResponseContracts.report(report, mapper.readTree(mapper.writeValueAsBytes(report)))).isFalse();
    }

    @ParameterizedTest
    @EnumSource(BuildStatus.class)
    void rejectsMissingCheckStatusWithoutThrowing(BuildStatus status) {
        var report = report(status, List.of(new CheckResult("CHECK", null, "Проверка")));
        assertThat(ResponseContracts.report(report, mapper.readTree(mapper.writeValueAsBytes(report)))).isFalse();
    }

    private static BuildReportResponse report(BuildStatus status, List<CheckResult> checks) {
        return new BuildReportResponse(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                new SubmissionMetadata("student", "hw-3"), Instant.parse("2026-12-06T12:00:00Z"), status, checks);
    }
}
