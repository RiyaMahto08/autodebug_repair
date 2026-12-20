package com.autodebug.verifier;

import com.autodebug.model.BugIssue;
import com.autodebug.model.BugReport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Concrete implementation of {@link VerificationEngine}.
 *
 * <p>Verifies the repaired code by executing real compiler and test processes:
 * <ul>
 *   <li>For Maven projects: executes {@code mvn test --batch-mode} on the isolated working copy,
 *       analyzing the process exit code, Maven logs, and Surefire test reports.</li>
 *   <li>For non-Maven projects: invokes {@code javac} on all Java source files.</li>
 * </ul>
 *
 * <p>Correctly distinguishes between:
 * <ol>
 *   <li><b>Compilation failure</b> (the code cannot compile).</li>
 *   <li><b>Test failure</b> (the code compiled, but one or more tests failed).</li>
 *   <li><b>Successful verification</b> (both compilation and tests passed).</li>
 * </ol>
 */
public class DefaultVerificationEngine implements VerificationEngine {

    private static final Logger log = LoggerFactory.getLogger(DefaultVerificationEngine.class);

    private static final int TIMEOUT_SECONDS = 180;

    private static final Pattern SUREFIRE_TESTS_PATTERN =
            Pattern.compile("tests=\"(\\d+)\"");
    private static final Pattern SUREFIRE_FAILURES_PATTERN =
            Pattern.compile("failures=\"(\\d+)\"");
    private static final Pattern SUREFIRE_ERRORS_PATTERN =
            Pattern.compile("errors=\"(\\d+)\"");

    @Override
    public VerificationResult verify(BugReport report) {
        if (report == null) {
            return new VerificationResult(false, false, 0, 0, "No BugReport provided for verification");
        }

        Path originalRoot = report.getProjectRoot() != null
                ? report.getProjectRoot().toAbsolutePath().normalize()
                : null;
        Path repairedRoot = report.getRepairedRoot() != null
                ? report.getRepairedRoot().toAbsolutePath().normalize()
                : null;

        log.info("Verification requested. Original project root: {} | Repaired working copy: {}",
                originalRoot, repairedRoot);

        if (repairedRoot == null) {
            String msg = "Verification failed: no isolated repaired working copy (repairedRoot) is available. "
                    + "Refusing to fall back to the original project directory: " + originalRoot;
            log.error(msg);
            markIssuesVerified(report, false);
            return new VerificationResult(false, false, 0, 0, msg);
        }

        if (originalRoot != null && repairedRoot.equals(originalRoot)) {
            String msg = "Verification failed: repairedRoot points to the original project directory ("
                    + originalRoot + "). Refusing to run verification against original files.";
            log.error(msg);
            markIssuesVerified(report, false);
            return new VerificationResult(false, false, 0, 0, msg);
        }

        if (!Files.isDirectory(repairedRoot)) {
            String msg = "Verification target directory does not exist: " + repairedRoot;
            log.error(msg);
            markIssuesVerified(report, false);
            return new VerificationResult(false, false, 0, 0, msg);
        }

        log.info("Starting verification strictly on isolated repaired copy: {}", repairedRoot);

        boolean isMaven = Files.isRegularFile(repairedRoot.resolve("pom.xml"));
        VerificationResult result;
        if (isMaven) {
            result = verifyMavenProject(repairedRoot);
        } else {
            result = verifyNonMavenProject(repairedRoot);
        }

        // Update issue verification states based on the actual result
        markIssuesVerified(report, result.isFullyVerified());

        return result;
    }

    private void markIssuesVerified(BugReport report, boolean fullyVerified) {
        for (BugIssue issue : report.getIssues()) {
            issue.setVerified(fullyVerified && issue.isRepaired());
        }
    }

    // ── Maven Verification ────────────────────────────────────────────────────

    private VerificationResult verifyMavenProject(Path projectRoot) {
        String mvnCmd = findMvnCommand();
        if (mvnCmd == null) {
            return new VerificationResult(false, false, 0, 0,
                    "Maven executable ('mvn' / 'mvn.cmd') could not be found on PATH");
        }

        Path normalizedRoot = projectRoot.toAbsolutePath().normalize();
        Path pomFile = normalizedRoot.resolve("pom.xml").toAbsolutePath().normalize();
        log.info("Running Maven verification with command '{}' in '{}' using pom.xml '{}'",
                mvnCmd, normalizedRoot, pomFile);
        ProcessBuilder pb = new ProcessBuilder(mvnCmd, "test", "--batch-mode", "-f", pomFile.toString());
        pb.directory(normalizedRoot.toFile());
        pb.redirectErrorStream(true);

        List<String> outputLines = new ArrayList<>();
        int exitCode;

        try {
            Process process = pb.start();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    outputLines.add(line);
                }
            }

            boolean finished = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return new VerificationResult(false, false, 0, 0,
                        "Maven verification timed out after " + TIMEOUT_SECONDS + " seconds");
            }
            exitCode = process.exitValue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new VerificationResult(false, false, 0, 0, "Maven verification process was interrupted");
        } catch (IOException e) {
            return new VerificationResult(false, false, 0, 0,
                    "Failed to launch Maven process: " + e.getMessage());
        }

        log.info("Maven test execution finished on '{}' (pom: '{}') with exit code {}",
                normalizedRoot, pomFile, exitCode);

        // Parse Surefire reports if available
        SurefireCounts counts = parseSurefireReports(projectRoot.resolve("target/surefire-reports"));

        if (exitCode == 0) {
            String details = String.format("Verification passed: project compiled cleanly and %d test(s) passed (exit code 0)",
                    counts.total);
            return new VerificationResult(true, true, counts.total, 0, details);
        }

        // Determine whether this was a compilation failure or test failure
        boolean isCompilationFailure = outputLines.stream().anyMatch(line ->
                line.contains("COMPILATION ERROR") ||
                line.contains("Compilation failure") ||
                line.contains("maven-compiler-plugin") && line.contains("compile")
        );

        if (isCompilationFailure) {
            String compilerErrors = outputLines.stream()
                    .filter(l -> l.contains("[ERROR]") && !l.contains("BUILD FAILURE") && !l.contains("Help 1"))
                    .limit(5)
                    .reduce("", (a, b) -> a.isEmpty() ? b : a + "\n" + b);

            String details = "Compilation failed (exit code " + exitCode + "):\n"
                    + (compilerErrors.isBlank() ? "See Maven output for compilation details" : compilerErrors);
            return new VerificationResult(false, false, counts.total, counts.failed, details);
        }

        // If not a compilation failure, it's a test failure
        int totalTests = counts.total > 0 ? counts.total : 0;
        int failedTests = counts.failed > 0 ? counts.failed : 1;
        String details = String.format("Compilation succeeded, but %d of %d tests failed (exit code %d)",
                failedTests, totalTests, exitCode);

        return new VerificationResult(true, false, totalTests, failedTests, details);
    }

    // ── Non-Maven Verification (javac) ────────────────────────────────────────

    private VerificationResult verifyNonMavenProject(Path projectRoot) {
        List<Path> javaFiles = new ArrayList<>();
        try {
            Files.walkFileTree(projectRoot, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    String name = dir.getFileName() != null ? dir.getFileName().toString() : "";
                    if (name.equals("target") || name.equals(".git") || name.equals("build")) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (file.toString().endsWith(".java")) {
                        javaFiles.add(file);
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            return new VerificationResult(false, false, 0, 0,
                    "Failed to scan Java files for verification: " + e.getMessage());
        }

        if (javaFiles.isEmpty()) {
            return new VerificationResult(true, true, 0, 0, "No Java files to compile (verified)");
        }

        List<String> javacCmd = new ArrayList<>();
        javacCmd.add(findJavacCommand());
        for (Path f : javaFiles) {
            javacCmd.add(f.toAbsolutePath().toString());
        }

        ProcessBuilder pb = new ProcessBuilder(javacCmd);
        pb.directory(projectRoot.toFile());
        pb.redirectErrorStream(true);

        List<String> outputLines = new ArrayList<>();
        int exitCode;
        try {
            Process process = pb.start();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    outputLines.add(line);
                }
            }
            boolean finished = process.waitFor(60, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return new VerificationResult(false, false, 0, 0, "javac compilation timed out");
            }
            exitCode = process.exitValue();
        } catch (Exception e) {
            return new VerificationResult(false, false, 0, 0, "Failed to run javac: " + e.getMessage());
        }

        if (exitCode == 0) {
            return new VerificationResult(true, true, 0, 0,
                    "javac compilation passed (" + javaFiles.size() + " files verified, no automated test runner configured)");
        } else {
            String errSummary = String.join("\n", outputLines);
            return new VerificationResult(false, false, 0, 0,
                    "javac compilation failed (exit code " + exitCode + "):\n" + errSummary);
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private record SurefireCounts(int total, int failed) {}

    private SurefireCounts parseSurefireReports(Path surefireDir) {
        if (!Files.isDirectory(surefireDir)) {
            return new SurefireCounts(0, 0);
        }

        int total = 0;
        int failed = 0;

        try (DirectoryStream<Path> stream = Files.newDirectoryStream(surefireDir, "*.xml")) {
            for (Path xmlFile : stream) {
                String content = Files.readString(xmlFile);

                Matcher mTests = SUREFIRE_TESTS_PATTERN.matcher(content);
                if (mTests.find()) {
                    try { total += Integer.parseInt(mTests.group(1)); } catch (NumberFormatException ignored) {}
                }

                Matcher mFailures = SUREFIRE_FAILURES_PATTERN.matcher(content);
                if (mFailures.find()) {
                    try { failed += Integer.parseInt(mFailures.group(1)); } catch (NumberFormatException ignored) {}
                }

                Matcher mErrors = SUREFIRE_ERRORS_PATTERN.matcher(content);
                if (mErrors.find()) {
                    try { failed += Integer.parseInt(mErrors.group(1)); } catch (NumberFormatException ignored) {}
                }
            }
        } catch (IOException e) {
            log.warn("Could not read surefire reports from {}: {}", surefireDir, e.getMessage());
        }

        return new SurefireCounts(total, failed);
    }

    private String findMvnCommand() {
        boolean isWin = System.getProperty("os.name", "").toLowerCase().contains("win");
        List<String> candidates = new ArrayList<>();

        if (isWin) {
            candidates.add("mvn.cmd");
            candidates.add("mvn");
            // Check known location
            String userHome = System.getProperty("user.home", "");
            candidates.add(userHome + "\\Downloads\\apache-maven-3.10.0-bin\\apache-maven-3.10.0\\bin\\mvn.cmd");
        } else {
            candidates.add("mvn");
        }

        for (String cmd : candidates) {
            try {
                Process p = new ProcessBuilder(cmd, "--version")
                        .redirectErrorStream(true)
                        .start();
                boolean finished = p.waitFor(5, TimeUnit.SECONDS);
                if (finished && p.exitValue() == 0) {
                    return cmd;
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private String findJavacCommand() {
        String javaHome = System.getProperty("java.home");
        if (javaHome != null) {
            boolean isWin = System.getProperty("os.name", "").toLowerCase().contains("win");
            String exe = isWin ? "javac.exe" : "javac";
            Path javacPath = Paths.get(javaHome, "bin", exe);
            if (Files.isExecutable(javacPath)) {
                return javacPath.toAbsolutePath().toString();
            }
        }
        return "javac";
    }
}

