package ru.hse.vyshbuild.analysis.rules;

import ru.hse.vyshbuild.contracts.report.CheckResult;
import ru.hse.vyshbuild.contracts.report.CheckStatus;

public class ProjectRootRule implements BuildRule {
    @Override
    public String code() {
        return BuildRuleCodes.PROJECT_ROOT;
    }

    @Override
    public CheckResult evaluate(JavaProjectView project) {
        if (project.root().isEmpty()) {
            var message = project.candidateCount() == 0
                    ? "Не найдены pom.xml, build.gradle или build.gradle.kts; ожидается Maven/Gradle-проект"
                    : "Найдены независимые корни проектов; загрузите один проект с общей корневой конфигурацией";
            return new CheckResult(code(), CheckStatus.FAILED, message);
        }
        var root = project.root().orElseThrow();
        return new CheckResult(code(), CheckStatus.PASSED,
                root.isEmpty() ? "Проект расположен в корне ZIP" : "Корень проекта: " + root);
    }
}
