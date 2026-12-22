package com.autodebug.verifier;

import com.autodebug.model.BugReport;
import com.autodebug.model.RepairVerificationResult;

import java.util.Collections;
import java.util.List;

/**
 * Contract for a post-repair verification engine.
 *
 * <p>After repairs are applied to an isolated working copy, the verifier
 * re-compiles and runs targeted/full tests to classify each repair individually
 * as {@code VERIFIED}, {@code FAILED}, or {@code UNVERIFIABLE}.
 */
public interface VerificationEngine {

    /**
     * Verifies the project after repairs have been applied.
     *
     * @param report the same report that was passed to the repair engine
     * @return       an aggregate and per-issue verification result
     */
    VerificationResult verify(BugReport report);

    // ── Nested types ─────────────────────────────────────────────────────────

    /** Outcome of a verification run including per-issue individual results. */
    record VerificationResult(
            boolean compilationPassed,
            boolean testsPassed,
            int testTotal,
            int testFailed,
            String details,
            List<RepairVerificationResult> issueResults,
            int verifiedCount,
            int failedCount,
            int unverifiableCount,
            int newlyIntroducedCompileErrors,
            int newlyIntroducedTestFailures,
            boolean baselineCompared
    ) {
        /**
         * Backward-compatible 5-argument constructor.
         */
        public VerificationResult(boolean compilationPassed,
                                  boolean testsPassed,
                                  int testTotal,
                                  int testFailed,
                                  String details) {
            this(compilationPassed, testsPassed, testTotal, testFailed, details,
                    Collections.emptyList(), 0, 0, 0, 0, 0, false);
        }

        public boolean isFullyVerified() {
            return compilationPassed && testsPassed;
        }
    }
}
