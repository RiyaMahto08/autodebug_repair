package com.autodebug.repair;

import com.autodebug.model.BugIssue;
import com.autodebug.model.BugReport;
import com.autodebug.model.RepairChange;
import com.autodebug.model.VerificationStatus;
import com.autodebug.repair.ai.AIRepairProvider;
import com.autodebug.repair.ai.OpenAIRepairProvider;
import com.autodebug.repair.pipeline.RepairContext;
import com.autodebug.repair.pipeline.RepairContextAnalyzer;
import com.autodebug.repair.pipeline.RepairPlan;
import com.autodebug.repair.strategy.ArrayIndexOutOfBoundsRepairStrategy;
import com.autodebug.repair.strategy.DivisionByZeroRepairStrategy;
import com.autodebug.repair.strategy.EmptyCatchRepairStrategy;
import com.autodebug.repair.strategy.NullPointerRepairStrategy;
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
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Context-aware automated repair engine using the pipeline:
 * {@code Static Analysis -> Context Analysis -> Root Cause Identification ->
 * Repair Plan Generation -> Code Transformation -> Syntax Validation -> Persistence}.
 *
 * <p>Default bug-repair mode registers 6 context-aware <strong>defect</strong> strategies:
 * <ul>
 *   <li>{@link NullPointerRepairStrategy}</li>
 *   <li>{@link ArrayIndexOutOfBoundsRepairStrategy}</li>
 *   <li>{@link DivisionByZeroRepairStrategy}</li>
 *   <li>{@link StringComparisonRepairStrategy}</li>
 *   <li>{@link EmptyCatchRepairStrategy}</li>
 *   <li>{@link ResourceLeakRepairStrategy}</li>
 * </ul>
 * Code-quality findings (such as magic numbers) are NOT automatically extracted during
 * bug repair; callers that explicitly request style refactoring may pass
 * {@code MagicNumberRepairStrategy} via {@link #DefaultRepairEngine(List)}.
 *
 * <p>Supports an optional real {@link AIRepairProvider} (configured via environment
 * variables, never simulated). When AI credentials are absent, falls back transparently
 * to the deterministic rule-based strategies.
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
    private final AIRepairProvider aiRepairProvider;

    public DefaultRepairEngine() {
        this(List.of(
                new NullPointerRepairStrategy(),
                new ArrayIndexOutOfBoundsRepairStrategy(),
                new DivisionByZeroRepairStrategy(),
                new StringComparisonRepairStrategy(),
                new EmptyCatchRepairStrategy(),
                new ResourceLeakRepairStrategy()
        ), new OpenAIRepairProvider());
    }

    public DefaultRepairEngine(List<RepairStrategy> strategies) {
        this(strategies, new OpenAIRepairProvider());
    }

    public DefaultRepairEngine(List<RepairStrategy> strategies, AIRepairProvider aiRepairProvider) {
        this.strategies = new ArrayList<>(strategies);
        this.aiRepairProvider = aiRepairProvider != null ? aiRepairProvider : new OpenAIRepairProvider();
        log.info("DefaultRepairEngine initialized with {} defect repair strateg(ies): {} | AI provider: {} (available={})",
                this.strategies.size(),
                this.strategies.stream().map(RepairStrategy::getName).toList(),
                this.aiRepairProvider.getProviderName(),
                this.aiRepairProvider.isAvailable());
    }

    /** Returns the configured AI repair provider (may report {@code isAvailable() == false}). */
    public AIRepairProvider getAiRepairProvider() {
        return aiRepairProvider;
    }

    /**
     * Runs the context-analysis and repair-plan generation pipeline WITHOUT modifying any
     * project files. Stores the generated plans on {@link BugReport#setRepairPlans(List)}
     * so users can review original code, root cause, proposed solution, explanation, and
     * repaired code before applying them.
     */
    public List<RepairPlan> generateRepairPlans(BugReport report, boolean useAi) {
        List<RepairPlan> plans = new ArrayList<>();
        if (report == null || report.getProjectRoot() == null) {
            return plans;
        }

        Path projectRoot = report.getProjectRoot().toAbsolutePath().normalize();
        String aiUnavailableNote = (useAi && !aiRepairProvider.isAvailable())
                ? aiRepairProvider.getUnavailableReason()
                : null;

        Map<String, List<BugIssue>> issuesByFile = new LinkedHashMap<>();
        for (BugIssue issue : report.getIssues()) {
            issuesByFile.computeIfAbsent(issue.getFilePath(), k -> new ArrayList<>()).add(issue);
        }

        for (Map.Entry<String, List<BugIssue>> entry : issuesByFile.entrySet()) {
            String filePathStr = entry.getKey();
            Path filePath = resolveIsolatedPath(projectRoot, projectRoot, filePathStr);
            String source = null;
            CompilationUnit cu = null;

            if (filePath != null && Files.isRegularFile(filePath)) {
                try {
                    source = Files.readString(filePath, StandardCharsets.UTF_8);
                    ParseResult<CompilationUnit> pr = JavaParserFactory.createParser().parse(source);
                    if (pr.isSuccessful() && pr.getResult().isPresent()) {
                        cu = pr.getResult().get();
                    }
                } catch (Exception e) {
                    log.warn("Could not read/parse '{}' for repair planning: {}", filePath, e.getMessage());
                }
            }

            for (BugIssue issue : entry.getValue()) {
                RepairContext ctx = RepairContextAnalyzer.analyze(cu, source != null ? source : "", issue, filePathStr);

                // 1. Optional real AI-powered repair (never fabricated)
                if (useAi && aiRepairProvider.isAvailable() && cu != null && source != null) {
                    Optional<RepairPlan> aiPlan = aiRepairProvider.proposeRepair(ctx);
                    if (aiPlan.isPresent()) {
                        plans.add(aiPlan.get());
                        continue;
                    }
                }

                // 2. Deterministic context-aware rule-based repair plan preview
                RepairStrategy strategy = findStrategy(issue);
                if (strategy != null && cu != null && filePath != null) {
                    CompilationUnit previewCu = cu.clone();
                    try {
                        Optional<RepairChange> previewChange = strategy.applyRepair(previewCu, issue, filePath);
                        if (previewChange.isPresent()) {
                            String candidateSource = previewCu.toString();
                            ParseResult<CompilationUnit> validation = JavaParserFactory.createParser().parse(candidateSource);
                            if (validation.isSuccessful() && validation.getResult().isPresent()) {
                                RepairChange ch = previewChange.get();
                                String explanation = buildRuleBasedExplanation(strategy, ctx);
                                if (aiUnavailableNote != null) {
                                    explanation = explanation + "\n\n[Fallback Notice] " + aiUnavailableNote;
                                } else if (useAi && aiRepairProvider.isAvailable()) {
                                    explanation = explanation
                                            + "\n\n[Fallback Notice] AI provider did not return a valid syntax-checked patch; "
                                            + "using deterministic rule-based strategy.";
                                }
                                plans.add(new RepairPlan(
                                        issue.getId(),
                                        filePathStr,
                                        ch.lineNumber() > 0 ? ch.lineNumber() : issue.getLineNumber(),
                                        issue.getIssueType(),
                                        issue.getCategory(),
                                        strategy.getName(),
                                        issue.getDescription(),
                                        ctx.rootCause(),
                                        ch.description(),
                                        ch.originalSnippet(),
                                        ch.repairedSnippet(),
                                        explanation,
                                        true,
                                        false,
                                        true,
                                        candidateSource
                                ));
                                continue;
                            }
                        }
                    } catch (Exception ex) {
                        log.warn("Preview strategy {} threw on issue {}: {}",
                                strategy.getName(), issue.getId(), ex.getMessage());
                    }
                }

                // 3. Not safely auto-repairable (explain honestly why)
                String skipReason;
                if (issue.getIssueType() == BugIssue.IssueType.CODE_QUALITY && strategy == null) {
                    skipReason = "Classified as a CODE_QUALITY finding rather than a runtime defect. "
                            + "Automatic constant extraction is intentionally disabled to avoid unnecessary refactoring.";
                } else if (strategy == null) {
                    skipReason = "No safe deterministic repair strategy is available for " + issue.getCategory() + ".";
                } else {
                    skipReason = "Strategy " + strategy.getName()
                            + " declined to modify this code because the pattern cannot be transformed safely without risking regressions.";
                }
                if (aiUnavailableNote != null) {
                    skipReason = skipReason + "\n\n[AI Status] " + aiUnavailableNote;
                }

                plans.add(new RepairPlan(
                        issue.getId(),
                        filePathStr,
                        issue.getLineNumber(),
                        issue.getIssueType(),
                        issue.getCategory(),
                        strategy != null ? strategy.getName() : "NONE",
                        issue.getDescription(),
                        ctx.rootCause(),
                        "Manual review recommended (no speculative edit generated).",
                        ctx.originalCode(),
                        "(no automatic modification)",
                        skipReason,
                        false,
                        false,
                        false,
                        null
                ));
            }
        }

        report.setRepairPlans(plans);
        return plans;
    }

    @Override
    public RepairResult repair(BugReport report, RepairProgressListener listener) {
        return repairInternal(report, listener, false, false, null);
    }

    /**
     * Repairs the uploaded original project files directly in place AFTER first
     * creating a timestamped backup sibling folder ({@code <project>-autodebug-backup-<timestamp>/}).
     */
    public RepairResult repairInPlace(BugReport report, RepairProgressListener listener) {
        return repairInternal(report, listener, true, false, null);
    }

    /**
     * Executes repair with optional AI-provider preference (falls back transparently to
     * deterministic context-aware strategies when credentials are absent).
     */
    public RepairResult repair(BugReport report, RepairProgressListener listener, boolean inPlace, boolean useAi) {
        return repairInternal(report, listener, inPlace, useAi, null);
    }

    /**
     * Applies only the user-approved {@link RepairPlan}s to an isolated copy (or in-place with backup).
     */
    public RepairResult applyRepairPlans(BugReport report,
                                         List<RepairPlan> approvedPlans,
                                         boolean inPlace,
                                         RepairProgressListener listener) {
        Map<String, RepairPlan> planByIssue = new LinkedHashMap<>();
        if (approvedPlans != null) {
            for (RepairPlan p : approvedPlans) {
                if (p != null && p.issueId() != null) {
                    planByIssue.put(p.issueId(), p);
                }
            }
        }
        return repairInternal(report, listener, inPlace, false, planByIssue);
    }

    private RepairResult repairInternal(BugReport report,
                                        RepairProgressListener listener,
                                        boolean inPlace,
                                        boolean useAi,
                                        Map<String, RepairPlan> explicitPlans) {
        if (report == null || report.getProjectRoot() == null) {
            log.warn("Repair called with null report or project root");
            return new RepairResult(0, 0, 0, 0, 0, 0);
        }

        Path originalRoot = report.getProjectRoot().toAbsolutePath().normalize();
        log.info("Starting {} repair for project: {} (useAi={}, aiAvailable={}, JavaParser language level: {})",
                inPlace ? "IN-PLACE (with backup)" : "ISOLATED",
                originalRoot, useAi, aiRepairProvider.isAvailable(), JavaParserFactory.LANGUAGE_LEVEL);

        // Clear any prior run state so re-repairs never produce duplicate RepairChange records
        report.setRepairedRoot(null);
        report.setBackupRoot(null);
        report.clearAppliedChanges();
        report.clearIssueVerifications();
        if (explicitPlans == null) {
            report.clearRepairPlans();
        }
        for (BugIssue issue : report.getIssues()) {
            issue.setRepaired(false);
            issue.setVerified(false);
            issue.setVerificationStatus(VerificationStatus.UNVERIFIABLE);
            issue.setVerificationReason(null);
            issue.setRepairStrategy(null);
            issue.setRepairStatus(null);
        }

        Path targetRoot;
        if (inPlace) {
            try {
                Path backupRoot = createBackupCopy(originalRoot);
                report.setBackupRoot(backupRoot);
                targetRoot = originalRoot;
                report.setRepairedRoot(originalRoot);
                log.info("Created backup at '{}' before repairing original files directly in '{}'",
                        backupRoot, originalRoot);
            } catch (IOException e) {
                log.error("Failed to create backup copy from '{}' — aborting in-place repair: {}",
                        originalRoot, e.getMessage(), e);
                return failAllIssues(report, listener, "Failed to create safety backup before in-place repair: " + e.getMessage());
            }
        } else {
            try {
                targetRoot = createPermanentRepairedCopy(originalRoot);
                report.setRepairedRoot(targetRoot);
                log.info("Created permanent repaired project copy at: {} (original preserved at: {})",
                        targetRoot, originalRoot);
            } catch (IOException e) {
                log.error("Failed to create isolated working copy from '{}' — aborting repairs: {}",
                        originalRoot, e.getMessage(), e);
                return failAllIssues(report, listener, "Failed to create isolated working copy: " + e.getMessage());
            }
        }

        final Path isolatedRoot = targetRoot;
        String aiUnavailableNote = (useAi && !aiRepairProvider.isAvailable())
                ? aiRepairProvider.getUnavailableReason()
                : null;

        int attempted = 0;
        int applied = 0;
        int repairFailed = 0;
        int skipped = 0;

        Set<String> appliedSignatures = new HashSet<>();
        List<RepairPlan> recordedPlans = new ArrayList<>();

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

            // Apply inline strategies first (StringComparison, EmptyCatch), structural/wrapping
            // strategies last (NullPointer, ArrayIndexOutOfBounds, DivisionByZero, ResourceLeak),
            // and higher line numbers before lower ones so ranges stay accurate.
            issues.sort(Comparator
                    .comparingInt((BugIssue i) -> isStructuralCategory(i) ? 1 : 0)
                    .thenComparingInt(i -> -i.getLineNumber()));

            List<PendingRepair> pendingRepairs = new ArrayList<>();
            boolean fileModified = false;

            for (BugIssue issue : issues) {
                attempted++;
                RepairContext ctx = RepairContextAnalyzer.analyze(cu, cu.toString(), issue, origFilePathStr);

                // If explicit user-reviewed plans were supplied, respect approval state strictly
                RepairPlan explicitPlan = explicitPlans != null ? explicitPlans.get(issue.getId()) : null;
                if (explicitPlans != null && (explicitPlan == null || !explicitPlan.applicable() || !explicitPlan.approved())) {
                    skipped++;
                    String reason = explicitPlan == null
                            ? "Skipped (no approved repair plan selected)"
                            : (!explicitPlan.applicable()
                                ? explicitPlan.explanation()
                                : "Skipped by user during repair plan review");
                    markIssueOutcome(issue, explicitPlan != null ? explicitPlan.strategyName() : "NONE",
                            "SKIPPED", VerificationStatus.UNVERIFIABLE, reason);
                    if (explicitPlan != null) recordedPlans.add(explicitPlan);
                    if (listener != null) listener.onRepairAttempt(issue, false);
                    continue;
                }

                // Option A: Real AI-generated plan (from explicit review or live call)
                Optional<RepairPlan> aiPlanOpt = Optional.empty();
                if (explicitPlan != null && explicitPlan.aiPowered() && explicitPlan.fullCandidateFileSource() != null) {
                    aiPlanOpt = Optional.of(explicitPlan);
                } else if (explicitPlans == null && useAi && aiRepairProvider.isAvailable()) {
                    aiPlanOpt = aiRepairProvider.proposeRepair(ctx);
                }

                if (aiPlanOpt.isPresent()) {
                    RepairPlan aiPlan = aiPlanOpt.get();
                    String signature = buildRepairSignature(isolatedFile, issue, aiPlan.strategyName());
                    if (appliedSignatures.contains(signature)) {
                        skipped++;
                        markIssueOutcome(issue, aiPlan.strategyName(), "SKIPPED", VerificationStatus.UNVERIFIABLE,
                                "Skipped duplicate/conflicting AI repair targeting the same code location");
                        if (listener != null) listener.onRepairAttempt(issue, false);
                        continue;
                    }
                    CompilationUnit snapshot = cu.clone();
                    try {
                        ParseResult<CompilationUnit> validation = JavaParserFactory.createParser()
                                .parse(aiPlan.fullCandidateFileSource());
                        if (!validation.isSuccessful() || validation.getResult().isEmpty()) {
                            cu = snapshot;
                            repairFailed++;
                            markIssueOutcome(issue, aiPlan.strategyName(), "FAILED", VerificationStatus.FAILED,
                                    "AI repair rolled back: syntax validation failed (" + validation.getProblems() + ")");
                            if (listener != null) listener.onRepairAttempt(issue, false);
                            continue;
                        }
                        cu = validation.getResult().get();
                        RepairChange aiChange = new RepairChange(
                                issue.getId(),
                                isolatedFile.toString(),
                                aiPlan.lineNumber(),
                                aiPlan.proposedSolution(),
                                aiPlan.originalCode(),
                                aiPlan.repairedCode(),
                                aiPlan.strategyName()
                        );
                        pendingRepairs.add(new PendingRepair(issue, aiChange, signature));
                        recordedPlans.add(aiPlan);
                        appliedSignatures.add(signature);
                        fileModified = true;
                        continue;
                    } catch (Exception ex) {
                        cu = snapshot;
                        repairFailed++;
                        markIssueOutcome(issue, aiPlan.strategyName(), "FAILED", VerificationStatus.FAILED,
                                "Failed to apply AI repair: " + ex.getMessage());
                        if (listener != null) listener.onRepairAttempt(issue, false);
                        continue;
                    }
                }

                // Option B: Deterministic context-aware rule-based repair strategy
                RepairStrategy matchedStrategy = findStrategy(issue);
                log.info("Repair attempt {}/{} for issue {} [{} / {} @ {}:{}] using strategy: {}",
                        attempted, report.getTotalIssues(), issue.getId(), issue.getIssueType(),
                        issue.getCategory(), origFilePathStr, issue.getLineNumber(),
                        matchedStrategy != null ? matchedStrategy.getName() : "NONE");

                if (matchedStrategy == null) {
                    skipped++;
                    String skipReason = issue.getIssueType() == BugIssue.IssueType.CODE_QUALITY
                            ? "Code-quality finding (not a runtime defect); automatic extraction disabled."
                            : "No safe automated repair strategy for " + issue.getCategory()
                                    + " (" + summarizeReason(issue.getDescription()) + ")";
                    if (aiUnavailableNote != null) {
                        skipReason += " | " + aiUnavailableNote;
                    }
                    markIssueOutcome(issue, "NONE", "SKIPPED", VerificationStatus.UNVERIFIABLE, skipReason);
                    recordedPlans.add(new RepairPlan(
                            issue.getId(), origFilePathStr, issue.getLineNumber(),
                            issue.getIssueType(), issue.getCategory(), "NONE",
                            issue.getDescription(), ctx.rootCause(),
                            "Manual review recommended (no speculative edit generated).",
                            ctx.originalCode(), "(no automatic modification)",
                            skipReason, false, false, false, null
                    ));
                    if (listener != null) listener.onRepairAttempt(issue, false);
                    continue;
                }

                String signature = buildRepairSignature(isolatedFile, issue, matchedStrategy.getName());
                if (appliedSignatures.contains(signature)) {
                    skipped++;
                    markIssueOutcome(issue, matchedStrategy.getName(), "SKIPPED", VerificationStatus.UNVERIFIABLE,
                            "Skipped duplicate/conflicting repair targeting the same code location");
                    if (listener != null) listener.onRepairAttempt(issue, false);
                    continue;
                }

                CompilationUnit snapshot = cu.clone();
                try {
                    Optional<RepairChange> changeOpt = matchedStrategy.applyRepair(cu, issue, isolatedFile);
                    if (changeOpt.isEmpty()) {
                        cu = snapshot;
                        skipped++;
                        String skipReason = "Strategy " + matchedStrategy.getName()
                                + " safely skipped (pattern not safely transformable at line "
                                + issue.getLineNumber() + ")";
                        markIssueOutcome(issue, matchedStrategy.getName(), "SKIPPED", VerificationStatus.UNVERIFIABLE, skipReason);
                        recordedPlans.add(new RepairPlan(
                                issue.getId(), origFilePathStr, issue.getLineNumber(),
                                issue.getIssueType(), issue.getCategory(), matchedStrategy.getName(),
                                issue.getDescription(), ctx.rootCause(),
                                "Skipped safely — manual review recommended.",
                                ctx.originalCode(), "(no automatic modification)",
                                skipReason, false, false, false, null
                        ));
                        if (listener != null) listener.onRepairAttempt(issue, false);
                        continue;
                    }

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

                    String explanation = buildRuleBasedExplanation(matchedStrategy, ctx);
                    if (aiUnavailableNote != null) {
                        explanation = explanation + "\n\n[Fallback Notice] " + aiUnavailableNote;
                    }

                    recordedPlans.add(new RepairPlan(
                            issue.getId(), origFilePathStr, change.lineNumber(),
                            issue.getIssueType(), issue.getCategory(), matchedStrategy.getName(),
                            issue.getDescription(), ctx.rootCause(),
                            change.description(), change.originalSnippet(), change.repairedSnippet(),
                            explanation, true, false, true, candidateSource
                    ));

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
                                "Repair applied to " + (inPlace ? "original project (backed up)" : "isolated copy")
                                        + "; awaiting verification");
                        if (listener != null) listener.onRepairAttempt(pr.issue(), true);
                    }
                } catch (IOException e) {
                    log.error("Failed to write repaired file {} — rolling back {} staged repair(s): {}",
                            isolatedFile, pendingRepairs.size(), e.getMessage(), e);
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

        if (explicitPlans == null) {
            report.setRepairPlans(recordedPlans);
        }

        int totalNotApplied = repairFailed + skipped;
        RepairResult result = new RepairResult(attempted, applied, totalNotApplied, applied, repairFailed, skipped);
        if (applied == 0 && skipped > 0 && repairFailed == 0) {
            log.warn("Repair complete with 0 edits applied: all {} issue(s) were skipped. Supported strategies: {}",
                    skipped, strategies.stream().map(RepairStrategy::getName).toList());
        } else {
            log.info("Repair complete. {}", result.summary());
        }
        return result;
    }

    private RepairResult failAllIssues(BugReport report, RepairProgressListener listener, String message) {
        int total = report.getTotalIssues();
        for (BugIssue issue : report.getIssues()) {
            issue.setRepairStatus("FAILED");
            issue.setRepairStrategy("NONE");
            issue.setVerificationStatus(VerificationStatus.FAILED);
            issue.setVerificationReason(message);
            if (listener != null) listener.onRepairAttempt(issue, false);
        }
        return new RepairResult(total, 0, total, 0, total, 0);
    }

    private static String buildRuleBasedExplanation(RepairStrategy strategy, RepairContext ctx) {
        String name = strategy.getName();
        if ("NullPointerRepairStrategy".equals(name)) {
            return "Wrapped the dereference of '" + ctx.responsibleSymbol() + "' inside an explicit "
                    + "null check (`if (" + ctx.responsibleSymbol() + " != null)`) with a clear fallback message "
                    + "in the `else` branch. Original null initialization is preserved so business semantics are not altered blindly.";
        }
        if ("ArrayIndexOutOfBoundsRepairStrategy".equals(name)) {
            return "Preserved the original array contents and guarded the access with a runtime bounds check "
                    + "(`index >= 0 && index < array.length`) or fixed an off-by-one loop condition (`<=` to `<`). "
                    + "No missing array elements were invented and the index was not silently changed.";
        }
        if ("DivisionByZeroRepairStrategy".equals(name)) {
            return "Guarded the division and its dependent local-variable uses inside an explicit `if (divisor != 0)` "
                    + "check with a clear diagnostic message when the divisor is 0. No fake divisor or result was fabricated.";
        }
        if ("StringComparisonRepairStrategy".equals(name)) {
            return "Replaced reference equality (`==` / `!=`) with null-safe content comparison using `.equals(...)` "
                    + "so strings with identical characters compare equal regardless of object identity.";
        }
        if ("EmptyCatchRepairStrategy".equals(name)) {
            return "Added contextual error logging (`System.err.println(...)`) plus `printStackTrace()` inside "
                    + "the catch block for '" + ctx.responsibleSymbol() + "' so runtime exceptions are no longer silently swallowed.";
        }
        if ("ResourceLeakRepairStrategy".equals(name)) {
            return "Converted the closeable resource '" + ctx.responsibleSymbol() + "' to a try-with-resources "
                    + "block so the JVM guarantees deterministic cleanup even if an exception is thrown.";
        }
        return "Applied deterministic rule-based repair using " + name
                + " and validated resulting syntax with JavaParser.";
    }

    /** Returns the list of registered repair strategies. */
    public List<RepairStrategy> getStrategies() {
        return Collections.unmodifiableList(strategies);
    }

    // ── Public reusable isolated-copy helpers ─────────────────────────────────

    private static final DateTimeFormatter REPAIRED_DIR_TS =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    public static Path createPermanentRepairedCopy(Path sourceRoot) throws IOException {
        return createTimestampedSiblingCopy(sourceRoot, "-autodebug-repaired-");
    }

    public static Path createBackupCopy(Path sourceRoot) throws IOException {
        return createTimestampedSiblingCopy(sourceRoot, "-autodebug-backup-");
    }

    private static Path createTimestampedSiblingCopy(Path sourceRoot, String suffix) throws IOException {
        Path normalizedSource = sourceRoot.toAbsolutePath().normalize();
        String projectName = normalizedSource.getFileName() != null
                ? normalizedSource.getFileName().toString()
                : "project";
        String timestamp = REPAIRED_DIR_TS.format(LocalDateTime.now());
        Path parent = normalizedSource.getParent();

        Path targetDir;
        try {
            if (parent == null || !Files.isDirectory(parent)) {
                throw new IOException("No writable parent directory for " + normalizedSource);
            }
            targetDir = parent.resolve(projectName + suffix + timestamp);
            int counter = 1;
            while (Files.exists(targetDir)) {
                targetDir = parent.resolve(projectName + suffix + timestamp + "-" + counter++);
            }
            Files.createDirectories(targetDir);
        } catch (IOException parentEx) {
            log.warn("Could not create sibling folder next to '{}' ({}) — falling back to temp directory",
                    normalizedSource, parentEx.getMessage());
            targetDir = Files.createTempDirectory("autodebug" + suffix);
        }

        return copyProjectInto(normalizedSource, targetDir);
    }

    public static Path createIsolatedWorkingCopy(Path sourceRoot) throws IOException {
        Path normalizedSource = sourceRoot.toAbsolutePath().normalize();
        Path tempDir = Files.createTempDirectory("autodebug-repaired-");
        return copyProjectInto(normalizedSource, tempDir);
    }

    private static Path copyProjectInto(Path normalizedSource, Path targetRoot) throws IOException {
        List<String> excludedDirs = new ArrayList<>();
        List<String> excludedFiles = new ArrayList<>();

        log.info("Copying project from '{}' to isolated working copy '{}'", normalizedSource, targetRoot);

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
                    Path targetDir = targetRoot.resolve(rel);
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
                    Path targetFile = targetRoot.resolve(rel);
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
                            file, targetRoot, exc.getMessage());
                    throw exc;
                }
            });
        } catch (IOException e) {
            deleteRecursivelyQuietly(targetRoot);
            throw e;
        }

        log.info("Isolated working copy ready: '{}' | Excluded directories ({}): {} | Excluded files ({}): {}",
                targetRoot, excludedDirs.size(), excludedDirs, excludedFiles.size(), excludedFiles);
        return targetRoot;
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
                }
            });
        } catch (IOException ignored) {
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

    private static boolean isStructuralCategory(BugIssue issue) {
        BugIssue.Category category = issue.getCategory();
        if (category == BugIssue.Category.RESOURCE_LEAK
                || category == BugIssue.Category.STYLE
                || category == BugIssue.Category.NULL_POINTER) {
            return true;
        }
        String desc = issue.getDescription() != null ? issue.getDescription() : "";
        return desc.contains("Array index out of bounds") || desc.contains("Division by zero");
    }

    private static String buildRepairSignature(Path isolatedFile, BugIssue issue, String strategyName) {
        String normDesc = issue.getDescription() != null ? issue.getDescription().trim() : "";
        return isolatedFile.toAbsolutePath().normalize().toString().replace('\\', '/')
                + ":" + issue.getLineNumber()
                + ":" + issue.getCategory()
                + ":" + strategyName
                + ":" + normDesc;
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
            } catch (AtomicMoveNotSupportedException | AccessDeniedException ex) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            try { Files.deleteIfExists(temp); } catch (IOException ignored) {}
            throw e;
        }
    }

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
