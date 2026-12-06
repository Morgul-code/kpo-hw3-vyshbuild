package ru.hse.vyshbuild.analysis.rules;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import ru.hse.vyshbuild.analysis.archive.ArchiveEntryInfo;
import ru.hse.vyshbuild.analysis.archive.ArchiveSnapshot;

public final class JavaProjectView {
    private static final Set<String> DESCRIPTORS = Set.of("pom.xml", "build.gradle", "build.gradle.kts");
    private static final Set<String> METADATA_DIRS = Set.of(".git", ".gradle", ".idea", "__MACOSX", "node_modules");
    private static final Set<String> OUTPUT_DIRS = Set.of("build", "target", "out");

    private final Optional<String> root;
    private final int candidateCount;
    private final List<ArchiveEntryInfo> files;

    private JavaProjectView(Optional<String> root, int candidateCount, List<ArchiveEntryInfo> files) {
        this.root = root;
        this.candidateCount = candidateCount;
        this.files = List.copyOf(files);
    }

    public static JavaProjectView from(ArchiveSnapshot snapshot) {
        var candidates = snapshot.entries().stream()
                .filter(entry -> !entry.directory() && !isMetadata(entry.path()) && !isGenerated(entry.path()))
                .toList();
        var roots = candidates.stream()
                .filter(entry -> isDescriptor(entry.path()))
                .map(entry -> parent(entry.path()))
                .collect(Collectors.toCollection(TreeSet::new));
        // Корень должен содержать остальные конфигурации как возможные модули, а не быть их соседом.
        var root = roots.stream()
                .filter(candidate -> roots.stream().allMatch(other -> isUnder(other, candidate)))
                .findFirst();
        var files = root.map(selected -> candidates.stream()
                .filter(entry -> isUnder(entry.path(), selected))
                .map(entry -> new ArchiveEntryInfo(relative(entry.path(), selected), entry.size(), false))
                .filter(entry -> !isGenerated(entry.path()))
                .toList()).orElseGet(List::of);
        return new JavaProjectView(root, roots.size(), files);
    }

    public Optional<String> root() {
        return root;
    }

    public int candidateCount() {
        return candidateCount;
    }

    public List<ArchiveEntryInfo> files() {
        return files;
    }

    public List<ArchiveEntryInfo> rootDescriptors() {
        return files.stream()
                .filter(entry -> DESCRIPTORS.contains(entry.path()))
                .sorted(Comparator.comparing(ArchiveEntryInfo::path))
                .toList();
    }

    public List<ArchiveEntryInfo> javaSources() {
        return files.stream()
                .filter(entry -> entry.size() > 0 && filename(entry.path()).endsWith(".java")
                        && filename(entry.path()).length() > ".java".length())
                .toList();
    }

    public List<ArchiveEntryInfo> mainSources() {
        var modules = files.stream()
                .filter(entry -> entry.size() > 0 && isDescriptor(entry.path()))
                .map(entry -> parent(entry.path()))
                .collect(Collectors.toSet());
        boolean inheritedGradle = (hasNonempty("build.gradle") || hasNonempty("build.gradle.kts"))
                && (hasNonempty("settings.gradle") || hasNonempty("settings.gradle.kts"));
        return javaSources().stream().filter(entry -> {
            var parts = entry.path().split("/");
            for (int i = 0; i + 3 < parts.length; i++) {
                if (parts[i].equals("src") && (parts[i + 1].equals("test")
                        || (parts[i + 1].equals("main") && parts[i + 2].equals("resources")))) {
                    return false;
                }
                if (parts[i].equals("src") && parts[i + 1].equals("main") && parts[i + 2].equals("java")) {
                    var module = String.join("/", Arrays.copyOfRange(parts, 0, i));
                    return modules.contains(module) || inheritedGradle;
                }
            }
            return false;
        }).toList();
    }

    private boolean hasNonempty(String path) {
        return files.stream().anyMatch(entry -> entry.path().equals(path) && entry.size() > 0);
    }

    private static boolean isDescriptor(String path) {
        return DESCRIPTORS.contains(filename(path));
    }

    private static String filename(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    private static String parent(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "" : path.substring(0, slash);
    }

    private static boolean isUnder(String path, String directory) {
        return directory.isEmpty() || path.equals(directory) || path.startsWith(directory + "/");
    }

    private static String relative(String path, String directory) {
        return directory.isEmpty() ? path : path.substring(directory.length() + 1);
    }

    private static boolean isMetadata(String path) {
        var parts = path.split("/");
        for (int i = 0; i < parts.length - 1; i++) {
            if (METADATA_DIRS.contains(parts[i])) {
                return true;
            }
        }
        var name = parts[parts.length - 1];
        return name.equals(".DS_Store") || name.startsWith("._");
    }

    private static boolean isGenerated(String path) {
        var parts = path.split("/");
        boolean insideSources = false;
        for (int i = 0; i < parts.length - 1; i++) {
            if (parts[i].equals("src")) {
                insideSources = true;
            }
            if (!insideSources && OUTPUT_DIRS.contains(parts[i])) {
                return true;
            }
        }
        return false;
    }
}
