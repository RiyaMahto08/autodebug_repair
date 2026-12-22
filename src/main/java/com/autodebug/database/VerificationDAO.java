package com.autodebug.database;

import com.autodebug.model.RepairVerificationResult;
import com.autodebug.model.VerificationStatus;
import com.autodebug.verifier.VerificationEngine.VerificationResult;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * DAO demonstrating persistence and retrieval of aggregate and per-issue verification records.
 */
public class VerificationDAO {

    public record StoredVerification(
            String id,
            String sessionId,
            boolean compilationPassed,
            boolean testsPassed,
            int testTotal,
            int testFailed,
            String details,
            Instant verifiedAt
    ) {}

    private final DatabaseManager dbManager;

    public VerificationDAO(DatabaseManager dbManager) {
        this.dbManager = dbManager;
    }

    public VerificationDAO() {
        this(DatabaseManager.getInstance());
    }

    public void saveVerification(String sessionId, VerificationResult result) throws SQLException {
        try (Connection conn = dbManager.getConnection()) {
            saveVerificationInTransaction(conn, sessionId, result);
            if (result.issueResults() != null && !result.issueResults().isEmpty()) {
                saveIssueVerificationsInTransaction(conn, sessionId, result.issueResults());
            }
        }
    }

    public void saveVerificationInTransaction(Connection conn, String sessionId, VerificationResult result) throws SQLException {
        String sql = """
            INSERT INTO verification_records (id, session_id, compilation_passed, tests_passed,
                                              test_total, test_failed, details, verified_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
        """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, UUID.randomUUID().toString());
            ps.setString(2, sessionId);
            ps.setBoolean(3, result.compilationPassed());
            ps.setBoolean(4, result.testsPassed());
            ps.setInt(5, result.testTotal());
            ps.setInt(6, result.testFailed());
            ps.setString(7, result.details());
            ps.setTimestamp(8, Timestamp.from(Instant.now()));
            ps.executeUpdate();
        }
    }

    public void saveIssueVerificationsInTransaction(Connection conn,
                                                    String sessionId,
                                                    List<RepairVerificationResult> results) throws SQLException {
        String deleteSql = "DELETE FROM issue_verification_records WHERE session_id = ?";
        try (PreparedStatement delPs = conn.prepareStatement(deleteSql)) {
            delPs.setString(1, sessionId);
            delPs.executeUpdate();
        }

        if (results == null || results.isEmpty()) {
            return;
        }

        String insertSql = """
            INSERT INTO issue_verification_records (
                id, session_id, issue_id, file_path, line_number,
                repair_strategy, repair_status, verification_status,
                reason, targeted_tests_run, targeted_tests_failed, verified_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """;
        Timestamp now = Timestamp.from(Instant.now());
        try (PreparedStatement ps = conn.prepareStatement(insertSql)) {
            for (RepairVerificationResult r : results) {
                ps.setString(1, UUID.randomUUID().toString());
                ps.setString(2, sessionId);
                ps.setString(3, r.issueId());
                ps.setString(4, r.filePath());
                ps.setInt(5, r.lineNumber());
                ps.setString(6, r.repairStrategy());
                ps.setString(7, r.repairStatus() != null ? r.repairStatus() : "SKIPPED");
                ps.setString(8, r.status() != null ? r.status().name() : VerificationStatus.UNVERIFIABLE.name());
                ps.setString(9, r.reason());
                ps.setInt(10, r.targetedTestsRun());
                ps.setInt(11, r.targetedTestsFailed());
                ps.setTimestamp(12, now);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    public Optional<StoredVerification> findBySessionId(String sessionId) throws SQLException {
        String sql = """
            SELECT id, session_id, compilation_passed, tests_passed,
                   test_total, test_failed, details, verified_at
            FROM verification_records
            WHERE session_id = ?
            ORDER BY verified_at DESC
            LIMIT 1
        """;
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, sessionId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(new StoredVerification(
                            rs.getString("id"),
                            rs.getString("session_id"),
                            rs.getBoolean("compilation_passed"),
                            rs.getBoolean("tests_passed"),
                            rs.getInt("test_total"),
                            rs.getInt("test_failed"),
                            rs.getString("details"),
                            rs.getTimestamp("verified_at").toInstant()
                    ));
                }
            }
        }
        return Optional.empty();
    }

    public List<RepairVerificationResult> findIssueVerificationsBySessionId(String sessionId) throws SQLException {
        List<RepairVerificationResult> list = new ArrayList<>();
        String sql = """
            SELECT issue_id, file_path, line_number, repair_strategy, repair_status,
                   verification_status, reason, targeted_tests_run, targeted_tests_failed
            FROM issue_verification_records
            WHERE session_id = ?
            ORDER BY line_number ASC
        """;
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, sessionId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    VerificationStatus status;
                    try {
                        status = VerificationStatus.valueOf(rs.getString("verification_status"));
                    } catch (Exception e) {
                        status = VerificationStatus.UNVERIFIABLE;
                    }
                    list.add(new RepairVerificationResult(
                            rs.getString("issue_id"),
                            rs.getString("file_path"),
                            rs.getInt("line_number"),
                            rs.getString("repair_strategy"),
                            rs.getString("repair_status"),
                            status,
                            rs.getString("reason"),
                            rs.getInt("targeted_tests_run"),
                            rs.getInt("targeted_tests_failed")
                    ));
                }
            }
        }
        return list;
    }
}
