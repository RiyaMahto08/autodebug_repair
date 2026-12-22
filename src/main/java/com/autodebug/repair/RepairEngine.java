package com.autodebug.repair;

import com.autodebug.model.BugIssue;
import com.autodebug.model.BugReport;

/**
 * Contract for an automated repair engine.
 *
 * <p>Implementations receive a populated {@link BugReport}, attempt to
 * apply safe fixes strictly inside an isolated working copy, and record
 * each outcome on {@link BugIssue} and {@link com.autodebug.model.RepairChange}.
 */
public interface RepairEngine {

    /**
     * Attempts to repair all issues in the given report.
     *
     * @param report   the report produced by a previous scan
     * @param listener receives progress callbacks during repair
     * @return         a summary of repair results
     */
    RepairResult repair(BugReport report, RepairProgressListener listener);

    // ── Nested types ─────────────────────────────────────────────────────────

    /**
     * Summary of a repair run.
     *
     * <p>Backward-compatible fields:
     * <ul>
     *   <li>{@code attempted}: total issues inspected</li>
     *   <li>{@code succeeded}: repairs successfully applied &amp; written (equals {@code applied})</li>
     *   <li>{@code failed}: issues not applied ({@code repairFailed + skipped})</li>
     * </ul>
     * Plus detailed breakdown: {@code applied}, {@code repairFailed}, and {@code skipped}.
     */
    record RepairResult(
            int attempted,
            int succeeded,
            int failed,
            int applied,
            int repairFailed,
            int skipped
    ) {
        public RepairResult(int attempted, int succeeded, int failed) {
            this(attempted, succeeded, failed, succeeded, 0, failed);
        }

        public String summary() {
            return String.format(
                    "Attempted: %d | Applied: %d | RepairFailed: %d | Skipped: %d",
                    attempted, applied, repairFailed, skipped);
        }
    }

    /** Receives progress notifications during repair. */
    @FunctionalInterface
    interface RepairProgressListener {
        /**
         * Called after each repair attempt.
         *
         * @param issue     the issue just processed
         * @param succeeded whether the repair was applied successfully
         */
        void onRepairAttempt(BugIssue issue, boolean succeeded);
    }
}
