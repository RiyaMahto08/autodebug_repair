package com.autodebug.report;

import com.autodebug.model.BugReport;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Shared builder producing consistent repair and verification summary fields
 * across JSON export, Spring REST API, pure Servlets, TCP Socket responses, and Swing UI.
 */
public final class ReportSummaryHelper {

    private ReportSummaryHelper() {
    }

    public static Map<String, Object> buildSummaryCounts(BugReport report) {
        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("totalIssues", report.getTotalIssues());
        counts.put("attempted", report.countAttempted());
        counts.put("applied", report.countApplied());
        counts.put("repaired", report.countRepaired());
        counts.put("repairFailed", report.countRepairFailed());
        counts.put("skipped", report.countRepairSkipped());
        counts.put("verified", report.countVerified());
        counts.put("failed", report.countVerificationFailed());
        counts.put("unverifiable", report.countUnverifiable());
        return counts;
    }

    public static Map<String, Object> buildScanPayload(String sessionId, BugReport report) {
        Map<String, Object> data = new LinkedHashMap<>();
        if (sessionId != null) {
            data.put("sessionId", sessionId);
        }
        data.put("projectName", report.getProjectName());
        data.put("projectRoot", report.getProjectRoot() != null ? report.getProjectRoot().toString() : null);
        data.put("repairedRoot", report.getRepairedRoot() != null ? report.getRepairedRoot().toString() : null);
        data.put("filesScanned", report.getFilesScanned());
        data.put("totalIssues", report.getTotalIssues());
        data.put("attemptedCount", report.countAttempted());
        data.put("appliedCount", report.countApplied());
        data.put("repairedCount", report.countRepaired());
        data.put("repairFailedCount", report.countRepairFailed());
        data.put("skippedCount", report.countRepairSkipped());
        data.put("verifiedCount", report.countVerified());
        data.put("failedCount", report.countVerificationFailed());
        data.put("unverifiableCount", report.countUnverifiable());
        data.put("scanDurationMs", report.getScanDurationMs());
        data.put("appliedChanges", report.getAppliedChanges());
        data.put("issueVerifications", report.getIssueVerifications());
        data.put("issues", report.getIssues());
        return data;
    }
}
