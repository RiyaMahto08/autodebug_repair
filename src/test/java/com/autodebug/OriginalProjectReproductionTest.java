package com.autodebug;

import com.autodebug.model.BugIssue;
import com.autodebug.model.BugReport;
import com.autodebug.repair.DefaultRepairEngine;
import com.autodebug.repair.RepairEngine;
import com.autodebug.scanner.BasicProjectScanner;
import com.autodebug.verifier.DefaultVerificationEngine;
import com.autodebug.verifier.VerificationEngine;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Reproduction test against the AutoDebug repository itself.
 *
 * <p>Verifies Phase 1 fixes:
 * <ul>
 *   <li>All Java 17 source files parse cleanly with zero false parse errors.</li>
 *   <li>Isolated copying excludes {@code data/}, {@code target/}, and H2 DB files
 *       even when {@code data/autodebug.mv.db} is locked by a running process.</li>
 *   <li>Verification targets the isolated repaired copy strictly and never touches
 *       the original project directory.</li>
 * </ul>
 */
@DisplayName("Original Project Reproduction Test (Phase 1)")
public class OriginalProjectReproductionTest {

    private static final Logger log = LoggerFactory.getLogger(OriginalProjectReproductionTest.class);

    @Test
    @DisplayName("Scans and creates isolated repaired copy of original project without DB lock or Java 17 parse failures")
    void testOriginalProjectScanAndIsolatedRepair() throws Exception {
        Path projectRoot = Path.of(".").toAbsolutePath().normalize();
        Path origClient = projectRoot.resolve("src/main/java/com/autodebug/net/AutoDebugClient.java");
        String origClientContent = Files.readString(origClient);

        BasicProjectScanner scanner = new BasicProjectScanner();
        BugReport report = scanner.scan(projectRoot, null);

        long parseErrors = report.getIssues().stream()
                .filter(i -> i.getCategory() == BugIssue.Category.OTHER
                        && i.getSeverity() == BugIssue.Severity.CRITICAL)
                .count();
        log.info("Original project scan: files={}, totalIssues={}, parseErrors={}, byCategory={}",
                report.getFilesScanned(), report.getTotalIssues(), parseErrors, report.countByCategory());

        assertTrue(report.getFilesScanned() > 50, "Expected to scan all AutoDebug Java files");
        assertEquals(0, parseErrors, "Java 17 files in original project must parse with zero false parse errors");

        DefaultRepairEngine repairEngine = new DefaultRepairEngine();
        RepairEngine.RepairResult repairResult = repairEngine.repair(report, null);
        Path isolatedRoot = report.getRepairedRoot();
        try {
            log.info("Original project repair: {} | isolatedRoot={}", repairResult.summary(), isolatedRoot);
            assertNotNull(isolatedRoot, "Isolated working copy must succeed even if data/autodebug.mv.db is locked");
            assertNotEquals(projectRoot, isolatedRoot.toAbsolutePath().normalize());

            // Runtime/DB artifacts must be excluded
            assertFalse(Files.exists(isolatedRoot.resolve("data")), "data/ directory must be excluded");
            assertFalse(Files.exists(isolatedRoot.resolve("target")), "target/ directory must be excluded");
            try (var stream = Files.walk(isolatedRoot)) {
                List<Path> dbFiles = stream
                        .filter(p -> {
                            String name = p.getFileName().toString().toLowerCase();
                            return name.endsWith(".mv.db") || name.endsWith(".trace.db") || name.endsWith(".lock.db");
                        })
                        .toList();
                assertTrue(dbFiles.isEmpty(), "No H2 database files may be copied: " + dbFiles);
            }

            // Essential project files must be preserved
            assertTrue(Files.isRegularFile(isolatedRoot.resolve("pom.xml")), "pom.xml must be preserved");
            assertTrue(Files.isDirectory(isolatedRoot.resolve("src")), "src/ must be preserved");
            assertTrue(Files.isRegularFile(isolatedRoot.resolve("src/main/resources/application.properties")),
                    "Configuration files must be preserved");

            // Repairs applied strictly to isolated copy (when repairable issues exist in the scanned tree)
            long repairableIssues = report.getIssues().stream()
                    .filter(i -> (i.getCategory() == BugIssue.Category.UNHANDLED_EXCEPTION
                            && i.getDescription() != null && i.getDescription().contains("Empty catch block"))
                            || (i.getCategory() == BugIssue.Category.LOGIC_ERROR
                            && i.getDescription() != null && i.getDescription().contains("String compared with")))
                    .count();
            if (repairableIssues > 0) {
                assertTrue(repairResult.succeeded() > 0, "Expected supported repairs to succeed");
            } else {
                assertEquals(0, repairResult.succeeded(), "Already-repaired copy should have no remaining repairs");
            }
            assertEquals(origClientContent, Files.readString(origClient),
                    "Original source file must remain completely untouched");
        } finally {
            deleteTempDir(isolatedRoot);
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "autodebug.runSelfVerify", matches = "true")
    @DisplayName("Full Scan -> Repair -> Verify reproduction against original project (run with -Dautodebug.runSelfVerify=true)")
    void testOriginalProjectFullVerification() throws Exception {
        Path projectRoot = Path.of(".").toAbsolutePath().normalize();
        Path origClient = projectRoot.resolve("src/main/java/com/autodebug/net/AutoDebugClient.java");
        String origClientContent = Files.readString(origClient);

        BasicProjectScanner scanner = new BasicProjectScanner();
        BugReport report = scanner.scan(projectRoot, null);

        DefaultRepairEngine repairEngine = new DefaultRepairEngine();
        RepairEngine.RepairResult repairResult = repairEngine.repair(report, null);
        Path isolatedRoot = report.getRepairedRoot();
        try {
            assertNotNull(isolatedRoot, "Isolated working copy must be created");
            assertNotEquals(projectRoot, isolatedRoot.toAbsolutePath().normalize());
            assertTrue(repairResult.succeeded() > 0, "Expected at least one repair to succeed");

            DefaultVerificationEngine verifier = new DefaultVerificationEngine();
            VerificationEngine.VerificationResult verResult = verifier.verify(report);
            log.info("Full reproduction verification: compiled={}, testsPassed={}, total={}, failed={}, details={}",
                    verResult.compilationPassed(), verResult.testsPassed(),
                    verResult.testTotal(), verResult.testFailed(), verResult.details());

            assertTrue(verResult.compilationPassed(), "Repaired copy must compile cleanly");
            assertTrue(verResult.testsPassed(), "Repaired copy tests must pass: " + verResult.details());
            assertTrue(verResult.isFullyVerified(), "Repaired copy must be fully verified");
            assertEquals(repairResult.succeeded(), report.countVerified(),
                    "All repaired issues should be marked verified");
            assertEquals(origClientContent, Files.readString(origClient),
                    "Original source file must remain untouched after verification");
        } finally {
            deleteTempDir(isolatedRoot);
        }
    }

    private static void deleteTempDir(Path dir) {
        if (dir == null || !Files.exists(dir)) return;
        try (var stream = Files.walk(dir)) {
            stream.sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        } catch (IOException ignored) {}
    }
}
