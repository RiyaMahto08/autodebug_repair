package com.autodebug.verifier;

import com.autodebug.model.BugIssue;
import com.autodebug.model.BugReport;
import com.autodebug.model.RepairChange;
import com.autodebug.model.RepairVerificationResult;
import com.autodebug.model.VerificationStatus;
import com.autodebug.repair.DefaultRepairEngine;
import com.autodebug.util.JavaParserFactory;
import com.autodebug.util.MavenLocator;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ast.CompilationUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Concrete implementation of {@link VerificationEngine} with individual per-repair verification.
 *
 * <p>Key guarantees:
 * <ul>
 *   <li>Strictly verifies {@code report.getRepairedRoot()} — NEVER falls back to {@code projectRoot}.</li>
 *   <li>Clears stale Surefire XML/TXT reports before running Maven tests.</li>
 *   <li>Parses per-class and per-testcase Surefire XML results via DOM (no stale or regex miscounts).</li>
 *   <li>Runs a temporary isolated baseline check against unmodified original sources when failures
 *       occur, distinguishing <b>pre-existing</b> failures from <b>newly introduced</b> failures.</li>
 *   <li>Classifies each repair individually as {@link VerificationStatus#VERIFIED},
 *       {@link VerificationStatus#FAILED}, or {@link VerificationStatus#UNVERIFIABLE} based on real
 *       compilation and test evidence — never falsely claiming success without evidence.</li>
 * </ul>
 */
public class DefaultVerificationEngine implements VerificationEngine {

    private static final Logger log = LoggerFactory.getLogger(DefaultVerificationEngine.class);

    private static final int TIMEOUT_SECONDS = 180;

    private static final Pattern MAVEN_ERROR_PATTERN = Pattern.compile(
            "\\[ERROR]\\s+(.+\\.java):\\[(\\d+),\\d+]\\s+(.+)"
    );
    private static final Pattern JAVAC_ERROR_PATTERN = Pattern.compile(
            "(.+\\.java):(\\d+):\\s+error:\\s+(.+)"
    );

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
        Path backupRoot = report.getBackupRoot() != null
                ? report.getBackupRoot().toAbsolutePath().normalize()
                : null;

        log.info("Verification requested. Original project root: {} | Repaired root: {} | Backup root: {}",
                originalRoot, repairedRoot, backupRoot);

        if (repairedRoot == null) {
            String msg = "Verification failed: no isolated repaired working copy (repairedRoot) is available. "
                    + "Refusing to fall back to the original project directory: " + originalRoot;
            log.error(msg);
            return failAllAndRecord(report, msg, true);
        }

        boolean isInPlaceWithBackup = originalRoot != null
                && repairedRoot.equals(originalRoot)
                && backupRoot != null
                && Files.isDirectory(backupRoot);

        if (originalRoot != null && repairedRoot.equals(originalRoot) && !isInPlaceWithBackup) {
            String msg = "Verification failed: repairedRoot points to the original project directory ("
                    + originalRoot + ") without a backup copy. Refusing to run verification against unbacked original files.";
            log.error(msg);
            return failAllAndRecord(report, msg, true);
        }

        if (!Files.isDirectory(repairedRoot)) {
            String msg = "Verification target directory does not exist: " + repairedRoot;
            log.error(msg);
            return failAllAndRecord(report, msg, true);
        }

        // For in-place repairs, compare diffs and baseline against the untouched backup directory
        Path referenceOriginalRoot = isInPlaceWithBackup ? backupRoot : originalRoot;

        log.info("Starting verification strictly on repaired root: {} (reference baseline: {})",
                repairedRoot, referenceOriginalRoot);

        boolean isMaven = Files.isRegularFile(repairedRoot.resolve("pom.xml"));
        if (isMaven) {
            return verifyMavenProject(report, referenceOriginalRoot, repairedRoot);
        } else {
            return verifyNonMavenProject(report, referenceOriginalRoot, repairedRoot);
        }
    }

    // ── Maven Verification ────────────────────────────────────────────────────

    private VerificationResult verifyMavenProject(BugReport report, Path originalRoot, Path repairedRoot) {
        String mvnCmd = MavenLocator.findMvnCommand();
        if (mvnCmd == null) {
            String msg = "Maven executable ('mvn' / 'mvn.cmd') could not be found on PATH or MAVEN_HOME";
            return recordAllUnverifiable(report, msg, false, false, 0, 0);
        }

        // Clear any stale Surefire reports before executing tests
        cleanSurefireReports(repairedRoot.resolve("target/surefire-reports"));

        ExecutionOutcome repairedRun = runMavenGoal(mvnCmd, repairedRoot, "test");
        if (repairedRun.executionError != null) {
            return recordAllUnverifiable(report, repairedRun.executionError, false, false, 0, 0);
        }

        boolean hasAppliedRepairs = report.getIssues().stream().anyMatch(BugIssue::isRepaired);
        boolean needsBaseline = hasAppliedRepairs
                && originalRoot != null
                && Files.isDirectory(originalRoot)
                && (!repairedRun.compilationPassed || repairedRun.counts.failed > 0 || repairedRun.exitCode != 0);

        ExecutionOutcome baselineRun = null;
        if (needsBaseline) {
            baselineRun = runBaselineMaven(mvnCmd, originalRoot, repairedRun.compilationPassed);
        }

        // Detect newly introduced compile errors & test failures relative to baseline
        Set<String> newCompileErrors = new LinkedHashSet<>();
        Set<String> newTestFailures = new LinkedHashSet<>();
        Set<String> preExistingTestFailures = new LinkedHashSet<>();
        Set<String> preExistingCompileErrorFiles = new HashSet<>();

        if (repairedRun.compilationPassed) {
            if (baselineRun != null && baselineRun.compilationPassed) {
                for (String failedTc : repairedRun.failedTestCases) {
                    if (baselineRun.failedTestCases.contains(failedTc)) {
                        preExistingTestFailures.add(failedTc);
                    } else {
                        newTestFailures.add(failedTc);
                    }
                }
            } else {
                // No baseline available (or baseline didn't compile) — treat failures conservatively as new
                newTestFailures.addAll(repairedRun.failedTestCases);
            }
        } else {
            if (baselineRun != null) {
                for (CompileError err : repairedRun.compileErrors) {
                    if (!baselineRun.compileErrors.contains(err)) {
                        newCompileErrors.add(err.toString());
                    } else {
                        preExistingCompileErrorFiles.add(err.relativeFile());
                    }
                }
            } else {
                for (CompileError err : repairedRun.compileErrors) {
                    newCompileErrors.add(err.toString());
                }
            }
        }

        // Index applied changes by issue UUID
        Map<String, RepairChange> changesByIssueId = indexChanges(report);

        // Classify every issue individually based on evidence
        List<RepairVerificationResult> issueResults = new ArrayList<>();
        int verifiedCount = 0;
        int failedCount = 0;
        int unverifiableCount = 0;

        for (BugIssue issue : report.getIssues()) {
            RepairChange change = changesByIssueId.get(issue.getId());
            String strategy = resolveStrategy(issue, change);
            String repairStatus = resolveRepairStatus(issue, change);

            RepairVerificationResult rvr;
            if (!issue.isRepaired()) {
                if ("FAILED".equals(repairStatus)) {
                    String reason = issue.getVerificationReason() != null
                            ? issue.getVerificationReason()
                            : "Automated repair failed to apply";
                    rvr = new RepairVerificationResult(
                            issue.getId(), issue.getFilePath(), issue.getLineNumber(),
                            strategy, "FAILED", VerificationStatus.FAILED, reason, 0, 0);
                } else {
                    String reason = issue.getVerificationReason() != null
                            ? issue.getVerificationReason()
                            : "No safe automated repair strategy for " + issue.getCategory();
                    rvr = new RepairVerificationResult(
                            issue.getId(), issue.getFilePath(), issue.getLineNumber(),
                            strategy, "SKIPPED", VerificationStatus.UNVERIFIABLE, reason, 0, 0);
                }
            } else {
                rvr = classifyAppliedMavenRepair(
                        issue, strategy, originalRoot, repairedRoot,
                        repairedRun, baselineRun,
                        newCompileErrors, preExistingCompileErrorFiles,
                        newTestFailures, preExistingTestFailures
                );
            }

            applyOutcomeToIssue(issue, rvr);
            issueResults.add(rvr);
            switch (rvr.status()) {
                case VERIFIED -> verifiedCount++;
                case FAILED -> failedCount++;
                case UNVERIFIABLE -> unverifiableCount++;
            }
        }

        report.setIssueVerifications(issueResults);

        boolean hasSurefireEvidence = repairedRun.surefireReadable && repairedRun.counts.total > 0;
        boolean testsPassed;
        int totalTests = repairedRun.counts.total;
        int totalFailed = repairedRun.counts.failed;

        if (!repairedRun.compilationPassed) {
            testsPassed = false;
        } else if (repairedRun.exitCode == 0 && hasSurefireEvidence && totalFailed == 0) {
            testsPassed = true;
        } else if (repairedRun.exitCode == 0 && !hasSurefireEvidence) {
            // Do NOT falsely claim tests passed when 0 tests ran or Surefire reports are missing
            testsPassed = false;
        } else {
            testsPassed = false;
            if (totalFailed == 0) {
                totalFailed = 1;
            }
        }

        String details = buildMavenSummary(
                repairedRun, baselineRun != null,
                newCompileErrors.size(), newTestFailures.size(), preExistingTestFailures.size(),
                verifiedCount, failedCount, unverifiableCount, hasSurefireEvidence
        );

        log.info("Verification complete: {}", details);
        return new VerificationResult(
                repairedRun.compilationPassed,
                testsPassed,
                totalTests,
                totalFailed,
                details,
                issueResults,
                verifiedCount,
                failedCount,
                unverifiableCount,
                newCompileErrors.size(),
                newTestFailures.size(),
                baselineRun != null
        );
    }

    private RepairVerificationResult classifyAppliedMavenRepair(
            BugIssue issue,
            String strategy,
            Path originalRoot,
            Path repairedRoot,
            ExecutionOutcome repairedRun,
            ExecutionOutcome baselineRun,
            Set<String> newCompileErrors,
            Set<String> preExistingCompileErrorFiles,
            Set<String> newTestFailures,
            Set<String> preExistingTestFailures) {

        String relFile = relativizeNormalized(originalRoot, repairedRoot, issue.getFilePath());

        // 0. Verify repaired file actually exists on disk, changed from original, and parses cleanly
        RepairVerificationResult integrityFailure = verifyRepairedFileIntegrity(
                issue, strategy, originalRoot, repairedRoot, relFile);
        if (integrityFailure != null) {
            return integrityFailure;
        }

        // 1. Check compilation outcome
        if (!repairedRun.compilationPassed) {
            List<CompileError> errorsInThisFile = repairedRun.compileErrors.stream()
                    .filter(e -> pathsMatch(e.relativeFile(), relFile))
                    .toList();

            if (!errorsInThisFile.isEmpty()) {
                boolean hasNewInFile = baselineRun == null || errorsInThisFile.stream()
                        .anyMatch(e -> !baselineRun.compileErrors.contains(e));
                if (hasNewInFile) {
                    return new RepairVerificationResult(
                            issue.getId(), issue.getFilePath(), issue.getLineNumber(),
                            strategy, "APPLIED", VerificationStatus.FAILED,
                            "Newly introduced compilation error in repaired file: " + errorsInThisFile.get(0).message(),
                            0, 0);
                } else {
                    return new RepairVerificationResult(
                            issue.getId(), issue.getFilePath(), issue.getLineNumber(),
                            strategy, "APPLIED", VerificationStatus.UNVERIFIABLE,
                            "Pre-existing compilation error in repaired file prevented verification: "
                                    + errorsInThisFile.get(0).message(),
                            0, 0);
                }
            }

            if (!newCompileErrors.isEmpty()) {
                return new RepairVerificationResult(
                        issue.getId(), issue.getFilePath(), issue.getLineNumber(),
                        strategy, "APPLIED", VerificationStatus.FAILED,
                        "Newly introduced compilation error after repair: " + newCompileErrors.iterator().next(),
                        0, 0);
            }

            String blocker = preExistingCompileErrorFiles.isEmpty()
                    ? "another file"
                    : preExistingCompileErrorFiles.iterator().next();
            return new RepairVerificationResult(
                    issue.getId(), issue.getFilePath(), issue.getLineNumber(),
                    strategy, "APPLIED", VerificationStatus.UNVERIFIABLE,
                    "Pre-existing compilation error in unrelated file (" + blocker + ") prevented test execution",
                    0, 0);
        }

        // 2. Compiled cleanly — check Surefire test metadata
        if (!repairedRun.surefireReadable || repairedRun.counts.total == 0) {
            return new RepairVerificationResult(
                    issue.getId(), issue.getFilePath(), issue.getLineNumber(),
                    strategy, "APPLIED", VerificationStatus.UNVERIFIABLE,
                    "Compiled cleanly, but no Surefire test evidence was produced (0 tests executed or reports missing)",
                    0, 0);
        }

        // 3. Look up targeted test suites matching the repaired class name
        String classSimpleName = extractSimpleClassName(issue.getFilePath());
        List<SuiteResult> targetedSuites = findMatchingSuites(repairedRun.suites, classSimpleName);

        if (!targetedSuites.isEmpty()) {
            int tTotal = targetedSuites.stream().mapToInt(SuiteResult::tests).sum();
            int tFailed = targetedSuites.stream().mapToInt(SuiteResult::failed).sum();
            String suiteNames = String.join(", ", targetedSuites.stream().map(SuiteResult::name).toList());

            if (tTotal > 0 && tFailed == 0) {
                String extra = "";
                if (repairedRun.counts.failed > 0) {
                    extra = preExistingTestFailures.isEmpty()
                            ? " (note: " + repairedRun.counts.failed + " unrelated test failure(s) elsewhere)"
                            : " (note: unrelated pre-existing failure(s): " + truncateSet(preExistingTestFailures) + ")";
                }
                return new RepairVerificationResult(
                        issue.getId(), issue.getFilePath(), issue.getLineNumber(),
                        strategy, "APPLIED", VerificationStatus.VERIFIED,
                        "Compiled cleanly and targeted test(s) passed: " + suiteNames
                                + " (" + tTotal + "/" + tTotal + ")" + extra,
                        tTotal, 0);
            }

            // Targeted test failed — distinguish newly introduced vs pre-existing
            List<String> targetedFailedCases = targetedSuites.stream()
                    .flatMap(s -> s.failedCases().stream())
                    .toList();
            boolean anyNewRegression = baselineRun == null || !baselineRun.compilationPassed
                    || targetedFailedCases.stream().anyMatch(newTestFailures::contains);

            if (anyNewRegression) {
                return new RepairVerificationResult(
                        issue.getId(), issue.getFilePath(), issue.getLineNumber(),
                        strategy, "APPLIED", VerificationStatus.FAILED,
                        "Targeted test failure/regression introduced in " + suiteNames
                                + ": " + truncateList(targetedFailedCases),
                        tTotal, tFailed);
            } else {
                return new RepairVerificationResult(
                        issue.getId(), issue.getFilePath(), issue.getLineNumber(),
                        strategy, "APPLIED", VerificationStatus.UNVERIFIABLE,
                        "Pre-existing failure(s) in targeted test " + suiteNames
                                + " (no new regression introduced): " + truncateList(targetedFailedCases),
                        tTotal, tFailed);
            }
        }

        // 4. No dedicated targeted test suite — rely on full suite result
        if (repairedRun.exitCode == 0 && repairedRun.counts.failed == 0) {
            return new RepairVerificationResult(
                    issue.getId(), issue.getFilePath(), issue.getLineNumber(),
                    strategy, "APPLIED", VerificationStatus.VERIFIED,
                    "Compiled cleanly and full test suite passed (" + repairedRun.counts.total + "/"
                            + repairedRun.counts.total + " tests); no dedicated targeted test found for "
                            + classSimpleName,
                    0, 0);
        }

        if (!newTestFailures.isEmpty()) {
            return new RepairVerificationResult(
                    issue.getId(), issue.getFilePath(), issue.getLineNumber(),
                    strategy, "APPLIED", VerificationStatus.FAILED,
                    "Newly introduced test failure(s) detected in full suite: " + truncateSet(newTestFailures),
                    0, 0);
        }

        if (!preExistingTestFailures.isEmpty()) {
            return new RepairVerificationResult(
                    issue.getId(), issue.getFilePath(), issue.getLineNumber(),
                    strategy, "APPLIED", VerificationStatus.UNVERIFIABLE,
                    "Compiled cleanly; unrelated pre-existing test failure(s) (" + truncateSet(preExistingTestFailures)
                            + ") and no dedicated targeted test covers " + classSimpleName,
                    0, 0);
        }

        return new RepairVerificationResult(
                issue.getId(), issue.getFilePath(), issue.getLineNumber(),
                strategy, "APPLIED", VerificationStatus.UNVERIFIABLE,
                "Maven exited with code " + repairedRun.exitCode + " without specific failing test metadata",
                0, 0);
    }

    private ExecutionOutcome runBaselineMaven(String mvnCmd, Path originalRoot, boolean runTests) {
        Path baselineDir = null;
        try {
            baselineDir = DefaultRepairEngine.createIsolatedWorkingCopy(originalRoot);
            String goal = runTests ? "test" : "compile";
            log.info("Running isolated baseline '{}' check in '{}' to distinguish pre-existing failures",
                    goal, baselineDir);
            return runMavenGoal(mvnCmd, baselineDir, goal);
        } catch (IOException e) {
            log.warn("Could not create baseline copy for differential verification: {}", e.getMessage());
            return null;
        } finally {
            DefaultRepairEngine.deleteRecursivelyQuietly(baselineDir);
        }
    }

    private ExecutionOutcome runMavenGoal(String mvnCmd, Path projectRoot, String goal) {
        Path normalizedRoot = projectRoot.toAbsolutePath().normalize();
        Path pomFile = normalizedRoot.resolve("pom.xml").toAbsolutePath().normalize();
        log.info("Running Maven '{}' with command '{}' in '{}' using pom.xml '{}'",
                goal, mvnCmd, normalizedRoot, pomFile);

        ProcessBuilder pb = new ProcessBuilder(mvnCmd, goal, "--batch-mode", "-f", pomFile.toString());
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
                return ExecutionOutcome.error("Maven verification timed out after " + TIMEOUT_SECONDS + " seconds");
            }
            exitCode = process.exitValue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ExecutionOutcome.error("Maven verification process was interrupted");
        } catch (IOException e) {
            return ExecutionOutcome.error("Failed to launch Maven process: " + e.getMessage());
        }

        log.info("Maven '{}' finished on '{}' with exit code {}", goal, normalizedRoot, exitCode);

        boolean isCompilationFailure = exitCode != 0 && outputLines.stream().anyMatch(line ->
                line.contains("COMPILATION ERROR")
                        || line.contains("Compilation failure")
                        || (line.contains("maven-compiler-plugin") && line.contains("compile"))
        );

        Set<CompileError> compileErrors = isCompilationFailure
                ? parseCompileErrors(outputLines, normalizedRoot)
                : Collections.emptySet();

        SurefireReportData surefire = "test".equals(goal)
                ? parseSurefireReports(normalizedRoot.resolve("target/surefire-reports"))
                : new SurefireReportData(new SurefireCounts(0, 0), List.of(), Set.of(), true);

        return new ExecutionOutcome(
                exitCode,
                !isCompilationFailure,
                compileErrors,
                surefire.counts(),
                surefire.suites(),
                surefire.failedCases(),
                surefire.readable(),
                outputLines,
                null
        );
    }

    // ── Non-Maven Verification (javac) ────────────────────────────────────────

    private VerificationResult verifyNonMavenProject(BugReport report, Path originalRoot, Path repairedRoot) {
        JavacOutcome repairedJavac = runJavacCheck(repairedRoot);
        if (repairedJavac.errorMessage != null) {
            return recordAllUnverifiable(report, repairedJavac.errorMessage, false, false, 0, 0);
        }

        if (repairedJavac.fileCount == 0) {
            List<RepairVerificationResult> results = buildUnrepairedOrNoEvidence(
                    report, "No Java files to compile", VerificationStatus.UNVERIFIABLE);
            report.setIssueVerifications(results);
            return new VerificationResult(true, true, 0, 0,
                    "No Java files to compile (verified)", results, 0, 0, results.size(), 0, 0, false);
        }

        boolean hasAppliedRepairs = report.getIssues().stream().anyMatch(BugIssue::isRepaired);
        JavacOutcome baselineTmp = null;
        if (hasAppliedRepairs && !repairedJavac.passed && originalRoot != null && Files.isDirectory(originalRoot)) {
            Path baselineDir = null;
            try {
                baselineDir = DefaultRepairEngine.createIsolatedWorkingCopy(originalRoot);
                baselineTmp = runJavacCheck(baselineDir);
            } catch (IOException e) {
                log.warn("Could not create baseline copy for non-Maven verification: {}", e.getMessage());
            } finally {
                DefaultRepairEngine.deleteRecursivelyQuietly(baselineDir);
            }
        }
        final JavacOutcome baselineJavac = baselineTmp;

        Set<String> newCompileErrors = new LinkedHashSet<>();
        if (!repairedJavac.passed) {
            for (CompileError err : repairedJavac.errors) {
                if (baselineJavac == null || !baselineJavac.errors.contains(err)) {
                    newCompileErrors.add(err.toString());
                }
            }
        }

        Map<String, RepairChange> changesByIssueId = indexChanges(report);
        List<RepairVerificationResult> issueResults = new ArrayList<>();
        int verifiedCount = 0;
        int failedCount = 0;
        int unverifiableCount = 0;

        for (BugIssue issue : report.getIssues()) {
            RepairChange change = changesByIssueId.get(issue.getId());
            String strategy = resolveStrategy(issue, change);
            String repairStatus = resolveRepairStatus(issue, change);
            RepairVerificationResult rvr;

            if (!issue.isRepaired()) {
                if ("FAILED".equals(repairStatus)) {
                    rvr = new RepairVerificationResult(issue.getId(), issue.getFilePath(), issue.getLineNumber(),
                            strategy, "FAILED", VerificationStatus.FAILED,
                            issue.getVerificationReason() != null ? issue.getVerificationReason() : "Repair failed",
                            0, 0);
                } else {
                    rvr = new RepairVerificationResult(issue.getId(), issue.getFilePath(), issue.getLineNumber(),
                            strategy, "SKIPPED", VerificationStatus.UNVERIFIABLE,
                            issue.getVerificationReason() != null ? issue.getVerificationReason()
                                    : "No safe automated repair strategy for " + issue.getCategory(),
                            0, 0);
                }
            } else if (repairedJavac.passed) {
                String relFile = relativizeNormalized(originalRoot, repairedRoot, issue.getFilePath());
                RepairVerificationResult integrityFailure = verifyRepairedFileIntegrity(
                        issue, strategy, originalRoot, repairedRoot, relFile);
                if (integrityFailure != null) {
                    rvr = integrityFailure;
                } else {
                    // Compiled cleanly and source actually changed, but no automated test runner exists -> UNVERIFIABLE
                    rvr = new RepairVerificationResult(issue.getId(), issue.getFilePath(), issue.getLineNumber(),
                            strategy, "APPLIED", VerificationStatus.UNVERIFIABLE,
                            "Source modified & javac compilation passed, but no automated test runner is configured to verify runtime behavior",
                            0, 0);
                }
            } else {
                String relFile = relativizeNormalized(originalRoot, repairedRoot, issue.getFilePath());
                List<CompileError> inFile = repairedJavac.errors.stream()
                        .filter(e -> pathsMatch(e.relativeFile(), relFile))
                        .toList();
                if (!inFile.isEmpty()) {
                    boolean isNew = baselineJavac == null || inFile.stream().anyMatch(e -> !baselineJavac.errors.contains(e));
                    rvr = new RepairVerificationResult(issue.getId(), issue.getFilePath(), issue.getLineNumber(),
                            strategy, "APPLIED", isNew ? VerificationStatus.FAILED : VerificationStatus.UNVERIFIABLE,
                            (isNew ? "Newly introduced javac error: " : "Pre-existing javac error: ")
                                    + inFile.get(0).message(),
                            0, 0);
                } else if (!newCompileErrors.isEmpty()) {
                    rvr = new RepairVerificationResult(issue.getId(), issue.getFilePath(), issue.getLineNumber(),
                            strategy, "APPLIED", VerificationStatus.FAILED,
                            "Newly introduced javac error: " + newCompileErrors.iterator().next(),
                            0, 0);
                } else {
                    rvr = new RepairVerificationResult(issue.getId(), issue.getFilePath(), issue.getLineNumber(),
                            strategy, "APPLIED", VerificationStatus.UNVERIFIABLE,
                            "Pre-existing javac error in unrelated file prevented compilation",
                            0, 0);
                }
            }

            applyOutcomeToIssue(issue, rvr);
            issueResults.add(rvr);
            switch (rvr.status()) {
                case VERIFIED -> verifiedCount++;
                case FAILED -> failedCount++;
                case UNVERIFIABLE -> unverifiableCount++;
            }
        }

        report.setIssueVerifications(issueResults);

        if (repairedJavac.passed) {
            String details = "javac compilation passed (" + repairedJavac.fileCount
                    + " files compiled, no automated test runner configured)"
                    + (hasAppliedRepairs ? " — applied repairs marked UNVERIFIABLE pending tests" : "");
            // Keep compilationPassed=true, testsPassed=true ONLY when there are no applied repairs lacking tests
            boolean aggregateTestsPassed = !hasAppliedRepairs;
            return new VerificationResult(true, aggregateTestsPassed, 0, 0, details,
                    issueResults, verifiedCount, failedCount, unverifiableCount, 0, 0, baselineJavac != null);
        } else {
            String errSummary = String.join("\n", repairedJavac.outputLines);
            String details = "javac compilation failed (exit code " + repairedJavac.exitCode + "):\n" + errSummary;
            return new VerificationResult(false, false, 0, 0, details,
                    issueResults, verifiedCount, failedCount, unverifiableCount,
                    newCompileErrors.size(), 0, baselineJavac != null);
        }
    }

    private JavacOutcome runJavacCheck(Path projectRoot) {
        List<Path> javaFiles = new ArrayList<>();
        try {
            Files.walkFileTree(projectRoot, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    String name = dir.getFileName() != null ? dir.getFileName().toString() : "";
                    if (name.equals("target") || name.equals(".git") || name.equals("build")
                            || name.equals(".autodebug-classes")) {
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
            return new JavacOutcome(false, -1, 0, Set.of(), List.of(),
                    "Failed to scan Java files for verification: " + e.getMessage());
        }

        if (javaFiles.isEmpty()) {
            return new JavacOutcome(true, 0, 0, Set.of(), List.of(), null);
        }

        Path outDir = projectRoot.resolve(".autodebug-classes");
        List<String> javacCmd = new ArrayList<>();
        javacCmd.add(MavenLocator.findJavacCommand());
        javacCmd.add("-d");
        javacCmd.add(outDir.toAbsolutePath().toString());
        for (Path f : javaFiles) {
            javacCmd.add(f.toAbsolutePath().toString());
        }

        List<String> outputLines = new ArrayList<>();
        int exitCode;
        try {
            Files.createDirectories(outDir);
            ProcessBuilder pb = new ProcessBuilder(javacCmd);
            pb.directory(projectRoot.toFile());
            pb.redirectErrorStream(true);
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
                return new JavacOutcome(false, -1, javaFiles.size(), Set.of(), outputLines, "javac compilation timed out");
            }
            exitCode = process.exitValue();
        } catch (Exception e) {
            return new JavacOutcome(false, -1, javaFiles.size(), Set.of(), outputLines,
                    "Failed to run javac: " + e.getMessage());
        } finally {
            DefaultRepairEngine.deleteRecursivelyQuietly(outDir);
        }

        Set<CompileError> errors = exitCode == 0 ? Set.of() : parseCompileErrors(outputLines, projectRoot);
        return new JavacOutcome(exitCode == 0, exitCode, javaFiles.size(), errors, outputLines, null);
    }

    // ── Surefire & Compiler Output Parsing ────────────────────────────────────

    private void cleanSurefireReports(Path surefireDir) {
        if (!Files.isDirectory(surefireDir)) {
            return;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(surefireDir)) {
            for (Path entry : stream) {
                if (Files.isRegularFile(entry)) {
                    String name = entry.getFileName().toString();
                    if (name.endsWith(".xml") || name.endsWith(".txt")) {
                        Files.deleteIfExists(entry);
                    }
                }
            }
            log.info("Cleared stale Surefire reports in {}", surefireDir);
        } catch (IOException e) {
            log.warn("Could not clean stale Surefire reports in {}: {}", surefireDir, e.getMessage());
        }
    }

    private SurefireReportData parseSurefireReports(Path surefireDir) {
        if (!Files.isDirectory(surefireDir)) {
            return new SurefireReportData(new SurefireCounts(0, 0), List.of(), Set.of(), false);
        }

        int total = 0;
        int failed = 0;
        boolean anyRead = false;
        boolean allReadable = true;
        List<SuiteResult> suites = new ArrayList<>();
        Set<String> failedCases = new LinkedHashSet<>();

        try (DirectoryStream<Path> stream = Files.newDirectoryStream(surefireDir, "TEST-*.xml")) {
            DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
            try {
                dbf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
                dbf.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
                dbf.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            } catch (Exception cfgEx) {
                log.warn("Could not configure XML parser security features: {}", cfgEx.getMessage());
                return new SurefireReportData(new SurefireCounts(0, 0), List.of(), Set.of(), false);
            }

            for (Path xmlFile : stream) {
                try {
                    Document doc = dbf.newDocumentBuilder().parse(xmlFile.toFile());
                    Element root = doc.getDocumentElement();
                    if (root == null || !"testsuite".equals(root.getTagName())) {
                        allReadable = false;
                        continue;
                    }
                    anyRead = true;
                    String suiteName = root.getAttribute("name");
                    int sTests = parseIntAttr(root, "tests");
                    int sFailures = parseIntAttr(root, "failures");
                    int sErrors = parseIntAttr(root, "errors");
                    int sFailed = sFailures + sErrors;
                    total += sTests;
                    failed += sFailed;

                    List<String> suiteFailedCases = new ArrayList<>();
                    NodeList testCases = root.getElementsByTagName("testcase");
                    for (int i = 0; i < testCases.getLength(); i++) {
                        Element tc = (Element) testCases.item(i);
                        boolean hasFailure = tc.getElementsByTagName("failure").getLength() > 0;
                        boolean hasError = tc.getElementsByTagName("error").getLength() > 0;
                        if (hasFailure || hasError) {
                            String cn = tc.getAttribute("classname");
                            String tn = tc.getAttribute("name");
                            String sig = (cn != null && !cn.isBlank() ? cn : suiteName) + "#" + tn;
                            suiteFailedCases.add(sig);
                            failedCases.add(sig);
                        }
                    }

                    suites.add(new SuiteResult(suiteName, sTests, sFailed, suiteFailedCases));
                } catch (Exception xmlEx) {
                    log.warn("Could not parse Surefire XML {}: {}", xmlFile, xmlEx.getMessage());
                    allReadable = false;
                }
            }
        } catch (IOException e) {
            log.warn("Could not read Surefire reports directory {}: {}", surefireDir, e.getMessage());
            return new SurefireReportData(new SurefireCounts(0, 0), List.of(), Set.of(), false);
        }

        return new SurefireReportData(new SurefireCounts(total, failed), suites, failedCases, anyRead && allReadable);
    }

    private Set<CompileError> parseCompileErrors(List<String> lines, Path root) {
        Set<CompileError> errors = new LinkedHashSet<>();
        Path normalizedRoot = root.toAbsolutePath().normalize();
        for (String line : lines) {
            String trimmed = line.trim();
            Matcher mm = MAVEN_ERROR_PATTERN.matcher(trimmed);
            if (mm.matches()) {
                String rel = normalizeErrorFile(mm.group(1).trim(), normalizedRoot);
                String msg = mm.group(3).trim();
                errors.add(new CompileError(rel, msg));
                continue;
            }
            Matcher jm = JAVAC_ERROR_PATTERN.matcher(trimmed);
            if (jm.matches()) {
                String rel = normalizeErrorFile(jm.group(1).trim(), normalizedRoot);
                String msg = jm.group(3).trim();
                errors.add(new CompileError(rel, msg));
            }
        }
        return errors;
    }

    private String normalizeErrorFile(String filePath, Path root) {
        try {
            Path p = Path.of(filePath).toAbsolutePath().normalize();
            if (p.startsWith(root)) {
                return root.relativize(p).toString().replace('\\', '/');
            }
        } catch (Exception ignored) {
        }
        return filePath.replace('\\', '/');
    }

    // ── Helper Records & Methods ──────────────────────────────────────────────

    private record SurefireCounts(int total, int failed) {}

    private record SuiteResult(String name, int tests, int failed, List<String> failedCases) {}

    private record SurefireReportData(SurefireCounts counts, List<SuiteResult> suites,
                                      Set<String> failedCases, boolean readable) {}

    private record CompileError(String relativeFile, String message) {
        @Override
        public String toString() {
            return relativeFile + ": " + message;
        }
    }

    private record ExecutionOutcome(
            int exitCode,
            boolean compilationPassed,
            Set<CompileError> compileErrors,
            SurefireCounts counts,
            List<SuiteResult> suites,
            Set<String> failedTestCases,
            boolean surefireReadable,
            List<String> outputLines,
            String executionError
    ) {
        static ExecutionOutcome error(String msg) {
            return new ExecutionOutcome(-1, false, Set.of(), new SurefireCounts(0, 0),
                    List.of(), Set.of(), false, List.of(), msg);
        }
    }

    private record JavacOutcome(
            boolean passed,
            int exitCode,
            int fileCount,
            Set<CompileError> errors,
            List<String> outputLines,
            String errorMessage
    ) {}

    private VerificationResult failAllAndRecord(BugReport report, String msg, boolean markRepairedFailed) {
        List<RepairVerificationResult> results = new ArrayList<>();
        Map<String, RepairChange> changes = indexChanges(report);
        int failed = 0;
        int unverifiable = 0;
        for (BugIssue issue : report.getIssues()) {
            RepairChange c = changes.get(issue.getId());
            String strategy = resolveStrategy(issue, c);
            String repStatus = resolveRepairStatus(issue, c);
            VerificationStatus st = (markRepairedFailed && issue.isRepaired())
                    ? VerificationStatus.FAILED
                    : VerificationStatus.UNVERIFIABLE;
            RepairVerificationResult rvr = new RepairVerificationResult(
                    issue.getId(), issue.getFilePath(), issue.getLineNumber(),
                    strategy, repStatus, st, msg, 0, 0);
            applyOutcomeToIssue(issue, rvr);
            results.add(rvr);
            if (st == VerificationStatus.FAILED) failed++;
            else unverifiable++;
        }
        report.setIssueVerifications(results);
        return new VerificationResult(false, false, 0, 0, msg, results, 0, failed, unverifiable, 0, 0, false);
    }

    private VerificationResult recordAllUnverifiable(BugReport report, String msg,
                                                     boolean compilationPassed, boolean testsPassed,
                                                     int total, int failedTests) {
        List<RepairVerificationResult> results = buildUnrepairedOrNoEvidence(report, msg, VerificationStatus.UNVERIFIABLE);
        report.setIssueVerifications(results);
        return new VerificationResult(compilationPassed, testsPassed, total, failedTests, msg,
                results, 0, 0, results.size(), 0, 0, false);
    }

    private List<RepairVerificationResult> buildUnrepairedOrNoEvidence(BugReport report, String msg,
                                                                       VerificationStatus appliedStatus) {
        List<RepairVerificationResult> results = new ArrayList<>();
        Map<String, RepairChange> changes = indexChanges(report);
        for (BugIssue issue : report.getIssues()) {
            RepairChange c = changes.get(issue.getId());
            String strategy = resolveStrategy(issue, c);
            String repStatus = resolveRepairStatus(issue, c);
            VerificationStatus st = issue.isRepaired() ? appliedStatus
                    : ("FAILED".equals(repStatus) ? VerificationStatus.FAILED : VerificationStatus.UNVERIFIABLE);
            String reason = issue.isRepaired() ? msg
                    : (issue.getVerificationReason() != null ? issue.getVerificationReason() : msg);
            RepairVerificationResult rvr = new RepairVerificationResult(
                    issue.getId(), issue.getFilePath(), issue.getLineNumber(),
                    strategy, repStatus, st, reason, 0, 0);
            applyOutcomeToIssue(issue, rvr);
            results.add(rvr);
        }
        return results;
    }

    private static Map<String, RepairChange> indexChanges(BugReport report) {
        Map<String, RepairChange> map = new HashMap<>();
        for (RepairChange c : report.getAppliedChanges()) {
            if (c.issueId() != null) {
                map.put(c.issueId(), c);
            }
        }
        return map;
    }

    /**
     * Verifies that an applied repair's target file actually exists in {@code repairedRoot},
     * differs from the corresponding original file (proving a real source change occurred),
     * and parses cleanly with JavaParser. Returns {@code null} if all checks pass, or a
     * {@link VerificationStatus#FAILED} result explaining the failure.
     */
    private RepairVerificationResult verifyRepairedFileIntegrity(BugIssue issue,
                                                                 String strategy,
                                                                 Path originalRoot,
                                                                 Path repairedRoot,
                                                                 String relFile) {
        if (relFile == null || relFile.isBlank()) {
            return null;
        }
        Path repairedFile = repairedRoot.resolve(relFile).normalize();
        if (!Files.isRegularFile(repairedFile)) {
            return new RepairVerificationResult(
                    issue.getId(), issue.getFilePath(), issue.getLineNumber(),
                    strategy, "APPLIED", VerificationStatus.FAILED,
                    "Repaired source file does not exist in repaired copy: " + repairedFile,
                    0, 0);
        }

        String repairedContent;
        try {
            repairedContent = Files.readString(repairedFile);
        } catch (IOException e) {
            return new RepairVerificationResult(
                    issue.getId(), issue.getFilePath(), issue.getLineNumber(),
                    strategy, "APPLIED", VerificationStatus.FAILED,
                    "Could not read repaired source file: " + e.getMessage(),
                    0, 0);
        }

        if (originalRoot != null) {
            Path origFile = originalRoot.resolve(relFile).normalize();
            if (!Files.isRegularFile(origFile) && relFile.contains(":")) {
                // Handle absolute issue paths when referenceOriginalRoot is the backup directory
                origFile = null;
            }
            if (origFile != null && Files.isRegularFile(origFile)) {
                try {
                    String origContent = Files.readString(origFile);
                    if (origContent.equals(repairedContent)) {
                        return new RepairVerificationResult(
                                issue.getId(), issue.getFilePath(), issue.getLineNumber(),
                                strategy, "APPLIED", VerificationStatus.FAILED,
                                "Repaired file is identical to original — no actual source modification occurred",
                                0, 0);
                    }
                } catch (IOException ignored) {
                    // Proceed to syntax validation if original couldn't be read
                }
            }
        }

        ParseResult<CompilationUnit> parseCheck = JavaParserFactory.createParser().parse(repairedContent);
        if (!parseCheck.isSuccessful() || parseCheck.getResult().isEmpty()) {
            return new RepairVerificationResult(
                    issue.getId(), issue.getFilePath(), issue.getLineNumber(),
                    strategy, "APPLIED", VerificationStatus.FAILED,
                    "JavaParser syntax validation failed on repaired file: " + parseCheck.getProblems(),
                    0, 0);
        }

        return null;
    }

    private static String resolveStrategy(BugIssue issue, RepairChange change) {
        if (issue.getRepairStrategy() != null && !issue.getRepairStrategy().isBlank()) {
            return issue.getRepairStrategy();
        }
        if (change != null && change.strategy() != null && !change.strategy().isBlank()) {
            return change.strategy();
        }
        return issue.isRepaired() ? "UNKNOWN" : "NONE";
    }

    private static String resolveRepairStatus(BugIssue issue, RepairChange change) {
        if (issue.getRepairStatus() != null && !issue.getRepairStatus().isBlank()) {
            return issue.getRepairStatus();
        }
        return (issue.isRepaired() || change != null) ? "APPLIED" : "SKIPPED";
    }

    private static void applyOutcomeToIssue(BugIssue issue, RepairVerificationResult rvr) {
        issue.setRepairStrategy(rvr.repairStrategy());
        issue.setRepairStatus(rvr.repairStatus());
        issue.setVerificationStatus(rvr.status());
        issue.setVerificationReason(rvr.reason());
    }

    private static String buildMavenSummary(ExecutionOutcome repairedRun,
                                            boolean baselineCompared,
                                            int newCompileErrors,
                                            int newTestFailures,
                                            int preExistingTestFailures,
                                            int verified,
                                            int failed,
                                            int unverifiable,
                                            boolean hasSurefireEvidence) {
        if (!repairedRun.compilationPassed) {
            String errSample = repairedRun.compileErrors.stream()
                    .limit(5)
                    .map(CompileError::toString)
                    .reduce("", (a, b) -> a.isEmpty() ? b : a + "\n" + b);
            return String.format(
                    "Compilation failed (exit code %d, new compile errors: %d, baseline compared: %s) | Verified: %d | Failed: %d | Unverifiable: %d%s",
                    repairedRun.exitCode, newCompileErrors, baselineCompared,
                    verified, failed, unverifiable,
                    errSample.isEmpty() ? "" : "\n" + errSample);
        }
        if (!hasSurefireEvidence) {
            return String.format(
                    "Compiled cleanly, but no Surefire test evidence found (0 tests executed) | Verified: %d | Failed: %d | Unverifiable: %d",
                    verified, failed, unverifiable);
        }
        if (repairedRun.exitCode == 0 && repairedRun.counts.failed == 0) {
            return String.format(
                    "Verification passed: compiled cleanly and %d test(s) passed (exit code 0) | Verified: %d | Failed: %d | Unverifiable: %d",
                    repairedRun.counts.total, verified, failed, unverifiable);
        }
        return String.format(
                "Compilation succeeded, %d of %d test(s) failed (exit code %d; new failures: %d, pre-existing: %d, baseline compared: %s) | Verified: %d | Failed: %d | Unverifiable: %d",
                repairedRun.counts.failed, repairedRun.counts.total, repairedRun.exitCode,
                newTestFailures, preExistingTestFailures, baselineCompared,
                verified, failed, unverifiable);
    }

    private static List<SuiteResult> findMatchingSuites(List<SuiteResult> suites, String simpleClassName) {
        if (simpleClassName == null || simpleClassName.isBlank()) {
            return List.of();
        }
        String lower = simpleClassName.toLowerCase(Locale.ROOT);
        List<SuiteResult> matches = new ArrayList<>();
        for (SuiteResult suite : suites) {
            String suiteSimple = suite.name();
            int dot = suiteSimple.lastIndexOf('.');
            if (dot >= 0) suiteSimple = suiteSimple.substring(dot + 1);
            String sLower = suiteSimple.toLowerCase(Locale.ROOT);
            if (sLower.equals(lower + "test")
                    || sLower.equals(lower + "tests")
                    || sLower.equals("test" + lower)
                    || sLower.equals(lower + "workflowtest")) {
                matches.add(suite);
            }
        }
        return matches;
    }

    private static String extractSimpleClassName(String filePath) {
        if (filePath == null) return "";
        String norm = filePath.replace('\\', '/');
        int slash = norm.lastIndexOf('/');
        String file = slash >= 0 ? norm.substring(slash + 1) : norm;
        return file.endsWith(".java") ? file.substring(0, file.length() - 5) : file;
    }

    private static String relativizeNormalized(Path originalRoot, Path repairedRoot, String filePath) {
        if (filePath == null) return "";
        try {
            Path p = Path.of(filePath).toAbsolutePath().normalize();
            if (repairedRoot != null && p.startsWith(repairedRoot)) {
                return repairedRoot.relativize(p).toString().replace('\\', '/');
            }
            if (originalRoot != null && p.startsWith(originalRoot)) {
                return originalRoot.relativize(p).toString().replace('\\', '/');
            }
        } catch (Exception ignored) {
        }
        return filePath.replace('\\', '/');
    }

    private static boolean pathsMatch(String a, String b) {
        if (a == null || b == null) return false;
        String na = a.replace('\\', '/');
        String nb = b.replace('\\', '/');
        return na.equals(nb) || na.endsWith("/" + nb) || nb.endsWith("/" + na);
    }

    private static int parseIntAttr(Element el, String name) {
        String val = el.getAttribute(name);
        if (val == null || val.isBlank()) return 0;
        try { return Integer.parseInt(val.trim()); } catch (NumberFormatException e) { return 0; }
    }

    private static String truncateSet(Set<String> items) {
        return truncateList(new ArrayList<>(items));
    }

    private static String truncateList(List<String> items) {
        if (items.size() <= 3) return String.join(", ", items);
        return String.join(", ", items.subList(0, 3)) + " (+" + (items.size() - 3) + " more)";
    }
}
