package ru.hse.vyshbuild.analysis.rules;

import java.util.List;
import java.util.stream.Collectors;
import ru.hse.vyshbuild.analysis.archive.ArchiveEntryInfo;
import ru.hse.vyshbuild.contracts.report.CheckResult;
import ru.hse.vyshbuild.contracts.report.CheckStatus;

public class BuildDescriptorRule implements BuildRule {
    @Override
    public String code() {
        return BuildRuleCodes.BUILD_DESCRIPTOR;
    }

    @Override
    public List<String> prerequisites() {
        return List.of(BuildRuleCodes.PROJECT_ROOT);
    }

    @Override
    public CheckResult evaluate(JavaProjectView project) {
        var descriptors = project.rootDescriptors().stream()
                .filter(entry -> entry.size() > 0)
                .map(ArchiveEntryInfo::path)
                .collect(Collectors.joining(", "));
        return descriptors.isEmpty()
                ? new CheckResult(code(), CheckStatus.FAILED, "Конфигурация сборки в корне проекта отсутствует или пуста")
                : new CheckResult(code(), CheckStatus.PASSED,
                        "Непустые конфигурации сборки: " + descriptors + "; синтаксис не проверялся");
    }
}
