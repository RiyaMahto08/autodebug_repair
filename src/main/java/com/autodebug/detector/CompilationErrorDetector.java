package com.autodebug.detector;

import com.autodebug.model.BugIssue;
import com.autodebug.model.BugIssue.SourceType;
import com.autodebug.util.MavenLocator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Runs {@code mvn compile -q} (or {@code javac}) on the target project and
 * parses the compiler output for errors.
 *
 * <p><b>Safety:</b> This detector is strictly read-only with respect to the
 * target project.  It only runs {@code mvn compile} which does not modify
 * source files; it writes only to the project's {@code target/} directory
 * which is the normal Maven output directory.
 *
 * <p><b>NOTE:</b> This is intentionally separated from the AST-based
 * {@link BugDetector} interface because it does not receive a
 * {@code CompilationUnit}.  The scanner calls
 * {@link #detectCompilationErrors(Path)} directly.
 *
 * <p>Severity: CRITICAL (the project does not compile).
 */
public class CompilationErrorDetector {

    private static final Logger log = LoggerFactory.getLogger(CompilationErrorDetector.class);

    /**
     * Maven error pattern:
     * {@code [ERROR] /path/to/File.java:[42,7] some error message}
     *
     * <p>Javac pattern (without Maven):
     * {@code /path/to/File.java:42: error: some message}
     */
    private static final Pattern MAVEN_ERROR_PATTERN = Pattern.compile(
            "\\[ERROR]\\s+(.+\\.java):\\[(\\d+),\\d+]\\s+(.+)"
    );
    private static final Pattern JAVAC_ERROR_PATTERN = Pattern.compile(
            "(.+\\.java):(\\d+):\\s+error:\\s+(.+)"
    );

    /** Maximum time (seconds) to wait for a Maven compile run. */
    private static final int TIMEOUT_SECONDS = 120;

    /**
     * Returns true if the project root contains a {@code pom.xml} file, meaning
     * Maven compilation can be attempted.
     */
    public static boolean isMavenProject(Path projectRoot) {
        return Files.isRegularFile(projectRoot.resolve("pom.xml"));
    }

    /**
     * Runs Maven compilation on the given project and returns any compilation
     * errors as {@link BugIssue}s.
     *
     * <p>Returns an empty list if:
     * <ul>
     *   <li>The project root is not a Maven project.</li>
     *   <li>Maven cannot be found on the system PATH.</li>
     *   <li>The process times out.</li>
     *   <li>Compilation succeeds (exit code 0).</li>
     * </ul>
     *
     * @param projectRoot the Maven project root containing {@code pom.xml}
     * @return list of compilation error issues (never null)
     */
    public List<BugIssue> detectCompilationErrors(Path projectRoot) {
        List<BugIssue> issues = new ArrayList<>();

        if (!isMavenProject(projectRoot)) {
            log.info("CompilationErrorDetector: no pom.xml found — skipping Maven compilation check.");
            return issues;
        }

        log.info("CompilationErrorDetector: running 'mvn compile' in {}", projectRoot);

        // Locate mvn executable via shared MavenLocator
        String mvnCmd = MavenLocator.findMvnCommand();
        if (mvnCmd == null) {
            log.warn("CompilationErrorDetector: 'mvn' not found on PATH — skipping.");
            return issues;
        }

        ProcessBuilder pb = new ProcessBuilder(mvnCmd, "compile", "--batch-mode", "-q", "-f",
                projectRoot.resolve("pom.xml").toAbsolutePath().toString());
        pb.redirectErrorStream(true); // merge stdout + stderr
        pb.directory(projectRoot.toFile());

        Process process;
        try {
            process = pb.start();
        } catch (IOException e) {
            log.warn("CompilationErrorDetector: could not start Maven process: {}", e.getMessage());
            return issues;
        }

        List<String> outputLines = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                outputLines.add(line);
            }
        } catch (IOException e) {
            log.warn("CompilationErrorDetector: error reading Maven output: {}", e.getMessage());
        }

        boolean finished;
        try {
            finished = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            log.warn("CompilationErrorDetector: interrupted while waiting for Maven.");
            return issues;
        }

        if (!finished) {
            process.destroyForcibly();
            log.warn("CompilationErrorDetector: Maven compile timed out after {} seconds.", TIMEOUT_SECONDS);
            return issues;
        }

        int exitCode = process.exitValue();
        log.info("CompilationErrorDetector: Maven exited with code {}", exitCode);

        if (exitCode == 0) {
            // Compiled successfully — no errors
            return issues;
        }

        // Parse error lines
        for (String line : outputLines) {
            BugIssue issue = tryParseMavenError(line);
            if (issue == null) issue = tryParseJavacError(line);
            if (issue != null) issues.add(issue);
        }

        if (issues.isEmpty() && exitCode != 0) {
            // Maven failed but we couldn't parse specific errors — emit a general issue
            String summary = outputLines.stream()
                    .filter(l -> l.contains("[ERROR]") || l.contains("BUILD FAILURE"))
                    .reduce("", (a, b) -> a.isEmpty() ? b : a + "; " + b);
            log.warn("CompilationErrorDetector: Maven failed but no structured errors parsed. Summary: {}", summary);
            issues.add(new BugIssue(
                    BugIssue.Severity.CRITICAL,
                    BugIssue.Category.COMPILATION_ERROR,
                    SourceType.COMPILATION,
                    projectRoot.toString(),
                    -1,
                    "Maven compilation failed (exit code " + exitCode + "): " + truncate(summary, 200),
                    "Run 'mvn compile' in the project directory and examine the output for the root cause."
            ));
        }

        log.info("CompilationErrorDetector: found {} compilation error(s).", issues.size());
        return issues;
    }

    // ── Private helpers ──────────────────────────────────────────────────────

    private BugIssue tryParseMavenError(String line) {
        Matcher m = MAVEN_ERROR_PATTERN.matcher(line.trim());
        if (!m.matches()) return null;

        String filePath = m.group(1).trim();
        int lineNumber;
        try { lineNumber = Integer.parseInt(m.group(2)); }
        catch (NumberFormatException e) { lineNumber = -1; }
        String message = m.group(3).trim();

        return new BugIssue(
                BugIssue.Severity.CRITICAL,
                BugIssue.Category.COMPILATION_ERROR,
                SourceType.COMPILATION,
                filePath,
                lineNumber,
                "Compilation error: " + message,
                "Fix the compilation error. This is an actual compiler error, not a heuristic."
        );
    }

    private BugIssue tryParseJavacError(String line) {
        Matcher m = JAVAC_ERROR_PATTERN.matcher(line.trim());
        if (!m.matches()) return null;

        String filePath = m.group(1).trim();
        int lineNumber;
        try { lineNumber = Integer.parseInt(m.group(2)); }
        catch (NumberFormatException e) { lineNumber = -1; }
        String message = m.group(3).trim();

        return new BugIssue(
                BugIssue.Severity.CRITICAL,
                BugIssue.Category.COMPILATION_ERROR,
                SourceType.COMPILATION,
                filePath,
                lineNumber,
                "Compilation error: " + message,
                "Fix the compilation error. This is an actual compiler error, not a heuristic."
        );
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
