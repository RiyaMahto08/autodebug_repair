package com.autodebug.repair;

import com.autodebug.model.BugIssue;
import com.autodebug.model.BugReport;
import com.autodebug.model.RepairChange;
import com.autodebug.repair.strategy.EmptyCatchRepairStrategy;
import com.autodebug.repair.strategy.RepairStrategy;
import com.autodebug.repair.strategy.StringComparisonRepairStrategy;
import com.autodebug.util.JavaParserFactory;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ast.CompilationUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;

/**
 * Concrete automated repair engine using the Strategy pattern.
 *
 * <p>Safety guarantee:
 * <ul>
 *   <li>The user's original source code is NEVER modified.</li>
 *   <li>All repairs are applied strictly inside an isolated working copy directory.</li>
 *   <li>Every modification is recorded as a {@link RepairChange}.</li>
 * </ul>
 *
 * <p>Dispatches to registered {@link RepairStrategy} implementations for supported categories.
 * All uncertain, unsupported, or speculative issues are skipped to preserve code correctness.
 */
public class DefaultRepairEngine implements RepairEngine {

    private static final Logger log = LoggerFactory.getLogger(DefaultRepairEngine.class);

    private static final Set<String> EXCLUDED_DIRS = Set.of(
            "target", ".git", ".svn", ".idea", ".vscode",
            "build", "out", "node_modules", "data"
    );

    private static final List<String> EXCLUDED_FILE_SUFFIXES = List.of(
            ".mv.db", ".trace.db", ".lock.db", ".h2.db"
    );

    private final List<RepairStrategy> strategies;

    public DefaultRepairEngine() {
        this(List.of(
                new StringComparisonRepairStrategy(),
                new EmptyCatchRepairStrategy()
        ));
    }

    public DefaultRepairEngine(List<RepairStrategy> strategies) {
        this.strategies = new ArrayList<>(strategies);
    }

    @Override
    public RepairResult repair(BugReport report, RepairProgressListener listener) {
        if (report == null || report.getProjectRoot() == null) {
            log.warn("Repair called with null report or project root");
            return new RepairResult(0, 0, 0);
        }

        Path originalRoot = report.getProjectRoot().toAbsolutePath().normalize();
        log.info("Starting repair for original project: {} (JavaParser language level: {})",
                originalRoot, JavaParserFactory.LANGUAGE_LEVEL);

        // Reset any previous isolated copy reference before attempting a new copy
        report.setRepairedRoot(null);

        Path isolatedRoot;
        try {
            isolatedRoot = createIsolatedWorkingCopy(originalRoot);
            report.setRepairedRoot(isolatedRoot);
            log.info("Created isolated working copy at: {} (original preserved at: {})",
                    isolatedRoot, originalRoot);
        } catch (IOException e) {
            log.error("Failed to create isolated working copy from '{}' — aborting repairs: {}",
                    originalRoot, e.getMessage(), e);
            return new RepairResult(report.getTotalIssues(), 0, report.getTotalIssues());
        }

        int attempted = 0;
        int succeeded = 0;
        int failed    = 0;

        // Group issues by file path
        Map<String, List<BugIssue>> issuesByFile = new LinkedHashMap<>();
        for (BugIssue issue : report.getIssues()) {
            issuesByFile.computeIfAbsent(issue.getFilePath(), k -> new ArrayList<>()).add(issue);
        }

        for (Map.Entry<String, List<BugIssue>> entry : issuesByFile.entrySet()) {
            String origFilePathStr = entry.getKey();
            List<BugIssue> issues = entry.getValue();

            Path isolatedFile = resolveIsolatedPath(originalRoot, isolatedRoot, origFilePathStr);
            if (isolatedFile == null || !Files.isRegularFile(isolatedFile)) {
                log.warn("Target file does not exist in isolated copy: {}", isolatedFile);
                for (BugIssue issue : issues) {
                    attempted++;
                    failed++;
                    issue.setRepaired(false);
                    if (listener != null) listener.onRepairAttempt(issue, false);
                }
                continue;
            }

            CompilationUnit cu;
            try {
                ParseResult<CompilationUnit> parseResult = JavaParserFactory.createParser().parse(isolatedFile);
                if (!parseResult.isSuccessful() || parseResult.getResult().isEmpty()) {
                    log.warn("Could not parse file in isolated copy {} (language level {}): {}",
                            isolatedFile, JavaParserFactory.LANGUAGE_LEVEL, parseResult.getProblems());
                    for (BugIssue issue : issues) {
                        attempted++;
                        failed++;
                        issue.setRepaired(false);
                        if (listener != null) listener.onRepairAttempt(issue, false);
                    }
                    continue;
                }
                cu = parseResult.getResult().get();
            } catch (Exception e) {
                log.warn("Could not parse file in isolated copy {}: {}", isolatedFile, e.getMessage());
                for (BugIssue issue : issues) {
                    attempted++;
                    failed++;
                    issue.setRepaired(false);
                    if (listener != null) listener.onRepairAttempt(issue, false);
                }
                continue;
            }

            boolean fileModified = false;

            for (BugIssue issue : issues) {
                attempted++;
                boolean repairedThis = false;

                RepairStrategy matchedStrategy = strategies.stream()
                        .filter(s -> s.canRepair(issue))
                        .findFirst()
                        .orElse(null);

                log.info("Repair attempt {}/{} for issue {} [{} @ {}:{}] using strategy: {}",
                        attempted, report.getTotalIssues(), issue.getId(), issue.getCategory(),
                        origFilePathStr, issue.getLineNumber(),
                        matchedStrategy != null ? matchedStrategy.getName() : "NONE");

                if (matchedStrategy != null) {
                    try {
                        Optional<RepairChange> changeOpt = matchedStrategy.applyRepair(cu, issue, isolatedFile);
                        if (changeOpt.isPresent()) {
                            RepairChange change = changeOpt.get();
                            report.addAppliedChange(change);
                            repairedThis = true;
                            log.info("Repair edit succeeded for issue {} at {}:{} — {}",
                                    issue.getId(), change.filePath(), change.lineNumber(), change.description());
                        } else {
                            log.warn("Strategy {} could not find matching code to repair for issue {}",
                                    matchedStrategy.getName(), issue.getId());
                        }
                    } catch (Exception ex) {
                        log.warn("Strategy {} threw exception on issue {}: {}",
                                matchedStrategy.getName(), issue.getId(), ex.getMessage(), ex);
                    }
                } else {
                    log.info("Issue {} (Category: {}, Description: '{}') has no automated repair strategy — skipping safely",
                            issue.getId(), issue.getCategory(), issue.getDescription());
                }

                if (repairedThis) {
                    succeeded++;
                    fileModified = true;
                    issue.setRepaired(true);
                    if (listener != null) listener.onRepairAttempt(issue, true);
                } else {
                    failed++;
                    issue.setRepaired(false);
                    if (listener != null) listener.onRepairAttempt(issue, false);
                }
            }

            if (fileModified) {
                try {
                    Files.writeString(isolatedFile, cu.toString(), StandardCharsets.UTF_8);
                    log.info("Wrote repaired file to: {}", isolatedFile);
                } catch (IOException e) {
                    log.error("Failed to write repaired file {}: {}", isolatedFile, e.getMessage(), e);
                }
            }
        }

        RepairResult result = new RepairResult(attempted, succeeded, failed);
        log.info("Repair complete. {}", result.summary());
        return result;
    }

    /** Returns the list of registered repair strategies. */
    public List<RepairStrategy> getStrategies() {
        return Collections.unmodifiableList(strategies);
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /**
     * Resolves the corresponding file path in the isolated working directory.
     */
    private Path resolveIsolatedPath(Path originalRoot, Path isolatedRoot, String filePathStr) {
        try {
            Path origPath = Path.of(filePathStr).toAbsolutePath().normalize();
            if (origPath.startsWith(originalRoot)) {
                Path rel = originalRoot.relativize(origPath);
                return isolatedRoot.resolve(rel);
            }
            // If already relative
            return isolatedRoot.resolve(filePathStr);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Copies the original project directory tree to a new temporary isolated folder,
     * skipping generated/runtime directories and embedded H2 database files while
     * preserving {@code pom.xml}, {@code src/}, configuration files, and resources.
     */
    private Path createIsolatedWorkingCopy(Path sourceRoot) throws IOException {
        Path tempDir = Files.createTempDirectory("autodebug-repaired-");
        List<String> excludedDirs = new ArrayList<>();
        List<String> excludedFiles = new ArrayList<>();

        log.info("Copying project from '{}' to isolated working copy '{}'", sourceRoot, tempDir);

        try {
            Files.walkFileTree(sourceRoot, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                    if (!dir.equals(sourceRoot) && isExcludedDirectory(dir)) {
                        String rel = sourceRoot.relativize(dir).toString();
                        excludedDirs.add(rel);
                        log.info("Excluding directory from isolated copy: {}", rel);
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    Path rel = sourceRoot.relativize(dir);
                    Path targetDir = tempDir.resolve(rel);
                    if (!Files.exists(targetDir)) {
                        Files.createDirectories(targetDir);
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    if (isExcludedFile(file)) {
                        String rel = sourceRoot.relativize(file).toString();
                        excludedFiles.add(rel);
                        log.info("Excluding file from isolated copy: {}", rel);
                        return FileVisitResult.CONTINUE;
                    }
                    Path rel = sourceRoot.relativize(file);
                    Path targetFile = tempDir.resolve(rel);
                    try {
                        Files.copy(file, targetFile, StandardCopyOption.REPLACE_EXISTING);
                    } catch (IOException copyEx) {
                        log.error("Failed to copy '{}' to '{}': {}", file, targetFile, copyEx.getMessage());
                        throw new IOException("Failed to copy project file '" + rel
                                + "' (" + file + " -> " + targetFile + "): " + copyEx.getMessage(), copyEx);
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) throws IOException {
                    if (isExcludedFile(file)) {
                        String rel = sourceRoot.relativize(file).toString();
                        excludedFiles.add(rel);
                        log.info("Excluding inaccessible runtime/DB file from isolated copy: {}", rel);
                        return FileVisitResult.CONTINUE;
                    }
                    log.error("Failed to access '{}' while copying to isolated directory '{}': {}",
                            file, tempDir, exc.getMessage());
                    throw exc;
                }
            });
        } catch (IOException e) {
            deleteRecursivelyQuietly(tempDir);
            throw e;
        }

        log.info("Isolated working copy ready: '{}' | Excluded directories ({}): {} | Excluded files ({}): {}",
                tempDir, excludedDirs.size(), excludedDirs, excludedFiles.size(), excludedFiles);
        return tempDir;
    }

    static boolean isExcludedDirectory(Path dir) {
        if (dir == null || dir.getFileName() == null) {
            return false;
        }
        String name = dir.getFileName().toString().toLowerCase(Locale.ROOT);
        return EXCLUDED_DIRS.contains(name);
    }

    static boolean isExcludedFile(Path file) {
        if (file == null || file.getFileName() == null) {
            return false;
        }
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        for (String suffix : EXCLUDED_FILE_SUFFIXES) {
            if (name.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    private static void deleteRecursivelyQuietly(Path dir) {
        try (var stream = Files.walk(dir)) {
            stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // Best-effort cleanup of failed temp copy
                }
            });
        } catch (IOException ignored) {
            // Best-effort cleanup of failed temp copy
        }
    }
}
