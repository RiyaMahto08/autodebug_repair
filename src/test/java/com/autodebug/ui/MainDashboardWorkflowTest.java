package com.autodebug.ui;

import com.autodebug.TestSampleProject;
import com.autodebug.database.DatabaseManager;
import com.autodebug.database.ScanSessionDAO;
import com.autodebug.model.BugIssue;
import com.autodebug.model.BugReport;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.*;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("MainDashboard End-to-End Functional Verification Test")
class MainDashboardWorkflowTest {

    @BeforeAll
    static void setupDatabase() {
        System.setProperty("autodebug.db.url", "jdbc:h2:mem:autodebug_ui_test;MODE=MySQL;DATABASE_TO_UPPER=false;DB_CLOSE_DELAY=-1");
        System.setProperty("autodebug.db.user", "sa");
        System.setProperty("autodebug.db.password", "");
        DatabaseManager.resetInstance();
    }

    @Test
    @DisplayName("Verify complete AutoDebug UI workflow repairing original files in place with automatic backup")
    void testCompleteDashboardWorkflow(@TempDir Path tempParent) throws Exception {
        Path demoRoot = TestSampleProject.create(tempParent);
        assertTrue(Files.isDirectory(demoRoot), "sample project must exist at " + demoRoot);

        // Snapshot original source files to verify they are never corrupted
        Path origAuthFile = demoRoot.resolve("src/main/java/com/demo/AuthService.java");
        Path origParserFile = demoRoot.resolve("src/main/java/com/demo/DataParser.java");
        String origAuthSource = Files.readString(origAuthFile);
        String origParserSource = Files.readString(origParserFile);
        assertTrue(origAuthSource.contains("role == \"ADMIN\""), "Original file must contain string defect");
        assertTrue(origParserSource.contains("catch (NumberFormatException e) {"), "Original file must contain empty catch");

        // Instantiate Swing Dashboard
        MainDashboard dashboard = new MainDashboard();
        dashboard.setSuppressDialogsForTesting(true);

        // ── 1. Project selection / loading ───────────────────────────────────────
        dashboard.loadProject(demoRoot);
        assertEquals(demoRoot, dashboard.getSelectedProject(), "Feature 1: Project path should be loaded");
        assertTrue(dashboard.getBtnScan().isEnabled(), "Feature 1: Scan button must be enabled once project is loaded");
        assertTrue(dashboard.getStatusText().contains("Project loaded"), "Feature 1: Status bar should report project loaded");

        // ── 2. Project scanning ──────────────────────────────────────────────────
        java.util.concurrent.CountDownLatch scanLatch = new java.util.concurrent.CountDownLatch(1);
        SwingWorker<BugReport, ?> scanWorker = dashboard.runScan(scanLatch::countDown);
        assertNotNull(scanWorker, "Feature 2: runScan should launch a SwingWorker");
        assertTrue(scanLatch.await(60, TimeUnit.SECONDS), "Scan worker must complete within 60s");
        BugReport report = scanWorker.get();

        assertNotNull(report, "Feature 2: BugReport must not be null");
        assertEquals(5, report.getFilesScanned(), "Feature 2: All 5 Java files must be scanned");
        assertTrue(report.getScanDurationMs() > 0, "Feature 2: Scan duration must be positive");
        assertTrue(dashboard.getBtnRepair().isEnabled(), "Feature 2: Auto-repair button must be enabled after scan");
        assertTrue(dashboard.getBtnExport().isEnabled(), "Feature 2: Export button must be enabled after scan");
        assertTrue(dashboard.getBtnSaveDb().isEnabled(), "Feature 2: Save to DB button must be enabled after scan");

        // ── 3. Bug/error detection and correct categorization ─────────────────────
        assertTrue(report.getTotalIssues() >= 3, "Feature 3: Should detect issues in sample project");
        boolean hasLogicError = report.getIssues().stream().anyMatch(i -> i.getCategory() == BugIssue.Category.LOGIC_ERROR);
        boolean hasEmptyCatch = report.getIssues().stream().anyMatch(i -> i.getCategory() == BugIssue.Category.UNHANDLED_EXCEPTION);
        boolean hasStyle      = report.getIssues().stream().anyMatch(i -> i.getCategory() == BugIssue.Category.STYLE);

        assertTrue(hasLogicError, "Feature 3: Must detect LOGIC_ERROR (string comparison ==)");
        assertTrue(hasEmptyCatch, "Feature 3: Must detect UNHANDLED_EXCEPTION (empty catch block)");
        assertTrue(hasStyle,      "Feature 3: Must detect STYLE (magic number literal)");

        // ── 4. Issue count and severity displayed correctly ──────────────────────
        MainDashboard.IssueTableModel model = dashboard.getTableModel();
        assertEquals(report.getTotalIssues(), model.getRowCount(), "Feature 4: Table row count must equal total issues");
        assertEquals(String.valueOf(report.getTotalIssues()), dashboard.getTotalCountText(),
                "Feature 4: Total count card must display correct issue count");

        // Verify table column contents
        for (int row = 0; row < model.getRowCount(); row++) {
            assertNotNull(model.getValueAt(row, 0), "Severity column must be non-null");
            assertNotNull(model.getValueAt(row, 1), "Category column must be non-null");
            assertNotNull(model.getValueAt(row, 2), "Description column must be non-null");
            assertNotNull(model.getValueAt(row, 3), "File column must be non-null");
            assertTrue((Integer) model.getValueAt(row, 4) > 0, "Line number must be positive");
            assertEquals("— No", model.getValueAt(row, 5), "Before repair, column should be '— No'");
            assertEquals("— Untested", model.getValueAt(row, 6), "Before repair, column should be '— Untested'");
        }

        // ── 5. Suggested fixes generated correctly ───────────────────────────────
        BugIssue stringIssue = report.getIssues().stream()
                .filter(i -> i.getCategory() == BugIssue.Category.LOGIC_ERROR)
                .findFirst().orElseThrow();
        assertNotNull(stringIssue.getSuggestedFix(), "Feature 5: String issue must have suggested fix");
        assertTrue(stringIssue.getSuggestedFix().contains(".equals("),
                "Feature 5: Suggested fix for string comparison must recommend .equals()");

        BugIssue catchIssue = report.getIssues().stream()
                .filter(i -> i.getCategory() == BugIssue.Category.UNHANDLED_EXCEPTION)
                .findFirst().orElseThrow();
        assertNotNull(catchIssue.getSuggestedFix(), "Feature 5: Catch issue must have suggested fix");

        // Safe Isolated Copy is selected by default so original project stays untouched
        assertTrue(dashboard.getRbIsolatedMode().isSelected(),
                "Safe Isolated Copy must be selected by default");

        // ── 6. Auto-repair writes modified files to separate output folder ───────
        java.util.concurrent.CountDownLatch repairLatch = new java.util.concurrent.CountDownLatch(1);
        SwingWorker<MainDashboard.RepairAndVerifyResult, Void> repairWorker = dashboard.runRepair(repairLatch::countDown);
        assertNotNull(repairWorker, "Feature 6: runRepair should launch a SwingWorker");
        assertTrue(repairLatch.await(120, TimeUnit.SECONDS), "Repair worker must complete within 120s");
        MainDashboard.RepairAndVerifyResult repairResult = repairWorker.get();

        assertNotNull(repairResult, "Feature 6: RepairAndVerifyResult must not be null");
        assertEquals(5, repairResult.repairResult().attempted(), "Feature 6: Should attempt all 5 issues");
        assertEquals(3, repairResult.repairResult().applied(), "Feature 6: All 3 defect repairs should apply");
        assertEquals(0, repairResult.repairResult().repairFailed(), "Feature 6: 0 repairs should fail");
        assertEquals(2, repairResult.repairResult().skipped(), "Feature 6: 2 STYLE magic numbers should be skipped");
        assertNotEquals(demoRoot, repairResult.isolatedRoot(),
                "Feature 6: Isolated copy must be separate from original project root");
        assertTrue(repairResult.isolatedRoot().getFileName().toString().startsWith("sample_project-autodebug-repaired-"),
                "Feature 6: Repaired folder must be named sample_project-autodebug-repaired-<timestamp>");

        // Verify original files remain completely UNTOUCHED
        assertEquals(origAuthSource, Files.readString(origAuthFile),
                "Feature 6: Original AuthService.java must remain untouched");
        assertEquals(origParserSource, Files.readString(origParserFile),
                "Feature 6: Original DataParser.java must remain untouched");

        // Verify the repaired files in the separate output folder were actually modified
        String repairedAuthSource = Files.readString(repairResult.isolatedRoot().resolve("src/main/java/com/demo/AuthService.java"));
        assertTrue(repairedAuthSource.contains("\"ADMIN\".equals(role)"),
                "Feature 6: role == \"ADMIN\" must be modified in repaired AuthService.java");
        assertTrue(repairedAuthSource.contains("!\"USER\".equals(role)"),
                "Feature 6: role != \"USER\" must be modified in repaired AuthService.java");

        String repairedParserSource = Files.readString(repairResult.isolatedRoot().resolve("src/main/java/com/demo/DataParser.java"));
        assertTrue(repairedParserSource.contains("e.printStackTrace();"),
                "Feature 6: Empty catch must have e.printStackTrace() injected in repaired DataParser.java");

        String repairedConfigSource = Files.readString(repairResult.isolatedRoot().resolve("src/main/java/com/demo/ServerConfig.java"));
        assertFalse(repairedConfigSource.contains("AUTO_DEBUG_MAGIC_NUMBER_86400"),
                "Feature 6: Default defect repair must NOT auto-extract magic numbers");

        // Verify UI stats and diff view
        assertEquals("3", dashboard.getRepairsSucceededText(), "Feature 6: Applied repairs card should display 3");
        assertEquals("0", dashboard.getRepairsFailedText(), "Feature 6: Failed repairs card should display 0");
        assertEquals("2", dashboard.getRepairsSkippedText(), "Feature 6: Skipped repairs card should display 2");
        assertEquals("5", dashboard.getRepairsAttemptedText(), "Feature 6: Attempted repairs card should display 5");
        assertNotNull(dashboard.getCurrentSessionId(), "Feature 6: Auto-Repair must auto-persist session to DB");
        assertTrue(dashboard.getRepairedCopyText().contains("Repaired Copy"),
                "Feature 6: Status bar must display isolated repaired copy path");
        assertTrue(dashboard.getRepairedLocationText().contains("Repaired Project Copy"),
                "Feature 6: Location bar must display repaired project copy path");
        assertTrue(dashboard.getBtnOpenRepaired().isEnabled(),
                "Feature 6: Open Repaired Project button must be enabled after repair");
        assertTrue(dashboard.getBtnRepair().getActionListeners().length > 0,
                "Feature 6: Auto-Repair button must be wired to an action listener");
        assertTrue(dashboard.getSuggestedFixText().contains("Root Cause:")
                        && dashboard.getSuggestedFixText().contains("Repaired Code:")
                        && dashboard.getSuggestedFixText().contains("Repair Explanation:"),
                "Feature 6: UI detail pane must display root cause, repaired code, and repair explanation. Got:\n"
                        + dashboard.getSuggestedFixText());

        // ── 7. Verification confirms whether the repair succeeded or failed ───────
        assertNotNull(repairResult.verificationResult(), "Feature 7: VerificationResult must not be null");
        assertTrue(repairResult.verificationResult().isFullyVerified(),
                "Feature 7: Verification must be fully verified (exit code 0, all tests passed)");
        assertTrue(repairResult.verificationResult().compilationPassed(),
                "Feature 7: Compilation must pass");
        assertTrue(repairResult.verificationResult().testsPassed(),
                "Feature 7: Tests must pass");
        assertEquals(4, repairResult.verificationResult().testTotal(),
                "Feature 7: All 4 tests in sample project must have run");
        assertEquals(0, repairResult.verificationResult().testFailed(),
                "Feature 7: 0 tests must have failed in sample project");

        // Verify UI reflects verification status
        assertEquals("PASSED", dashboard.getVerificationResultText(),
                "Feature 7: UI verification card must show PASSED");
        assertTrue(dashboard.getStatusText().contains("Repaired & Verified"),
                "Feature 7: Status bar must confirm Repaired & Verified");

        // Verify table model reflects repaired and verified status
        boolean anyRepairedInTable = false;
        boolean anyVerifiedInTable = false;
        for (int r = 0; r < model.getRowCount(); r++) {
            if ("✅ Yes".equals(model.getValueAt(r, 5))) {
                anyRepairedInTable = true;
                if ("✅ Passed".equals(model.getValueAt(r, 6))) {
                    anyVerifiedInTable = true;
                }
            }
        }
        assertTrue(anyRepairedInTable, "Feature 7: Table must show '✅ Yes' for repaired issues");
        assertTrue(anyVerifiedInTable, "Feature 7: Table must show '✅ Passed' for verified issues");

        // ── 8. Results/output are correctly displayed and saved ───────────────────
        // Test JSON export
        Path tempExport = Files.createTempFile("autodebug-report-", ".json");
        try {
            dashboard.exportReportToFile(tempExport);
            assertTrue(Files.isRegularFile(tempExport) && Files.size(tempExport) > 0,
                    "Feature 8: Exported report file must exist and have content");
            String jsonContent = Files.readString(tempExport);
            assertTrue(jsonContent.contains("sample_project"), "Feature 8: Exported JSON must contain project name");
            assertTrue(jsonContent.contains("LOGIC_ERROR"), "Feature 8: Exported JSON must contain detected categories");
            assertTrue(jsonContent.contains("appliedChanges"), "Feature 8: Exported JSON must contain repair changes");
        } finally {
            Files.deleteIfExists(tempExport);
        }

        // Test JDBC database persistence
        java.util.concurrent.CountDownLatch dbLatch = new java.util.concurrent.CountDownLatch(1);
        SwingWorker<String, Void> dbWorker = dashboard.saveScanToDatabase(dbLatch::countDown);
        assertNotNull(dbWorker, "Feature 8: saveScanToDatabase should return SwingWorker");
        assertTrue(dbLatch.await(30, TimeUnit.SECONDS), "Database save worker must complete within 30s");
        String sessionId = dbWorker.get();
        assertNotNull(sessionId, "Feature 8: Generated session ID must be non-null");

        // Verify data loaded back from JDBC matches persisted state
        ScanSessionDAO sessionDAO = new ScanSessionDAO();
        Optional<BugReport> loadedReportOpt = sessionDAO.loadBugReport(sessionId);
        assertTrue(loadedReportOpt.isPresent(), "Feature 8: Saved report must be queryable via JDBC");
        BugReport loadedReport = loadedReportOpt.get();
        assertEquals(report.getTotalIssues(), loadedReport.getTotalIssues(),
                "Feature 8: Loaded report issue count must match");
        assertEquals(3, loadedReport.getAppliedChanges().size(),
                "Feature 8: Loaded report must have all 3 persisted repair changes");

        // Backup cleanup handled automatically by JUnit @TempDir
    }

    @Test
    @DisplayName("Auto-Repair on unsupported NULL_POINTER-only project reports NO REPAIRS (not PASSED) and persists to DB")
    void testUnsupportedIssuesReportNoRepairsAndPersist(@org.junit.jupiter.api.io.TempDir Path tmpDir) throws Exception {
        Path javaFile = tmpDir.resolve("BuggyNpe.java");
        String source = """
                public class BuggyNpe {
                    public String crash() {
                        return null.toString();
                    }
                }
                """;
        Files.writeString(javaFile, source);

        MainDashboard dashboard = new MainDashboard();
        dashboard.setSuppressDialogsForTesting(true);
        dashboard.loadProject(tmpDir);

        java.util.concurrent.CountDownLatch scanLatch = new java.util.concurrent.CountDownLatch(1);
        dashboard.runScan(scanLatch::countDown);
        assertTrue(scanLatch.await(30, TimeUnit.SECONDS));

        java.util.concurrent.CountDownLatch repairLatch = new java.util.concurrent.CountDownLatch(1);
        SwingWorker<MainDashboard.RepairAndVerifyResult, Void> worker = dashboard.runRepair(repairLatch::countDown);
        assertTrue(repairLatch.await(30, TimeUnit.SECONDS));
        MainDashboard.RepairAndVerifyResult res = worker.get();

        try {
            assertEquals(0, res.repairResult().applied());
            assertEquals(1, res.repairResult().skipped());
            assertEquals("0", dashboard.getRepairsFailedText(), "Skipped issues must NOT be counted as failed");
            assertEquals("1", dashboard.getRepairsSkippedText(), "Skipped card must show 1");
            assertEquals("NO REPAIRS", dashboard.getVerificationResultText(),
                    "Must NOT falsely display PASSED when 0 repairs were applied");
            assertTrue(dashboard.getStatusText().contains("No repairable issues applied"),
                    "Status must clearly explain no repairable issues were applied: " + dashboard.getStatusText());
            assertTrue(dashboard.getSuggestedFixText().contains("Root Cause:")
                            && dashboard.getSuggestedFixText().contains("(no automatic modification)")
                            && dashboard.getSuggestedFixText().contains("Repair Explanation:"),
                    "Detail pane must explain why issue was skipped. Got:\n" + dashboard.getSuggestedFixText());
            assertNotNull(dashboard.getCurrentSessionId(),
                    "Must automatically persist scan and skipped attempts even without clicking Save to DB");

            com.autodebug.database.VerificationDAO vDao = new com.autodebug.database.VerificationDAO();
            var records = vDao.findIssueVerificationsBySessionId(dashboard.getCurrentSessionId());
            assertEquals(res.repairResult().attempted(), records.size());
            assertTrue(records.stream().allMatch(r -> "SKIPPED".equals(r.repairStatus())));
            assertEquals(source, Files.readString(javaFile), "Original file must remain untouched");
        } finally {
            com.autodebug.repair.DefaultRepairEngine.deleteRecursivelyQuietly(res.isolatedRoot());
        }
    }
}
