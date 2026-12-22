package com.autodebug.repair;

import com.autodebug.model.BugIssue;
import com.autodebug.model.BugReport;
import com.autodebug.model.RepairChange;
import com.autodebug.model.VerificationStatus;
import com.autodebug.repair.strategy.EmptyCatchRepairStrategy;
import com.autodebug.repair.strategy.RepairStrategy;
import com.autodebug.repair.strategy.ResourceLeakRepairStrategy;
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
 * <p>Safety guarantees:
 * <ul>
 *   <li>The user's original source code is NEVER modified.</li>
 *   <li>All repairs are applied strictly inside an isolated working copy directory.</li>
 *   <li>Every edit is syntax-validated before writing and rolled back individually on failure.</li>
 *   <li>Files are written atomically (temp file + replace move) and repairs are only marked
 *       applied after the file write succeeds.</li>
 *   <li>Duplicate or conflicting repairs on the same file/line/category are suppressed.</li>
 *   <li>Every modification is recorded as a {@link RepairChange} linked by {@link BugIssue} UUID.</li>
 * </ul>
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
                new EmptyCatchRepairStrategy(),
                new ResourceLeakRepairStrategy()
        ));
    }

    public DefaultRepairEngine(List<RepairStrategy> strategies) {
        this.strategies = new ArrayList<>(strategies);
    }

    @Override
    public RepairResult repair(BugReport report, RepairProgressListener listener) {
        if (report == null || report.getProjectRoot() == null) {
            log.warn("Repair called with null report or project root");
            return new RepairResult(0, 0, 0, 0, 0, 0);
        }

        Path originalRoot = report.getProjectRoot().toAbsolutePath().normalize();
        log.info("Starting repair for original project: {} (JavaParser language level: {})",
                originalRoot, JavaParserFactory.LANGUAGE_LEVEL);

        // Clear any prior run state so re-repairs never produce duplicate RepairChange records
        report.setRepairedRoot(null);
        report.clearAppliedChanges();
        report.clearIssueVerifications();
        for (BugIssue issue : report.getIssues()) {
            issue.setRepaired(false);
            issue.setVerified(false);
            issue.setVerificationStatus(VerificationStatus.UNVERIFIABLE);
            issue.setVerificationReason(null);
            issue.setRepairStrategy(null);
            issue.setRepairStatus(null);
        }

        Path isolatedRoot;
        try {
            isolatedRoot = createIsolatedWorkingCopy(originalRoot);
            report.setRepairedRoot(isolatedRoot);
            log.info("Created isolated working copy at: {} (original preserved at: {})",
                    isolatedRoot, originalRoot);
        } catch (IOException e) {
            log.error("Failed to create isolated working copy from '{}' — aborting repairs: {}",
                    originalRoot, e.getMessage(), e);
            int total = report.getTotalIssues();
            for (BugIssue issue : report.getIssues()) {
                issue.setRepairStatus("FAILED");
                issue.setRepairStrategy("NONE");
                issue.setVerificationStatus(VerificationStatus.FAILED);
                issue.setVerificationReason("Failed to create isolated working copy: " + e.getMessage());
                if (listener != null) listener.onRepairAttempt(issue, false);
            }
            return new RepairResult(total, 0, total, 0, total, 0);
        }

        int attempted = 0;
        int applied = 0;
        int repairFailed = 0;
        int skipped = 0;

        // Track already-repaired signatures to prevent duplicate/conflicting edits
        Set<String> appliedSignatures = new HashSet<>();

        // Group issues by normalized file path
        Map<String, List<BugIssue>> issuesByFile = new LinkedHashMap<>();
        for (BugIssue issue : report.getIssues()) {
            issuesByFile.computeIfAbsent(issue.getFilePath(), k -> new ArrayList<>()).add(issue);
        }

        for (Map.Entry<String, List<BugIssue>> entry : issuesByFile.entrySet()) {
            String origFilePathStr = entry.getKey();
            List<BugIssue> issues = new ArrayList<>(entry.getValue());

            Path isolatedFile = resolveIsolatedPath(originalRoot, isolatedRoot, origFilePathStr);
            if (isolatedFile == null || !Files.isRegularFile(isolatedFile)) {
                log.warn("Target file does not exist in isolated copy: {}", isolatedFile);
                for (BugIssue issue : issues) {
                    attempted++;
                    RepairStrategy matched = findStrategy(issue);
                    if (matched != null) {
                        repairFailed++;
                        markIssueOutcome(issue, matched.getName(), "FAILED", VerificationStatus.FAILED,
                                "Target file missing in isolated copy: " + isolatedFile);
                    } else {
                        skipped++;
                        markIssueOutcome(issue, "NONE", "SKIPPED", VerificationStatus.UNVERIFIABLE,
                                "No safe automated repair strategy for " + issue.getCategory());
                    }
                    if (listener != null) listener.onRepairAttempt(issue, false);
                }
                continue;
            }

            // Read original isolated file bytes/text for rollback protection
            String originalFileContent;
            try {
                originalFileContent = Files.readString(isolatedFile, StandardCharsets.UTF_8);
            } catch (IOException e) {
                log.warn("Could not read file in isolated copy {}: {}", isolatedFile, e.getMessage());
                for (BugIssue issue : issues) {
                    attempted++;
                    repairFailed++;
                    markIssueOutcome(issue, findStrategyName(issue), "FAILED", VerificationStatus.FAILED,
                            "Could not read isolated copy file: " + e.getMessage());
                    if (listener != null) listener.onRepairAttempt(issue, false);
                }
                continue;
            }

            CompilationUnit cu;
            try {
                ParseResult<CompilationUnit> parseResult = JavaParserFactory.createParser().parse(originalFileContent);
                if (!parseResult.isSuccessful() || parseResult.getResult().isEmpty()) {
                    log.warn("Could not parse file in isolated copy {} (language level {}): {}",
                            isolatedFile, JavaParserFactory.LANGUAGE_LEVEL, parseResult.getProblems());
                    for (BugIssue issue : issues) {
                        attempted++;
                        repairFailed++;
                        markIssueOutcome(issue, findStrategyName(issue), "FAILED", VerificationStatus.FAILED,
                                "File could not be parsed by JavaParser (" + JavaParserFactory.LANGUAGE_LEVEL + ")");
                        if (listener != null) listener.onRepairAttempt(issue, false);
                    }
                    continue;
                }
                cu = parseResult.getResult().get();
            } catch (Exception e) {
                log.warn("Could not parse file in isolated copy {}: {}", isolatedFile, e.getMessage());
                for (BugIssue issue : issues) {
                    attempted++;
                    repairFailed++;
                    markIssueOutcome(issue, findStrategyName(issue), "FAILED", VerificationStatus.FAILED,
                            "Parser error on isolated copy: " + e.getMessage());
                    if (listener != null) listener.onRepairAttempt(issue, false);
                }
                continue;
            }

            // Apply inline strategies first, structural strategies (like try-with-resources) last,
            // and process higher line numbers before lower ones so ranges stay valid.
            issues.sort(Comparator
                    .comparingInt((BugIssue i) -> isStructuralCategory(i.getCategory()) ? 1 : 0)
                    .thenComparingInt(i -> -i.getLineNumber()));

            List<PendingRepair> pendingRepairs = new ArrayList<>();
            boolean fileModified = false;

            for (BugIssue issue : issues) {
                attempted++;
                RepairStrategy matchedStrategy = findStrategy(issue);

                log.info("Repair attempt {}/{} for issue {} [{} @ {}:{}] using strategy: {}",
                        attempted, report.getTotalIssues(), issue.getId(), issue.getCategory(),
                        origFilePathStr, issue.getLineNumber(),
                        matchedStrategy != null ? matchedStrategy.getName() : "NONE");

                if (matchedStrategy == null) {
                    skipped++;
                    markIssueOutcome(issue, "NONE", "SKIPPED", VerificationStatus.UNVERIFIABLE,
                            "No safe automated repair strategy for " + issue.getCategory()
                                    + " (" + summarizeReason(issue.getDescription()) + ")");
                    log.info("Issue {} (Category: {}) has no safe automated repair strategy — skipping",
                            issue.getId(), issue.getCategory());
                    if (listener != null) listener.onRepairAttempt(issue, false);
                    continue;
                }

                // Prevent duplicate/conflicting repairs targeting the exact same location & strategy
                String signature = buildRepairSignature(isolatedFile, issue, matchedStrategy);
                if (appliedSignatures.contains(signature)) {
                    skipped++;
                    markIssueOutcome(issue, matchedStrategy.getName(), "SKIPPED", VerificationStatus.UNVERIFIABLE,
                            "Skipped duplicate/conflicting repair targeting the same code location");
                    log.info("Skipping duplicate/conflicting repair for issue {} ({})", issue.getId(), signature);
                    if (listener != null) listener.onRepairAttempt(issue, false);
                    continue;
                }

                // Snapshot AST so a failing or syntactically invalid edit can be rolled back cleanly
                CompilationUnit snapshot = cu.clone();
                try {
                    Optional<RepairChange> changeOpt = matchedStrategy.applyRepair(cu, issue, isolatedFile);
                    if (changeOpt.isEmpty()) {
                        cu = snapshot;
                        skipped++;
                        markIssueOutcome(issue, matchedStrategy.getName(), "SKIPPED", VerificationStatus.UNVERIFIABLE,
                                "Strategy " + matchedStrategy.getName()
                                        + " safely skipped (pattern not safely transformable at line "
                                        + issue.getLineNumber() + ")");
                        log.info("Strategy {} safely skipped issue {} at {}:{}",
                                matchedStrategy.getName(), issue.getId(), origFilePathStr, issue.getLineNumber());
                        if (listener != null) listener.onRepairAttempt(issue, false);
                        continue;
                    }

                    // Validate that the modified AST still parses cleanly with JavaParser
                    String candidateSource = cu.toString();
                    ParseResult<CompilationUnit> validation = JavaParserFactory.createParser().parse(candidateSource);
                    if (!validation.isSuccessful() || validation.getResult().isEmpty()) {
                        cu = snapshot;
                        repairFailed++;
                        markIssueOutcome(issue, matchedStrategy.getName(), "FAILED", VerificationStatus.FAILED,
                                "Repair rolled back: generated syntax error (" + validation.getProblems() + ")");
                        log.warn("Rolled back invalid AST edit for issue {} using {}",
                                issue.getId(), matchedStrategy.getName());
                        if (listener != null) listener.onRepairAttempt(issue, false);
                        continue;
                    }

                    RepairChange rawChange = changeOpt.get();
                    RepairChange change = (rawChange.strategy() == null || rawChange.strategy().isBlank()
                            || "UNKNOWN".equals(rawChange.strategy()))
                            ? new RepairChange(rawChange.issueId(), rawChange.filePath(), rawChange.lineNumber(),
                                    rawChange.description(), rawChange.originalSnippet(), rawChange.repairedSnippet(),
                                    matchedStrategy.getName())
                            : rawChange;

                    pendingRepairs.add(new PendingRepair(issue, change, signature));
                    appliedSignatures.add(signature);
                    fileModified = true;
                    log.info("Staged valid repair edit for issue {} at {}:{} — {}",
                            issue.getId(), change.filePath(), change.lineNumber(), change.description());

                } catch (Exception ex) {
                    cu = snapshot;
                    repairFailed++;
                    markIssueOutcome(issue, matchedStrategy.getName(), "FAILED", VerificationStatus.FAILED,
                            "Strategy threw exception (rolled back): " + ex.getMessage());
                    log.warn("Strategy {} threw exception on issue {} — rolled back: {}",
                            matchedStrategy.getName(), issue.getId(), ex.getMessage(), ex);
                    if (listener != null) listener.onRepairAttempt(issue, false);
                }
            }

            // Persist all staged edits for this file atomically before marking any repair as applied
            if (fileModified && !pendingRepairs.isEmpty()) {
                try {
                    writeFileAtomically(isolatedFile, cu.toString());
                    log.info("Atomically wrote repaired file to: {} ({} repair(s))",
                            isolatedFile, pendingRepairs.size());
                    for (PendingRepair pr : pendingRepairs) {
                        report.addAppliedChange(pr.change());
                        applied++;
                        markIssueOutcome(pr.issue(), pr.change().strategy(), "APPLIED",
                                VerificationStatus.UNVERIFIABLE,
                                "Repair applied to isolated copy; awaiting verification");
                        if (listener != null) listener.onRepairAttempt(pr.issue(), true);
                    }
                } catch (IOException e) {
                    log.error("Failed to write repaired file {} — rolling back {} staged repair(s): {}",
                            isolatedFile, pendingRepairs.size(), e.getMessage(), e);
                    // Ensure isolated copy file remains at original valid content
                    try {
                        writeFileAtomically(isolatedFile, originalFileContent);
                    } catch (IOException restoreEx) {
                        log.error("Could not restore isolated file {}: {}", isolatedFile, restoreEx.getMessage());
                    }
                    for (PendingRepair pr : pendingRepairs) {
                        appliedSignatures.remove(pr.signature());
                        repairFailed++;
                        markIssueOutcome(pr.issue(), pr.change().strategy(), "FAILED",
                                VerificationStatus.FAILED,
                                "Failed to write repaired file in isolated copy: " + e.getMessage());
                        if (listener != null) listener.onRepairAttempt(pr.issue(), false);
                    }
                }
            }
        }

        int totalNotApplied = repairFailed + skipped;
        RepairResult result = new RepairResult(attempted, applied, totalNotApplied, applied, repairFailed, skipped);
        log.info("Repair complete. {}", result.summary());
        return result;
    }

    /** Returns the list of registered repair strategies. */
    public List<RepairStrategy> getStrategies() {
        return Collections.unmodifiableList(strategies);
    }

    // ── Public reusable isolated-copy helpers ─────────────────────────────────

    /**
     * Copies the original project directory tree to a new temporary isolated folder,
     * skipping generated/runtime directories and embedded H2 database files while
     * preserving {@code pom.xml}, {@code src/}, configuration files, and resources.
     */
    public static Path createIsolatedWorkingCopy(Path sourceRoot) throws IOException {
        Path normalizedSource = sourceRoot.toAbsolutePath().normalize();
        Path tempDir = Files.createTempDirectory("autodebug-repaired-");
        List<String> excludedDirs = new ArrayList<>();
        List<String> excludedFiles = new ArrayList<>();

        log.info("Copying project from '{}' to isolated working copy '{}'", normalizedSource, tempDir);

        try {
            Files.walkFileTree(normalizedSource, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                    if (!dir.equals(normalizedSource) && isExcludedDirectory(dir)) {
                        String rel = normalizedSource.relativize(dir).toString();
                        excludedDirs.add(rel);
                        log.info("Excluding directory from isolated copy: {}", rel);
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    Path rel = normalizedSource.relativize(dir);
                    Path targetDir = tempDir.resolve(rel);
                    if (!Files.exists(targetDir)) {
                        Files.createDirectories(targetDir);
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    if (isExcludedFile(file)) {
                        String rel = normalizedSource.relativize(file).toString();
                        excludedFiles.add(rel);
                        log.info("Excluding file from isolated copy: {}", rel);
                        return FileVisitResult.CONTINUE;
                    }
                    Path rel = normalizedSource.relativize(file);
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
                        String rel = normalizedSource.relativize(file).toString();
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

    public static void deleteRecursivelyQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (var stream = Files.walk(dir)) {
            stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // Best-effort cleanup of temp directory
                }
            });
        } catch (IOException ignored) {
            // Best-effort cleanup of temp directory
        }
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

    // ── Private helpers ───────────────────────────────────────────────────────

    private record PendingRepair(BugIssue issue, RepairChange change, String signature) {}

    private RepairStrategy findStrategy(BugIssue issue) {
        return strategies.stream()
                .filter(s -> s.canRepair(issue))
                .findFirst()
                .orElse(null);
    }

    private String findStrategyName(BugIssue issue) {
        RepairStrategy s = findStrategy(issue);
        return s != null ? s.getName() : "NONE";
    }

    private static boolean isStructuralCategory(BugIssue.Category category) {
        return category == BugIssue.Category.RESOURCE_LEAK;
    }

    private static String buildRepairSignature(Path isolatedFile, BugIssue issue, RepairStrategy strategy) {
        return isolatedFile.toAbsolutePath().normalize().toString().replace('\\', '/')
                + ":" + issue.getLineNumber()
                + ":" + issue.getCategory()
                + ":" + strategy.getName();
    }

    private static void markIssueOutcome(BugIssue issue,
                                         String strategyName,
                                         String repairStatus,
                                         VerificationStatus verStatus,
                                         String reason) {
        issue.setRepaired("APPLIED".equals(repairStatus));
        issue.setRepairStrategy(strategyName);
        issue.setRepairStatus(repairStatus);
        issue.setVerificationStatus(verStatus);
        issue.setVerificationReason(reason);
    }

    private static String summarizeReason(String desc) {
        if (desc == null || desc.isBlank()) return "unsupported";
        String clean = desc.replace('\r', ' ').replace('\n', ' ').trim();
        return clean.length() <= 80 ? clean : clean.substring(0, 77) + "...";
    }

    private static void writeFileAtomically(Path target, String content) throws IOException {
        Path parent = target.toAbsolutePath().getParent();
        Path temp = Files.createTempFile(parent, ".autodebug-tmp-", ".java");
        try {
            Files.writeString(temp, content, StandardCharsets.UTF_8);
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            try { Files.deleteIfExists(temp); } catch (IOException ignored) {}
            throw e;
        }
    }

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
            return isolatedRoot.resolve(filePathStr);
        } catch (Exception e) {
            return null;
        }
    }
}
