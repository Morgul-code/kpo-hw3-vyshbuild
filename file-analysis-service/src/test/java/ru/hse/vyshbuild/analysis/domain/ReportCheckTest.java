package ru.hse.vyshbuild.analysis.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hse.vyshbuild.contracts.report.CheckStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

class ReportCheckTest {
    @ParameterizedTest
    @EnumSource(CheckStatus.class)
    @DisplayName("Проверка хранит код, статус и пояснение без преобразования")
    void preservesCheckFields(CheckStatus status) {
        var check = new ReportCheck("JAVA_SOURCES", status, "Результат проверки Java-исходников");

        assertThat(check.getCode()).isEqualTo("JAVA_SOURCES");
        assertThat(check.getStatus()).isEqualTo(status);
        assertThat(check.getMessage()).isEqualTo("Результат проверки Java-исходников");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\t\n"})
    @DisplayName("Код и пояснение проверки не могут быть пустыми")
    void requiresCodeAndMessage(String value) {
        assertThatIllegalArgumentException().isThrownBy(() -> new ReportCheck(value, CheckStatus.PASSED, "OK"));
        assertThatIllegalArgumentException().isThrownBy(() -> new ReportCheck("JAVA_SOURCES", CheckStatus.PASSED, value));
    }

    @Test
    @DisplayName("Лимиты кода и пояснения совпадают с колонками БД")
    void limitsTextLength() {
        var check = new ReportCheck("a".repeat(128), CheckStatus.FAILED, "b".repeat(2000));

        assertThat(check.getCode()).hasSize(128);
        assertThat(check.getMessage()).hasSize(2000);
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new ReportCheck("a".repeat(129), CheckStatus.PASSED, "OK"));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new ReportCheck("JAVA_SOURCES", CheckStatus.PASSED, "b".repeat(2001)));
    }

    @Test
    @DisplayName("Статус проверки обязателен")
    void requiresStatus() {
        assertThatNullPointerException().isThrownBy(() -> new ReportCheck("JAVA_SOURCES", null, "OK"));
    }
}
