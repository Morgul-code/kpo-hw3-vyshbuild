package ru.hse.vyshbuild.contracts;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import ru.hse.vyshbuild.contracts.analysis.AnalysisRequest;
import ru.hse.vyshbuild.contracts.submission.SubmissionMetadata;

import static org.assertj.core.api.Assertions.assertThat;

class RequestValidationTest {
    private static ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void setUpValidator() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void closeValidator() {
        factory.close();
    }

    @ParameterizedTest
    @MethodSource("invalidMetadata")
    @DisplayName("Идентификаторы студента и задания обязательны и ограничены 128 символами")
    void rejectsInvalidMetadata(SubmissionMetadata metadata, String field) {
        assertThat(violationPaths(metadata)).containsExactly(field);
    }

    static Stream<Arguments> invalidMetadata() {
        return Stream.of(
                Arguments.of(new SubmissionMetadata(null, "ДЗ-3"), "studentId"),
                Arguments.of(new SubmissionMetadata("", "ДЗ-3"), "studentId"),
                Arguments.of(new SubmissionMetadata(" \t", "ДЗ-3"), "studentId"),
                Arguments.of(new SubmissionMetadata("a".repeat(129), "ДЗ-3"), "studentId"),
                Arguments.of(new SubmissionMetadata("student-1", null), "assignmentId"),
                Arguments.of(new SubmissionMetadata("student-1", ""), "assignmentId"),
                Arguments.of(new SubmissionMetadata("student-1", " \t"), "assignmentId"),
                Arguments.of(new SubmissionMetadata("student-1", "a".repeat(129)), "assignmentId")
        );
    }

    @ParameterizedTest
    @MethodSource("validMetadata")
    @DisplayName("Метаданные допускают кириллицу и граничную длину идентификаторов")
    void acceptsValidMetadata(SubmissionMetadata metadata) {
        assertThat(validator.validate(metadata)).isEmpty();
    }

    static Stream<SubmissionMetadata> validMetadata() {
        return Stream.of(
                new SubmissionMetadata("student-1", "hw-3"),
                new SubmissionMetadata("студент-1", "ДЗ-3"),
                new SubmissionMetadata("a".repeat(128), "b".repeat(128))
        );
    }

    @Test
    @DisplayName("Запрос анализа требует идентификаторы сдачи, артефакта и метаданные")
    void analysisRequiresIdentifiersAndMetadata() {
        assertThat(violationPaths(new AnalysisRequest(null, null, null)))
                .containsExactlyInAnyOrder("submissionId", "artifactId", "metadata");
    }

    @Test
    @DisplayName("Вложенные метаданные запроса анализа тоже валидируются")
    void analysisValidatesNestedMetadata() {
        var request = new AnalysisRequest(
                UUID.randomUUID(),
                UUID.randomUUID(),
                new SubmissionMetadata(" ", "ДЗ-3")
        );

        assertThat(violationPaths(request)).containsExactly("metadata.studentId");
    }

    @Test
    @DisplayName("Корректный запрос анализа проходит валидацию")
    void acceptsValidAnalysisRequest() {
        var request = new AnalysisRequest(
                UUID.randomUUID(),
                UUID.randomUUID(),
                new SubmissionMetadata("student-1", "ДЗ-3")
        );

        assertThat(validator.validate(request)).isEmpty();
    }

    private Set<String> violationPaths(Object value) {
        return validator.validate(value).stream()
                .map(violation -> violation.getPropertyPath().toString())
                .collect(Collectors.toSet());
    }
}
