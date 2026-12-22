package com.autodebug.database;

import com.autodebug.model.BugIssue;
import com.autodebug.model.BugReport;
import com.autodebug.model.RepairChange;
import com.autodebug.model.RepairVerificationResult;
import com.autodebug.verifier.VerificationEngine.VerificationResult;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * High-level DAO managing entire scan sessions within an ACID transaction.
 *
 * <p>Demonstrates coordinated multi-table transactional persistence:
 * {@code projects} -> {@code scan_sessions} -> {@code bug_issues} -> {@code repair_records}.
 */
public class ScanSessionDAO {

    public record SessionSummary(
            String id,
            String projectId,
            String projectName,
            Instant scannedAt,
            int filesScanned,
            long scanDurationMs,
            int totalIssues,
            String repairedRoot
    ) {}

    private final DatabaseManager dbManager;
    private final ProjectDAO projectDAO;
    private final BugIssueDAO bugIssueDAO;
    private final RepairDAO repairDAO;
    private final VerificationDAO verificationDAO;

    public ScanSessionDAO(DatabaseManager dbManager) {
        this.dbManager = dbManager;
        this.projectDAO = new ProjectDAO(dbManager);
        this.bugIssueDAO = new BugIssueDAO(dbManager);
        this.repairDAO = new RepairDAO(dbManager);
        this.verificationDAO = new VerificationDAO(dbManager);
    }

    public ScanSessionDAO() {
        this(DatabaseManager.getInstance());
    }

    /**
     * Persists a full {@link BugReport} atomically in a single JDBC transaction.
     *
     * @param report the bug report to persist
     * @return the generated session ID
     */
    public String saveBugReport(BugReport report) throws SQLException {
        return dbManager.executeInTransaction(conn -> {
            String projectId = UUID.nameUUIDFromBytes(report.getProjectRoot().toString().getBytes()).toString();
            ProjectDAO.ProjectRecord project = new ProjectDAO.ProjectRecord(
                    projectId,
                    report.getProjectName(),
                    report.getProjectRoot().toString(),
                    Instant.now()
            );
            projectDAO.saveInTransaction(conn, project);

            String sessionId = UUID.randomUUID().toString();
            String sessionSql = """
                INSERT INTO scan_sessions (id, project_id, scanned_at, files_scanned,
                                          scan_duration_ms, total_issues, repaired_root)
                VALUES (?, ?, ?, ?, ?, ?, ?)
            """;
            try (PreparedStatement ps = conn.prepareStatement(sessionSql)) {
                ps.setString(1, sessionId);
                ps.setString(2, projectId);
                ps.setTimestamp(3, Timestamp.from(report.getScannedAt()));
                ps.setInt(4, report.getFilesScanned());
                ps.setLong(5, report.getScanDurationMs());
                ps.setInt(6, report.getTotalIssues());
                ps.setString(7, report.getRepairedRoot() != null ? report.getRepairedRoot().toString() : null);
                ps.executeUpdate();
            }

            bugIssueDAO.insertIssuesInTransaction(conn, sessionId, report.getIssues());
            repairDAO.insertRepairChangesInTransaction(conn, sessionId, report.getAppliedChanges());
            if (!report.getIssueVerifications().isEmpty()) {
                verificationDAO.saveIssueVerificationsInTransaction(conn, sessionId, report.getIssueVerifications());
            }

            return sessionId;
        });
    }

    /**
     * Persists updated repair state ({@code repaired_root}, {@code repair_records},
     * and {@code bug_issues.repaired/verified} flags) for an existing session atomically.
     */
    public void saveRepairState(String sessionId, BugReport report) throws SQLException {
        dbManager.executeInTransaction(conn -> {
            String updateSql = "UPDATE scan_sessions SET repaired_root = ? WHERE id = ?";
            try (PreparedStatement ps = conn.prepareStatement(updateSql)) {
                ps.setString(1, report.getRepairedRoot() != null ? report.getRepairedRoot().toString() : null);
                ps.setString(2, sessionId);
                int updated = ps.executeUpdate();
                if (updated == 0) {
                    throw new SQLException("Scan session not found for repair state update: " + sessionId);
                }
            }

            repairDAO.deleteBySessionIdInTransaction(conn, sessionId);
            repairDAO.insertRepairChangesInTransaction(conn, sessionId, report.getAppliedChanges());
            // Clear stale verification rows when a fresh repair runs on an existing session
            verificationDAO.saveIssueVerificationsInTransaction(conn, sessionId, report.getIssueVerifications());
            bugIssueDAO.updateStatusesInTransaction(conn, report.getIssues());
            return null;
        });
    }

    /**
     * Persists an aggregate verification result, individual per-issue verification records,
     * and updated issue {@code repaired}/{@code verified} flags atomically.
     */
    public void saveVerificationState(String sessionId,
                                      BugReport report,
                                      VerificationResult result,
                                      VerificationDAO verificationDAO) throws SQLException {
        dbManager.executeInTransaction(conn -> {
            verificationDAO.saveVerificationInTransaction(conn, sessionId, result);
            List<RepairVerificationResult> perIssue =
                    (result.issueResults() != null && !result.issueResults().isEmpty())
                            ? result.issueResults()
                            : report.getIssueVerifications();
            verificationDAO.saveIssueVerificationsInTransaction(conn, sessionId, perIssue);
            bugIssueDAO.updateStatusesInTransaction(conn, report.getIssues());
            return null;
        });
    }

    /**
     * Retrieves all past scan sessions ordered from newest to oldest.
     */
    public List<SessionSummary> getRecentSessions(int limit) throws SQLException {
        List<SessionSummary> list = new ArrayList<>();
        String sql = """
            SELECT s.id, s.project_id, p.name AS project_name, s.scanned_at,
                   s.files_scanned, s.scan_duration_ms, s.total_issues, s.repaired_root
            FROM scan_sessions s
            JOIN projects p ON s.project_id = p.id
            ORDER BY s.scanned_at DESC
            LIMIT ?
        """;
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, limit > 0 ? limit : 50);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new SessionSummary(
                            rs.getString("id"),
                            rs.getString("project_id"),
                            rs.getString("project_name"),
                            rs.getTimestamp("scanned_at").toInstant(),
                            rs.getInt("files_scanned"),
                            rs.getLong("scan_duration_ms"),
                            rs.getInt("total_issues"),
                            rs.getString("repaired_root")
                    ));
                }
            }
        }
        return list;
    }

    /**
     * Loads a past scan session into an in-memory {@link BugReport}.
     */
    public Optional<BugReport> loadBugReport(String sessionId) throws SQLException {
        String sessionSql = """
            SELECT s.id, s.project_id, p.name AS project_name, p.root_path,
                   s.scanned_at, s.files_scanned, s.scan_duration_ms, s.repaired_root
            FROM scan_sessions s
            JOIN projects p ON s.project_id = p.id
            WHERE s.id = ?
        """;
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sessionSql)) {
            ps.setString(1, sessionId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                String projName = rs.getString("project_name");
                Path projRoot = Path.of(rs.getString("root_path"));
                BugReport report = new BugReport(projName, projRoot);
                report.setFilesScanned(rs.getInt("files_scanned"));
                report.setScanDurationMs(rs.getLong("scan_duration_ms"));
                String repRoot = rs.getString("repaired_root");
                if (repRoot != null && !repRoot.isBlank()) {
                    report.setRepairedRoot(Path.of(repRoot));
                }

                // Load issues
                List<BugIssue> issues = bugIssueDAO.findBySessionId(sessionId);
                Map<String, BugIssue> issueById = new HashMap<>();
                for (BugIssue issue : issues) {
                    report.addIssue(issue);
                    issueById.put(issue.getId(), issue);
                }

                // Load repair records if any
                List<RepairDAO.RepairRecord> repairs = repairDAO.findBySessionId(sessionId);
                for (RepairDAO.RepairRecord r : repairs) {
                    report.addAppliedChange(new RepairChange(
                            r.issueId(), r.filePath(), r.lineNumber(), r.description(),
                            r.originalSnippet(), r.repairedSnippet(), r.strategy()
                    ));
                    BugIssue linked = issueById.get(r.issueId());
                    if (linked != null && linked.getRepairStrategy() == null) {
                        linked.setRepairStrategy(r.strategy());
                        if (linked.isRepaired()) {
                            linked.setRepairStatus("APPLIED");
                        }
                    }
                }

                // Load individual verification records if any
                List<RepairVerificationResult> verResults = verificationDAO.findIssueVerificationsBySessionId(sessionId);
                report.setIssueVerifications(verResults);
                for (RepairVerificationResult vr : verResults) {
                    BugIssue linked = issueById.get(vr.issueId());
                    if (linked != null) {
                        linked.setRepairStrategy(vr.repairStrategy());
                        linked.setRepairStatus(vr.repairStatus());
                        linked.setVerificationStatus(vr.status());
                        linked.setVerificationReason(vr.reason());
                    }
                }

                return Optional.of(report);
            }
        }
    }

    public boolean deleteSession(String sessionId) throws SQLException {
        String sql = "DELETE FROM scan_sessions WHERE id = ?";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, sessionId);
            return ps.executeUpdate() > 0;
        }
    }
}

