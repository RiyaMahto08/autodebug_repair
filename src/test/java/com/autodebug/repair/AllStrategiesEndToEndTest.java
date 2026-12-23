package com.autodebug.repair;

import com.autodebug.database.DatabaseManager;
import com.autodebug.database.RepairDAO;
import com.autodebug.database.ScanSessionDAO;
import com.autodebug.database.VerificationDAO;
import com.autodebug.model.BugIssue;
import com.autodebug.model.BugReport;
import com.autodebug.model.RepairVerificationResult;
import com.autodebug.model.VerificationStatus;
import com.autodebug.scanner.BasicProjectScanner;
import com.autodebug.verifier.DefaultVerificationEngine;
import com.autodebug.verifier.VerificationEngine;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("All Defect + Optional Style Strategies End-to-End Test")
class AllStrategiesEndToEndTest {

    @Test
    @DisplayName("Default engine repairs defect strategies; explicit MagicNumberRepairStrategy refactors STYLE constants separately")
    void repairsAllFourStrategiesEndToEnd(@TempDir Path tempParent) throws Exception {
        String dbUrl = "jdbc:h2:mem:all_strat_" + UUID.randomUUID().toString().replace('-', '_')
                + ";MODE=MySQL;DATABASE_TO_UPPER=false;DB_CLOSE_DELAY=-1";
        DatabaseManager dbManager = new DatabaseManager(dbUrl, "sa", "");
        ScanSessionDAO sessionDAO = new ScanSessionDAO(dbManager);
        RepairDAO repairDAO = new RepairDAO(dbManager);
        VerificationDAO verificationDAO = new VerificationDAO(dbManager);

        Path projectRoot = tempParent.resolve("sample-app");
        Path mainDir = projectRoot.resolve("src/main/java/com/sample");
        Path testDir = projectRoot.resolve("src/test/java/com/sample");
        Files.createDirectories(mainDir);
        Files.createDirectories(testDir);

        Files.writeString(projectRoot.resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.sample</groupId>
                  <artifactId>sample-app</artifactId>
                  <version>1.0.0</version>
                  <properties>
                    <maven.compiler.source>17</maven.compiler.source>
                    <maven.compiler.target>17</maven.compiler.target>
                  </properties>
                  <dependencies>
                    <dependency>
                      <groupId>org.junit.jupiter</groupId>
                      <artifactId>junit-jupiter</artifactId>
                      <version>5.10.3</version>
                      <scope>test</scope>
                    </dependency>
                  </dependencies>
                  <build>
                    <plugins>
                      <plugin>
                        <groupId>org.apache.maven.plugins</groupId>
                        <artifactId>maven-surefire-plugin</artifactId>
                        <version>3.3.1</version>
                      </plugin>
                    </plugins>
                  </build>
                </project>
                """);

        String authOrig = """
                package com.sample;
                public class AuthHelper {
                    public boolean isAdmin(String role) {
                        return role == "ADMIN";
                    }
                }
                """;
        String catchOrig = """
                package com.sample;
                public class SafeParser {
                    public int parse(String s) {
                        try {
                            return Integer.parseInt(s);
                        } catch (Exception e) {
                        }
                        return -1;
                    }
                }
                """;
        String leakOrig = """
                package com.sample;
                import java.io.FileInputStream;
                import java.io.IOException;
                public class ByteReader {
                    public int readFirst(String path) throws IOException {
                        FileInputStream fis = new FileInputStream(path);
                        return fis.read();
                    }
                }
                """;
        String magicOrig = """
                package com.sample;
                public class TimeoutConfig {
                    public int getSessionTimeout() {
                        return 80;
                    }
                    public long getRetryWindow() {
                        return 90000L;
                    }
                    public int getSum() {
                        return 25 + 35;
                    }
                }
                """;

        Files.writeString(mainDir.resolve("AuthHelper.java"), authOrig);
        Files.writeString(mainDir.resolve("SafeParser.java"), catchOrig);
        Files.writeString(mainDir.resolve("ByteReader.java"), leakOrig);
        Files.writeString(mainDir.resolve("TimeoutConfig.java"), magicOrig);

        Files.writeString(testDir.resolve("AllStrategiesSampleTest.java"), """
                package com.sample;
                import org.junit.jupiter.api.Test;
                import java.nio.file.Files;
                import java.nio.file.Path;
                import static org.junit.jupiter.api.Assertions.*;
                class AllStrategiesSampleTest {
                    @Test void authUsesEquals() {
                        assertTrue(new AuthHelper().isAdmin(new String("ADMIN")));
                        assertFalse(new AuthHelper().isAdmin("USER"));
                    }
                    @Test void parserHandlesBadInput() {
                        assertEquals(42, new SafeParser().parse("42"));
                        assertEquals(-1, new SafeParser().parse("nope"));
                    }
                    @Test void readerReadsFirstByte() throws Exception {
                        Path f = Files.createTempFile("byte-", ".bin");
                        try {
                            Files.write(f, new byte[]{65});
                            assertEquals(65, new ByteReader().readFirst(f.toString()));
                        } finally {
                            Files.deleteIfExists(f);
                        }
                    }
                    @Test void timeoutValuesPreserved() {
                        TimeoutConfig cfg = new TimeoutConfig();
                        assertEquals(80, cfg.getSessionTimeout());
                        assertEquals(90000L, cfg.getRetryWindow());
                        assertEquals(60, cfg.getSum());
                    }
                }
                """);

        // 1. Scan
        BasicProjectScanner scanner = new BasicProjectScanner();
        BugReport report = scanner.scan(projectRoot, null);
        assertTrue(report.getTotalIssues() >= 6,
                "Expected at least 6 issues (1 String + 1 Catch + 1 ResourceLeak + 4 MagicNumbers), got " + report.getTotalIssues());

        // 2. Auto-Repair into permanent sibling directory (explicitly include MagicNumberRepairStrategy for opt-in style refactoring)
        DefaultRepairEngine repairEngine = new DefaultRepairEngine(List.of(
                new com.autodebug.repair.strategy.StringComparisonRepairStrategy(),
                new com.autodebug.repair.strategy.EmptyCatchRepairStrategy(),
                new com.autodebug.repair.strategy.ResourceLeakRepairStrategy(),
                new com.autodebug.repair.strategy.MagicNumberRepairStrategy()
        ));
        RepairEngine.RepairResult repairResult = repairEngine.repair(report, null);
        Path repairedRoot = report.getRepairedRoot();
        try {
            assertNotNull(repairedRoot, "Permanent repaired folder must be created");
            assertEquals(tempParent.toAbsolutePath().normalize(),
                    repairedRoot.toAbsolutePath().normalize().getParent(),
                    "Repaired folder must be created as a sibling of the original project");
            assertTrue(repairedRoot.getFileName().toString().startsWith("sample-app-autodebug-repaired-"),
                    "Repaired folder name must match '<name>-autodebug-repaired-<timestamp>': " + repairedRoot);

            assertTrue(repairResult.applied() >= 6,
                    "Expected all safely transformable issues to be applied. Summary: " + repairResult.summary());
            assertEquals(0, repairResult.repairFailed(), "No repair should fail: " + repairResult.summary());

            // 3. Confirm original files were NEVER modified
            assertEquals(authOrig, Files.readString(mainDir.resolve("AuthHelper.java")));
            assertEquals(catchOrig, Files.readString(mainDir.resolve("SafeParser.java")));
            assertEquals(leakOrig, Files.readString(mainDir.resolve("ByteReader.java")));
            assertEquals(magicOrig, Files.readString(mainDir.resolve("TimeoutConfig.java")));

            // 4. Confirm ACTUAL repaired files on disk changed with expected AST fixes
            String repAuth = Files.readString(repairedRoot.resolve("src/main/java/com/sample/AuthHelper.java"));
            String repCatch = Files.readString(repairedRoot.resolve("src/main/java/com/sample/SafeParser.java"));
            String repLeak = Files.readString(repairedRoot.resolve("src/main/java/com/sample/ByteReader.java"));
            String repMagic = Files.readString(repairedRoot.resolve("src/main/java/com/sample/TimeoutConfig.java"));

            assertTrue(repAuth.contains("\"ADMIN\".equals(role)"), "AuthHelper not repaired:\n" + repAuth);
            assertTrue(repCatch.contains("e.printStackTrace();"), "SafeParser not repaired:\n" + repCatch);
            assertTrue(repLeak.contains("try (FileInputStream fis = new FileInputStream(path))"),
                    "ByteReader not repaired:\n" + repLeak);
            assertTrue(repMagic.contains("private static final int AUTO_DEBUG_MAGIC_NUMBER_80 = 80;"),
                    "TimeoutConfig missing 80 constant:\n" + repMagic);
            assertTrue(repMagic.contains("return AUTO_DEBUG_MAGIC_NUMBER_80;"),
                    "TimeoutConfig did not replace 80:\n" + repMagic);
            assertTrue(repMagic.contains("private static final long AUTO_DEBUG_MAGIC_NUMBER_90000L = 90000L;"),
                    "TimeoutConfig missing 90000L constant:\n" + repMagic);
            assertTrue(repMagic.contains("AUTO_DEBUG_MAGIC_NUMBER_25") && repMagic.contains("AUTO_DEBUG_MAGIC_NUMBER_35"),
                    "TimeoutConfig did not replace both same-line magic numbers:\n" + repMagic);

            // 5. Verify (file existence + diff vs original + JavaParser syntax + mvn compile & test)
            DefaultVerificationEngine verifier = new DefaultVerificationEngine();
            VerificationEngine.VerificationResult verResult = verifier.verify(report);
            assertTrue(verResult.compilationPassed(), "Repaired project must compile: " + verResult.details());
            assertTrue(verResult.testsPassed(), "Repaired project tests must pass: " + verResult.details());
            assertTrue(verResult.isFullyVerified(), "Must be fully verified: " + verResult.details());
            assertEquals(repairResult.applied(), verResult.verifiedCount(),
                    "All applied repairs must be individually VERIFIED: " + verResult.details());

            // 6. Persist into database and reload
            String sessionId = sessionDAO.saveBugReport(report);
            sessionDAO.saveVerificationState(sessionId, report, verResult, verificationDAO);

            BugReport reloaded = sessionDAO.loadBugReport(sessionId).orElseThrow();
            assertEquals(repairedRoot, reloaded.getRepairedRoot());
            List<RepairDAO.RepairRecord> storedRepairs = repairDAO.findBySessionId(sessionId);
            assertEquals(repairResult.applied(), storedRepairs.size());
            assertTrue(storedRepairs.stream().anyMatch(r -> "StringComparisonRepairStrategy".equals(r.strategy())));
            assertTrue(storedRepairs.stream().anyMatch(r -> "EmptyCatchRepairStrategy".equals(r.strategy())));
            assertTrue(storedRepairs.stream().anyMatch(r -> "ResourceLeakRepairStrategy".equals(r.strategy())));
            assertTrue(storedRepairs.stream().anyMatch(r -> "MagicNumberRepairStrategy".equals(r.strategy())));

            List<RepairVerificationResult> storedVer = verificationDAO.findIssueVerificationsBySessionId(sessionId);
            assertEquals(report.getTotalIssues(), storedVer.size());
            assertTrue(storedVer.stream()
                    .filter(r -> "APPLIED".equals(r.repairStatus()))
                    .allMatch(r -> r.status() == VerificationStatus.VERIFIED));

            // 7. Second run creates a NEW timestamped folder without overwriting the first
            BugReport secondReport = scanner.scan(projectRoot, null);
            repairEngine.repair(secondReport, null);
            Path repairedRoot2 = secondReport.getRepairedRoot();
            try {
                assertNotNull(repairedRoot2);
                assertNotEquals(repairedRoot, repairedRoot2,
                        "Re-running repair must never overwrite previous repaired folder");
                assertTrue(Files.isDirectory(repairedRoot) && Files.isDirectory(repairedRoot2));
            } finally {
                DefaultRepairEngine.deleteRecursivelyQuietly(repairedRoot2);
            }
        } finally {
            DefaultRepairEngine.deleteRecursivelyQuietly(repairedRoot);
        }
    }
}
