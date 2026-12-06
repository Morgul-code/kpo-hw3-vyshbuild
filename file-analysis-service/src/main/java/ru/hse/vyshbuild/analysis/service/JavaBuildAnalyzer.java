package ru.hse.vyshbuild.analysis.service;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import ru.hse.vyshbuild.analysis.archive.ArchiveException;
import ru.hse.vyshbuild.analysis.archive.ArchiveReader;
import ru.hse.vyshbuild.analysis.archive.ArchiveSnapshot;
import ru.hse.vyshbuild.analysis.rules.BuildRule;
import ru.hse.vyshbuild.analysis.rules.BuildRuleCodes;
import ru.hse.vyshbuild.analysis.rules.JavaProjectView;
import ru.hse.vyshbuild.contracts.report.CheckResult;
import ru.hse.vyshbuild.contracts.report.CheckStatus;

public class JavaBuildAnalyzer {
    private final ArchiveReader reader;
    private final List<ConfiguredRule> rules;

    public JavaBuildAnalyzer(ArchiveReader reader, List<BuildRule> rules) {
        this.reader = Objects.requireNonNull(reader, "reader");
        if (Objects.requireNonNull(rules, "rules").isEmpty()) {
            throw new IllegalArgumentException("At least one build rule is required");
        }
        var known = new HashSet<String>();
        known.add(BuildRuleCodes.ZIP_VALID);
        var configured = new ArrayList<ConfiguredRule>();
        for (var rule : rules) {
            Objects.requireNonNull(rule, "rule");
            var code = rule.code();
            if (code == null || code.isBlank() || code.length() > 128 || known.contains(code)) {
                throw new IllegalArgumentException("Build rule code is invalid or duplicated");
            }
            var dependencies = List.copyOf(rule.prerequisites());
            if (!known.containsAll(dependencies)) {
                throw new IllegalArgumentException("Rule prerequisites must precede the rule");
            }
            configured.add(new ConfiguredRule(code, dependencies, rule));
            known.add(code);
        }
        this.rules = List.copyOf(configured);
    }

    public List<CheckResult> analyze(InputStream source) {
        Objects.requireNonNull(source, "source");
        final ArchiveSnapshot archive;
        try {
            archive = reader.inspect(source);
        } catch (ArchiveException exception) {
            return rejectedArchive(exception);
        }
        var project = JavaProjectView.from(archive);
        var results = new LinkedHashMap<String, CheckResult>();
        results.put(BuildRuleCodes.ZIP_VALID, new CheckResult(BuildRuleCodes.ZIP_VALID, CheckStatus.PASSED,
                "ZIP прошёл проверку структуры, CRC, путей и лимитов; записей: " + archive.entries().size()));
        for (var configured : rules) {
            var blockers = configured.prerequisites().stream()
                    .filter(code -> results.get(code).status() != CheckStatus.PASSED)
                    .toList();
            var result = blockers.isEmpty()
                    ? configured.rule().evaluate(project)
                    : new CheckResult(configured.code(), CheckStatus.SKIPPED,
                            "Не выполнены предварительные проверки: " + String.join(", ", blockers));
            validateResult(configured.code(), result);
            results.put(configured.code(), result);
        }
        return List.copyOf(results.values());
    }

    private List<CheckResult> rejectedArchive(ArchiveException exception) {
        var message = switch (exception.getReason()) {
            case INVALID_ZIP -> "ZIP повреждён или имеет несогласованные заголовки, размеры либо CRC";
            case UNSAFE_PATH -> "ZIP содержит опасные, неоднозначные или конфликтующие пути";
            case UNSUPPORTED_ENTRY -> "ZIP использует неподдерживаемые записи: ссылки, специальные файлы, шифрование, ZIP64 или многодисковый формат";
            case LIMIT_EXCEEDED -> "ZIP превышает лимит размера, количества записей, длины пути или глубины каталогов";
        };
        var results = new ArrayList<CheckResult>();
        results.add(new CheckResult(BuildRuleCodes.ZIP_VALID, CheckStatus.FAILED, message));
        for (var configured : rules) {
            results.add(new CheckResult(configured.code(), CheckStatus.SKIPPED,
                    "Не выполнена предварительная проверка ZIP_VALID"));
        }
        return List.copyOf(results);
    }

    private static void validateResult(String code, CheckResult result) {
        if (result == null || !code.equals(result.code()) || result.status() == null
                || result.message() == null || result.message().isBlank() || result.message().length() > 2000) {
            throw new IllegalStateException("Build rule returned a result that violates its contract");
        }
    }

    private record ConfiguredRule(String code, List<String> prerequisites, BuildRule rule) {
    }
}
