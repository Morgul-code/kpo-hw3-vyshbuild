package ru.hse.vyshbuild.analysis.rules;

import java.util.List;
import ru.hse.vyshbuild.contracts.report.CheckResult;
import ru.hse.vyshbuild.contracts.report.CheckStatus;

public class JavaSourcesRule implements BuildRule {
    @Override
    public String code() {
        return BuildRuleCodes.JAVA_SOURCES;
    }

    @Override
    public List<String> prerequisites() {
        return List.of(BuildRuleCodes.PROJECT_ROOT);
    }

    @Override
    public CheckResult evaluate(JavaProjectView project) {
        int count = project.javaSources().size();
        return count == 0
                ? new CheckResult(code(), CheckStatus.FAILED, "В проекте нет непустых файлов .java вне служебных каталогов")
                : new CheckResult(code(), CheckStatus.PASSED, "Непустых Java-исходников: " + count);
    }
}
