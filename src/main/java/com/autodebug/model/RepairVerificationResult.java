package com.autodebug.model;

/**
 * Verification outcome for a single {@link BugIssue} and its associated {@link RepairChange}.
 *
 * @param issueId             UUID of the {@link BugIssue}
 * @param filePath            source file path of the issue / repair
 * @param lineNumber          line number of the issue
 * @param repairStrategy      name of the repair strategy used (or {@code "NONE"} when skipped)
 * @param repairStatus        repair execution status: {@code "APPLIED"}, {@code "FAILED"}, or {@code "SKIPPED"}
 * @param status              individual verification outcome ({@link VerificationStatus})
 * @param reason              human-readable evidence explaining the verification outcome
 * @param targetedTestsRun    number of targeted tests executed for the repaired class (0 if none)
 * @param targetedTestsFailed number of targeted tests that failed/errored for the repaired class
 */
public record RepairVerificationResult(
        String issueId,
        String filePath,
        int lineNumber,
        String repairStrategy,
        String repairStatus,
        VerificationStatus status,
        String reason,
        int targetedTestsRun,
        int targetedTestsFailed
) {}
