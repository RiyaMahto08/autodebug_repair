package com.autodebug.scanner;

import com.autodebug.collection.IssueSignatureSet;
import com.autodebug.detector.BugDetector;
import com.autodebug.detector.CompilationErrorDetector;
import com.autodebug.detector.EmptyCatchDetector;
import com.autodebug.detector.MagicNumberDetector;
import com.autodebug.detector.NullDereferenceDetector;
import com.autodebug.detector.ParseErrorDetector;
import com.autodebug.detector.ResourceLeakDetector;
import com.autodebug.detector.StringComparisonDetector;
import com.autodebug.model.BugIssue;
import com.autodebug.model.BugReport;
import com.autodebug.util.JavaParserFactory;
import com.github.javaparser.ParseResult;
import com.github.javaparser.Problem;
import com.github.javaparser.TokenRange;
import com.github.javaparser.ast.CompilationUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;

/**
 * Real implementation of {@link ProjectScanner}.
 *
 * <p>Algorithm:
 * <ol>
 *   <li>Walk the project tree and collect all {@code .java} files.</li>
 *   <li>Detect whether the project uses Maven ({@code pom.xml} present).</li>
 *   <li>For each Java file, parse it with JavaParser and run all registered
 *       {@link BugDetector}s.</li>
 *   <li>If Maven is available, run {@code mvn compile} to collect actual
 *       compilation errors.</li>
 * </ol>
 *
 * <p><b>Safety:</b> this scanner never modifies any file in the target project.
 * All writes are to the project's own {@code target/} directory (Maven's normal
 * output) and only when Maven compilation is explicitly requested.
 */
public class BasicProjectScanner implements ProjectScanner {

    private static final Logger log = LoggerFactory.getLogger(BasicProjectScanner.class);

    /** AST-based detectors, applied to every successfully parsed .java file. */
    private final List<BugDetector> astDetectors = List.of(
            new ParseErrorDetector(),
            new NullDereferenceDetector(),
            new EmptyCatchDetector(),
            new ResourceLeakDetector(),
            new StringComparisonDetector(),
            new MagicNumberDetector()
    );

    /** Compilation-error detector (runs Maven, not AST-based). */
    private final CompilationErrorDetector compilationDetector = new CompilationErrorDetector();

    @Override
    public BugReport scan(Path projectRoot, ScanProgressListener listener) throws ScanException {
        log.info("Starting real scan of project: {} (JavaParser language level: {})",
                projectRoot, JavaParserFactory.LANGUAGE_LEVEL);

        if (!Files.isDirectory(projectRoot)) {
            throw new ScanException(
                    "Project root does not exist or is not a directory: " + projectRoot);
        }

        String projectName = projectRoot.getFileName() != null
                ? projectRoot.getFileName().toString()
                : projectRoot.toString();

        BugReport report = new BugReport(projectName, projectRoot);
        long startMs = System.currentTimeMillis();

        // ── 1. Walk and collect .java files ───────────────────────────────────
        List<Path> javaFiles = collectJavaFiles(projectRoot);
        int total = javaFiles.size();
        report.setFilesScanned(total);
        log.info("Found {} Java source file(s) in {}", total, projectRoot);

        // ── 2. AST-based analysis ─────────────────────────────────────────────
        IssueSignatureSet seenIssues = new IssueSignatureSet();
        for (int i = 0; i < total; i++) {
            Path file = javaFiles.get(i);

            if (Thread.currentThread().isInterrupted()) {
                log.info("Scan interrupted by user.");
                break;
            }

            if (listener != null) {
                listener.onProgress(file.getFileName().toString(), i + 1, total);
            }

            analyseFile(file, report, seenIssues);
        }

        // ── 3. Maven compilation errors (if applicable) ───────────────────────
        boolean isMaven = CompilationErrorDetector.isMavenProject(projectRoot);
        if (isMaven) {
            log.info("Maven project detected — running compilation check.");
            if (listener != null) {
                listener.onProgress("mvn compile", total, total);
            }
            try {
                List<BugIssue> compilationIssues =
                        compilationDetector.detectCompilationErrors(projectRoot);
                for (BugIssue issue : compilationIssues) {
                    if (seenIssues.add(issue)) {
                        report.addIssue(issue);
                    }
                }
                log.info("Compilation check found {} issue(s).", compilationIssues.size());
            } catch (Exception e) {
                log.warn("Compilation check failed unexpectedly: {}", e.getMessage(), e);
            }
        }

        report.setScanDurationMs(System.currentTimeMillis() - startMs);
        log.info("Scan complete. Files: {}, Issues: {}, Duration: {} ms",
                total, report.getTotalIssues(), report.getScanDurationMs());
        return report;
    }

    // ── Private helpers ───────────────────────────────────────────────────────

    /**
     * Walks the project tree and returns all {@code .java} files found,
     * excluding common non-source directories (test results, target, .git, etc.).
     */
    private List<Path> collectJavaFiles(Path root) throws ScanException {
        List<Path> files = new ArrayList<>();
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {

                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    String name = dir.getFileName() != null ? dir.getFileName().toString() : "";
                    // Skip common non-source directories to avoid reading build outputs
                    if (name.equals("target") || name.equals(".git") || name.equals(".svn")
                            || name.equals("build") || name.equals("out") || name.equals("node_modules")) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    // Skip demo_project when scanning the parent repository
                    if (!dir.equals(root) && name.equals("demo_project")) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (file.toString().endsWith(".java")) {
                        files.add(file);
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    log.warn("Could not access file: {} — {}", file, exc.getMessage());
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new ScanException("Error walking project tree: " + e.getMessage(), e);
        }
        return files;
    }

    /**
     * Parses a single Java file with JavaParser and runs all AST detectors.
     * Any parse failure is recorded as a CRITICAL issue rather than aborting
     * the entire scan.
     */
    private void analyseFile(Path file, BugReport report, IssueSignatureSet seenIssues) {
        String filePath = file.toAbsolutePath().toString();

        CompilationUnit cu;
        try {
            ParseResult<CompilationUnit> parseResult = JavaParserFactory.createParser().parse(file);
            if (!parseResult.isSuccessful() || parseResult.getResult().isEmpty()) {
                log.warn("JavaParser ({}) could not parse {}: {}",
                        JavaParserFactory.LANGUAGE_LEVEL, filePath, parseResult.getProblems());
                for (Problem problem : parseResult.getProblems()) {
                    int line = problem.getLocation()
                            .flatMap(TokenRange::toRange)
                            .map(r -> r.begin.line)
                            .orElse(-1);
                    BugIssue parseIssue = new BugIssue(
                            BugIssue.Severity.CRITICAL,
                            BugIssue.Category.OTHER,
                            filePath,
                            line,
                            "Fatal parse error (file could not be parsed at all): " + problem.getMessage(),
                            "Fix the syntax error. The file is syntactically invalid and cannot be compiled."
                    );
                    if (seenIssues.add(parseIssue)) {
                        report.addIssue(parseIssue);
                    }
                }
                return;
            }
            cu = parseResult.getResult().get();
        } catch (IOException e) {
            log.warn("Could not read file {}: {}", filePath, e.getMessage());
            return;
        }

        // Run each AST-based detector
        for (BugDetector detector : astDetectors) {
            try {
                List<BugIssue> issues = detector.detect(cu, filePath);
                for (BugIssue issue : issues) {
                    if (seenIssues.add(issue)) {
                        report.addIssue(issue);
                    }
                }
                if (!issues.isEmpty()) {
                    log.debug("{} found {} issue(s) in {}",
                            detector.getName(), issues.size(),
                            file.getFileName());
                }
            } catch (Exception e) {
                // Detector bug must not abort the whole scan
                log.error("Detector {} threw an unexpected exception on {}: {}",
                        detector.getName(), filePath, e.getMessage(), e);
            }
        }
    }
}
