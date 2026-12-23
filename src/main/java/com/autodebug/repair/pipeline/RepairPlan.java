package com.autodebug.repair.pipeline;

import com.autodebug.model.BugIssue;

/**
 * Structured repair plan produced by the context-aware analysis stage BEFORE
 * modifying any source file. Supports review/approval in the GUI and honest
 * provenance tracking ({@code aiPowered} is {@code true} only for real LLM output).
 */
public record RepairPlan(
        String issueId,
        String filePath,
        int lineNumber,
        BugIssue.IssueType issueType,
        BugIssue.Category category,
        String strategyName,
        String detectedProblem,
        String rootCause,
        String proposedSolution,
        String originalCode,
        String repairedCode,
        String explanation,
        boolean applicable,
        boolean aiPowered,
        boolean approved,
        String fullCandidateFileSource
) {
    /** Copy with updated user-approval state. */
    public RepairPlan withApproved(boolean newApproved) {
        return new RepairPlan(
                issueId, filePath, lineNumber, issueType, category, strategyName,
                detectedProblem, rootCause, proposedSolution, originalCode,
                repairedCode, explanation, applicable, aiPowered, newApproved,
                fullCandidateFileSource
        );
    }

    /** Copy with updated explanation (e.g., noting fallback from AI to rule-based). */
    public RepairPlan withExplanation(String newExplanation) {
        return new RepairPlan(
                issueId, filePath, lineNumber, issueType, category, strategyName,
                detectedProblem, rootCause, proposedSolution, originalCode,
                repairedCode, newExplanation, applicable, aiPowered, approved,
                fullCandidateFileSource
        );
    }
}
