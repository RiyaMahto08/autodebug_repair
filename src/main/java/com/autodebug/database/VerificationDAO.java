package com.autodebug.database;

import com.autodebug.verifier.VerificationEngine.VerificationResult;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * DAO demonstrating persistence and retrieval of verification records.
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
}

