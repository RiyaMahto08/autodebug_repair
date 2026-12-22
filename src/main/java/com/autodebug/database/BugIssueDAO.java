package com.autodebug.database;

import com.autodebug.model.BugIssue;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * DAO demonstrating {@link PreparedStatement} batch operations, parameterized filtering,
 * and status updates for {@link BugIssue} entities.
 */
public class BugIssueDAO {

    private final DatabaseManager dbManager;

    public BugIssueDAO(DatabaseManager dbManager) {
        this.dbManager = dbManager;
    }

    public BugIssueDAO() {
        this(DatabaseManager.getInstance());
    }

    public void insertIssuesInTransaction(Connection conn, String sessionId, List<BugIssue> issues) throws SQLException {
        if (issues == null || issues.isEmpty()) {
            return;
        }
        String sql = """
            INSERT INTO bug_issues (id, session_id, severity, category, source_type,
                                    file_path, line_number, description, suggested_fix,
                                    detected_at, repaired, verified)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (BugIssue issue : issues) {
                ps.setString(1, issue.getId());
                ps.setString(2, sessionId);
                ps.setString(3, issue.getSeverity().name());
                ps.setString(4, issue.getCategory().name());
                ps.setString(5, issue.getSourceType().name());
                ps.setString(6, issue.getFilePath());
                ps.setInt(7, issue.getLineNumber());
                ps.setString(8, issue.getDescription());
                ps.setString(9, issue.getSuggestedFix());
                ps.setTimestamp(10, Timestamp.from(issue.getDetectedAt()));
                ps.setBoolean(11, issue.isRepaired());
                ps.setBoolean(12, issue.isVerified());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    public List<BugIssue> findBySessionId(String sessionId) throws SQLException {
        List<BugIssue> list = new ArrayList<>();
        String sql = """
            SELECT id, severity, category, source_type, file_path, line_number,
                   description, suggested_fix, detected_at, repaired, verified
            FROM bug_issues
            WHERE session_id = ?
            ORDER BY line_number ASC
        """;
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, sessionId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Timestamp ts = rs.getTimestamp("detected_at");
                    BugIssue issue = new BugIssue(
                            rs.getString("id"),
                            BugIssue.Severity.valueOf(rs.getString("severity")),
                            BugIssue.Category.valueOf(rs.getString("category")),
                            BugIssue.SourceType.valueOf(rs.getString("source_type")),
                            rs.getString("file_path"),
                            rs.getInt("line_number"),
                            rs.getString("description"),
                            rs.getString("suggested_fix"),
                            ts != null ? ts.toInstant() : null
                    );
                    issue.setRepaired(rs.getBoolean("repaired"));
                    issue.setVerified(rs.getBoolean("verified"));
                    list.add(issue);
                }
            }
        }
        return list;
    }

    public Optional<BugIssue> findById(String issueId) throws SQLException {
        if (issueId == null || issueId.isBlank()) {
            return Optional.empty();
        }
        String sql = """
            SELECT id, severity, category, source_type, file_path, line_number,
                   description, suggested_fix, detected_at, repaired, verified
            FROM bug_issues
            WHERE id = ?
        """;
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, issueId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    Timestamp ts = rs.getTimestamp("detected_at");
                    BugIssue issue = new BugIssue(
                            rs.getString("id"),
                            BugIssue.Severity.valueOf(rs.getString("severity")),
                            BugIssue.Category.valueOf(rs.getString("category")),
                            BugIssue.SourceType.valueOf(rs.getString("source_type")),
                            rs.getString("file_path"),
                            rs.getInt("line_number"),
                            rs.getString("description"),
                            rs.getString("suggested_fix"),
                            ts != null ? ts.toInstant() : null
                    );
                    issue.setRepaired(rs.getBoolean("repaired"));
                    issue.setVerified(rs.getBoolean("verified"));
                    return Optional.of(issue);
                }
            }
        }
        return Optional.empty();
    }

    public void updateStatusesInTransaction(Connection conn, List<BugIssue> issues) throws SQLException {
        if (issues == null || issues.isEmpty()) {
            return;
        }
        String sql = "UPDATE bug_issues SET repaired = ?, verified = ? WHERE id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (BugIssue issue : issues) {
                ps.setBoolean(1, issue.isRepaired());
                ps.setBoolean(2, issue.isVerified());
                ps.setString(3, issue.getId());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    public void updateStatus(String issueId, boolean repaired, boolean verified) throws SQLException {
        String sql = "UPDATE bug_issues SET repaired = ?, verified = ? WHERE id = ?";
        try (Connection conn = dbManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setBoolean(1, repaired);
            ps.setBoolean(2, verified);
            ps.setString(3, issueId);
            ps.executeUpdate();
        }
    }
}
