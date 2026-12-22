package com.autodebug.database;

import com.autodebug.model.BugIssue;
import com.autodebug.model.BugReport;
import com.autodebug.model.RepairChange;
import com.autodebug.model.RepairVerificationResult;
import com.autodebug.model.VerificationStatus;
import com.autodebug.verifier.VerificationEngine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests verifying the Section C Part 1 JDBC Database & Transaction Architecture:
 * Connection, Statement, PreparedStatement, ResultSet, SQLException, and commit/rollback.
 */
class JdbcDatabaseTest {

    private DatabaseManager dbManager;
    private ProjectDAO projectDAO;
    private ScanSessionDAO sessionDAO;
    private BugIssueDAO bugIssueDAO;
    private RepairDAO repairDAO;
    private VerificationDAO verificationDAO;

    @BeforeEach
    void setUp() {
        // Use an isolated in-memory H2 database per test
        String uniqueDbName = "testdb_" + UUID.randomUUID().toString().replace('-', '_');
        String testUrl = "jdbc:h2:mem:" + uniqueDbName + ";MODE=MySQL;DATABASE_TO_UPPER=false;DB_CLOSE_DELAY=-1";
        dbManager = new DatabaseManager(testUrl, "sa", "");
        projectDAO = new ProjectDAO(dbManager);
        sessionDAO = new ScanSessionDAO(dbManager);
        bugIssueDAO = new BugIssueDAO(dbManager);
        repairDAO = new RepairDAO(dbManager);
        verificationDAO = new VerificationDAO(dbManager);
    }

    @Test
    @DisplayName("Statement: initSchema successfully creates all tables")
    void testInitSchema() throws SQLException {
        try (Connection conn = dbManager.getConnection();
             Statement stmt = conn.createStatement()) {
            assertDoesNotThrow(() -> stmt.executeQuery("SELECT count(*) FROM projects"));
            assertDoesNotThrow(() -> stmt.executeQuery("SELECT count(*) FROM scan_sessions"));
            assertDoesNotThrow(() -> stmt.executeQuery("SELECT count(*) FROM bug_issues"));
            assertDoesNotThrow(() -> stmt.executeQuery("SELECT count(*) FROM repair_records"));
            assertDoesNotThrow(() -> stmt.executeQuery("SELECT count(*) FROM verification_records"));
        }
    }

    @Test
    @DisplayName("PreparedStatement & ResultSet: ProjectDAO CRUD operations")
    void testProjectCRUD() throws SQLException {
        String id = "proj-1";
        ProjectDAO.ProjectRecord record = new ProjectDAO.ProjectRecord(
                id, "AutoDebugSample", "/path/to/project", Instant.now()
        );

        projectDAO.save(record);

        Optional<ProjectDAO.ProjectRecord> fetched = projectDAO.findById(id);
        assertTrue(fetched.isPresent());
        assertEquals("AutoDebugSample", fetched.get().name());
        assertEquals("/path/to/project", fetched.get().rootPath());

        List<ProjectDAO.ProjectRecord> all = projectDAO.findAll();
        assertEquals(1, all.size());

        assertTrue(projectDAO.delete(id));
        assertTrue(projectDAO.findById(id).isEmpty());
    }

    @Test
    @DisplayName("Transaction: Atomicity & Rollback upon failure")
    void testTransactionRollback() {
        assertThrows(SQLException.class, () -> {
            dbManager.executeInTransaction(conn -> {
                ProjectDAO.ProjectRecord valid = new ProjectDAO.ProjectRecord(
                        "tx-proj-1", "TxProject", "/path/tx", Instant.now()
                );
                projectDAO.saveInTransaction(conn, valid);

                // Deliberately trigger a SQLException (duplicate key or invalid SQL)
                try (Statement stmt = conn.createStatement()) {
                    stmt.executeUpdate("INSERT INTO non_existent_table VALUES ('err')");
                }
                return null;
            });
        });

        // Verify the project was rolled back and is NOT in the database
        assertDoesNotThrow(() -> {
            Optional<ProjectDAO.ProjectRecord> rolledBack = projectDAO.findById("tx-proj-1");
            assertTrue(rolledBack.isEmpty(), "Transaction rollback should have discarded tx-proj-1");
        });
    }

    @Test
    @DisplayName("ScanSessionDAO: Transactional save and reload of full BugReport")
    void testSaveAndLoadBugReport() throws SQLException {
        BugReport report = new BugReport("SampleApp", Path.of("/workspace/SampleApp"));
        report.setFilesScanned(12);
        report.setScanDurationMs(450);

        BugIssue issue1 = new BugIssue(
                BugIssue.Severity.HIGH,
                BugIssue.Category.NULL_POINTER,
                "src/Service.java",
                42,
                "Potential NPE on obj",
                "Add null check"
        );
        BugIssue issue2 = new BugIssue(
                BugIssue.Severity.MEDIUM,
                BugIssue.Category.RESOURCE_LEAK,
                "src/Repo.java",
                18,
                "Stream not closed",
                "Wrap in try-with-resources"
        );
        report.addIssue(issue1);
        report.addIssue(issue2);

        RepairChange change = new RepairChange(
                issue1.getId(),
                "src/Service.java",
                42,
                "Added null guard",
                "obj.action();",
                "if (obj != null) { obj.action(); }"
        );
        report.addAppliedChange(change);

        String sessionId = sessionDAO.saveBugReport(report);
        assertNotNull(sessionId);

        // Verify loaded report preserves exact BugIssue IDs and matches RepairChange.issueId()
        Optional<BugReport> loadedOpt = sessionDAO.loadBugReport(sessionId);
        assertTrue(loadedOpt.isPresent());
        BugReport loaded = loadedOpt.get();
        assertEquals("SampleApp", loaded.getProjectName());
        assertEquals(12, loaded.getFilesScanned());
        assertEquals(2, loaded.getTotalIssues());
        assertEquals(1, loaded.getAppliedChanges().size());

        List<String> loadedIssueIds = loaded.getIssues().stream().map(BugIssue::getId).toList();
        assertTrue(loadedIssueIds.contains(issue1.getId()), "Original UUID of issue1 must be preserved");
        assertTrue(loadedIssueIds.contains(issue2.getId()), "Original UUID of issue2 must be preserved");
        assertEquals(loaded.getAppliedChanges().get(0).issueId(),
                loaded.getIssues().stream()
                        .filter(i -> i.getId().equals(issue1.getId()))
                        .findFirst().orElseThrow().getId(),
                "RepairChange.issueId() must match reloaded BugIssue.getId()");

        // Verify repair state persistence updates repaired_root, repair_records, and issue flags
        Path repairedRoot = Path.of("/tmp/repaired-sample");
        loaded.setRepairedRoot(repairedRoot);
        loaded.getIssues().stream().filter(i -> i.getId().equals(issue1.getId())).forEach(i -> i.setRepaired(true));
        sessionDAO.saveRepairState(sessionId, loaded);

        BugReport afterRepair = sessionDAO.loadBugReport(sessionId).orElseThrow();
        assertEquals(repairedRoot, afterRepair.getRepairedRoot());
        assertEquals(1, afterRepair.countRepaired());
        assertEquals(0, afterRepair.countVerified());
        assertTrue(afterRepair.getIssues().stream()
                .filter(i -> i.getId().equals(issue1.getId()))
                .findFirst().orElseThrow().isRepaired());

        // Verify verification state persistence updates verified flag, verification_records, and issue_verification_records
        List<RepairVerificationResult> perIssue = List.of(
                new RepairVerificationResult(
                        issue1.getId(), "src/Service.java", 42,
                        "StringComparisonRepairStrategy", "APPLIED",
                        VerificationStatus.VERIFIED, "Targeted ServiceTest passed (1/1)", 1, 0),
                new RepairVerificationResult(
                        issue2.getId(), "src/Repo.java", 18,
                        "NONE", "SKIPPED",
                        VerificationStatus.UNVERIFIABLE, "No safe automated repair strategy", 0, 0)
        );
        VerificationEngine.VerificationResult verResult = new VerificationEngine.VerificationResult(
                true, true, 5, 0, "All tests passed", perIssue, 1, 0, 1, 0, 0, false
        );
        afterRepair.getIssues().stream().filter(BugIssue::isRepaired).forEach(i -> i.setVerified(true));
        sessionDAO.saveVerificationState(sessionId, afterRepair, verResult, verificationDAO);

        BugReport afterVerify = sessionDAO.loadBugReport(sessionId).orElseThrow();
        assertEquals(1, afterVerify.countVerified());
        assertEquals(1, afterVerify.countUnverifiable());
        assertEquals(2, afterVerify.getIssueVerifications().size());
        assertEquals(issue1.getId(), bugIssueDAO.findById(issue1.getId()).orElseThrow().getId());

        Optional<VerificationDAO.StoredVerification> storedVer = verificationDAO.findBySessionId(sessionId);
        assertTrue(storedVer.isPresent());
        assertTrue(storedVer.get().compilationPassed());
        assertTrue(storedVer.get().testsPassed());
        assertEquals(5, storedVer.get().testTotal());

        List<RepairVerificationResult> storedPerIssue = verificationDAO.findIssueVerificationsBySessionId(sessionId);
        assertEquals(2, storedPerIssue.size());
        assertTrue(storedPerIssue.stream().anyMatch(r ->
                r.issueId().equals(issue1.getId()) && r.status() == VerificationStatus.VERIFIED
                        && r.targetedTestsRun() == 1));
        assertTrue(storedPerIssue.stream().anyMatch(r ->
                r.issueId().equals(issue2.getId()) && r.status() == VerificationStatus.UNVERIFIABLE));

        // Verify invalid session ID fails explicitly on saveRepairState
        assertThrows(SQLException.class, () -> sessionDAO.saveRepairState("missing-session-id", afterVerify));
    }
}

