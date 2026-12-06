package ru.hse.vyshbuild.analysis.rules;

import java.util.List;
import ru.hse.vyshbuild.contracts.report.CheckResult;

public interface BuildRule {
    String code();

    default List<String> prerequisites() {
        return List.of(BuildRuleCodes.ZIP_VALID);
    }

    CheckResult evaluate(JavaProjectView project);
}
