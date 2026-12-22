package com.autodebug.database;

import com.autodebug.model.RepairChange;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * DAO demonstrating persistence and querying of applied source-code repairs.
 */
public class RepairDAO {

    public record RepairRecord(
            String id,
            String sessionId,
            String issueId,
            String filePath,
            int lineNumber,
            String description,
            String originalSnippet,
            String repairedSnippet,
            String strategy,
            Instant appliedAt
    ) {
        public RepairRecord(String id, String sessionId, String issueId, String filePath,
                            int lineNumber, String description, String originalSnippet,
                            String repairedSnippet, Instant appliedAt) {
            this(id, sessionId, issueId, filePath, lineNumber, description,
                    originalSnippet, repairedSnippet, "UNKNOWN", appliedAt);
        }
    }

    private final DatabaseManager dbManager;

    public RepairDAO(DatabaseManager dbManager) {
        this.dbManager = dbManager;
    }

    public RepairDAO() {
        this(DatabaseManager.getInstance());
    }

    public void deleteBySessionIdInTransaction(Connection conn, String sessionId) throws SQLException {
        String sql = "DELETE FROM repair_records WHERE session_id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, sessionId);
            ps.executeUpdate();
        }
    }

    public void insertRepairChangesInTransaction(Connection conn, String sessionId, List<RepairChange> changes) throws SQLException {
        if (changes == null || changes.isEmpty()) {
            return;
        }
        String sql = """
            INSERT INTO repair_records (id, session_id, issue_id, file_path, line_number,
                                        description, original_snippet, repaired_snippet, strategy, applied_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (RepairChange change : changes) {
                ps.setString(1, UUID.randomUUID().toString());
                ps.setString(2, sessionId);
                ps.setString(3, change.issueId());
                ps.setString(4, change.filePath());
                ps.setInt(5, change.lineNumber());
                ps.setString(6, change.description());
                ps.setString(7, change.originalSnippet());
                ps.setString(8, change.repairedSnippet());
                ps.setString(9, change.strategy() != null && !change.strategy().isBlank() ? change.strategy() : "UNKNOWN");
                ps.setTimestamp(10, Timestamp.from(Instant.now()));
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    public List<RepairRecord> findBySessionId(String sessionId) throws SQLException {
        List<RepairRecord> list = new ArrayList<>();
        String sql = """
            SELECT id, session_id, issue_id, file_path, line_number,
                   description, original_snippet, repaired_snippet, strategy, applied_at
            FROM repair_records
            WHERE session_id = ?
            ORDER BY applied_at ASC
        """;
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, sessionId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String strategy = rs.getString("strategy");
                    list.add(new RepairRecord(
                            rs.getString("id"),
                            rs.getString("session_id"),
                            rs.getString("issue_id"),
                            rs.getString("file_path"),
                            rs.getInt("line_number"),
                            rs.getString("description"),
                            rs.getString("original_snippet"),
                            rs.getString("repaired_snippet"),
                            strategy != null && !strategy.isBlank() ? strategy : "UNKNOWN",
                            rs.getTimestamp("applied_at").toInstant()
                    ));
                }
            }
        }
        return list;
    }
}
