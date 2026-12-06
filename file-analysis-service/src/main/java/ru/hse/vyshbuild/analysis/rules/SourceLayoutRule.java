package ru.hse.vyshbuild.analysis.rules;

import java.util.List;
import ru.hse.vyshbuild.contracts.report.CheckResult;
import ru.hse.vyshbuild.contracts.report.CheckStatus;

public class SourceLayoutRule implements BuildRule {
    @Override
    public String code() {
        return BuildRuleCodes.SOURCE_LAYOUT;
    }

    @Override
    public List<String> prerequisites() {
        return List.of(BuildRuleCodes.BUILD_DESCRIPTOR, BuildRuleCodes.JAVA_SOURCES);
    }

    @Override
    public CheckResult evaluate(JavaProjectView project) {
        int count = project.mainSources().size();
        return count == 0
                ? new CheckResult(code(), CheckStatus.FAILED,
                        "Нужны непустые .java в src/main/java проекта или модуля с конфигурацией; наследуемые Gradle-модули требуют settings.gradle(.kts)")
                : new CheckResult(code(), CheckStatus.PASSED,
                        "Исходников в src/main/java проекта или поддерживаемых модулей: " + count);
    }
}
