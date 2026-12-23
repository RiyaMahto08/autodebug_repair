package com.autodebug.repair;

import com.autodebug.database.DatabaseManager;
import com.autodebug.database.RepairDAO;
import com.autodebug.database.ScanSessionDAO;
import com.autodebug.database.VerificationDAO;
import com.autodebug.model.BugIssue;
import com.autodebug.model.BugReport;
import com.autodebug.model.RepairVerificationResult;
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

@DisplayName("6-Defect Functional Test (Defect vs Code Quality + Isolated Repair + DB)")
class AllDefectsFunctionalTest {

    @Test
    @DisplayName("Detects all 6 categories, classifies DEFECT vs CODE_QUALITY, repairs defects context-awarely, skips magic numbers, verifies & persists")
    void testsAllSixDefectTypesEndToEnd(@TempDir Path tempParent) throws Exception {
        String dbUrl = "jdbc:h2:mem:six_defects_" + UUID.randomUUID().toString().replace('-', '_')
                + ";MODE=MySQL;DATABASE_TO_UPPER=false;DB_CLOSE_DELAY=-1";
        DatabaseManager dbManager = new DatabaseManager(dbUrl, "sa", "");
        ScanSessionDAO sessionDAO = new ScanSessionDAO(dbManager);
        RepairDAO repairDAO = new RepairDAO(dbManager);
        VerificationDAO verificationDAO = new VerificationDAO(dbManager);

        Path projectRoot = tempParent.resolve("six-defects-app");
        Path mainDir = projectRoot.resolve("src/main/java/com/six");
        Path testDir = projectRoot.resolve("src/test/java/com/six");
        Files.createDirectories(mainDir);
        Files.createDirectories(testDir);

        Files.writeString(projectRoot.resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.six</groupId>
                  <artifactId>six-defects-app</artifactId>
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

        String origSource = """
                package com.six;
                import java.io.FileInputStream;
                import java.io.IOException;
                public class SixDefects {
                    // 1. String comparison using ==
                    public boolean isAdmin(String role) {
                        return role == "ADMIN";
                    }
                    // 2. Empty catch block
                    public int parseSafe(String s) {
                        try {
                            return Integer.parseInt(s);
                        } catch (Exception e) {
                        }
                        return -1;
                    }
                    // 3. Resource leak
                    public int readFirst(String path) throws IOException {
                        FileInputStream fis = new FileInputStream(path);
                        return fis.read();
                    }
                    // 4. Magic number (CODE_QUALITY)
                    public int timeout() {
                        return 80;
                    }
                    // 5. Array index out of bounds (DEFECT - no speculative auto-repair)
                    public int badArray() {
                        int[] nums = new int[3];
                        return nums[3];
                    }
                    // 6. Division by zero (DEFECT - no speculative auto-repair)
                    public int divideByZero(int x) {
                        return x / 0;
                    }
                }
                """;
        Files.writeString(mainDir.resolve("SixDefects.java"), origSource);
        Files.writeString(testDir.resolve("SixDefectsTest.java"), """
                package com.six;
                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;
                class SixDefectsTest {
                    @Test void supportedFixesBehaveCorrectly() {
                        SixDefects sd = new SixDefects();
                        assertTrue(sd.isAdmin(new String("ADMIN")));
                        assertEquals(-1, sd.parseSafe("bad"));
                        assertEquals(80, sd.timeout());
                    }
                }
                """);

        // 1. Scan & verify DEFECT vs CODE_QUALITY classification
        BugReport report = new BasicProjectScanner().scan(projectRoot, null);
        assertTrue(report.countDefects() >= 5, "Must detect String, Catch, ResourceLeak, ArrayOOB, DivByZero as DEFECT");
        assertTrue(report.countCodeQuality() >= 1, "Must classify MagicNumber as CODE_QUALITY");
        assertTrue(report.getIssues().stream().anyMatch(i -> i.getDescription().contains("Division by zero")));
        assertTrue(report.getIssues().stream().anyMatch(i -> i.getDescription().contains("Array index out of bounds")));

        // 2. Verify all 6 context-aware defect repair strategies are registered (NO automatic MagicNumberRepairStrategy)
        DefaultRepairEngine engine = new DefaultRepairEngine();
        List<String> stratNames = engine.getStrategies().stream().map(s -> s.getName()).toList();
        assertEquals(List.of(
                "NullPointerRepairStrategy",
                "ArrayIndexOutOfBoundsRepairStrategy",
                "DivisionByZeroRepairStrategy",
                "StringComparisonRepairStrategy",
                "EmptyCatchRepairStrategy",
                "ResourceLeakRepairStrategy"
        ), stratNames);

        // 3. Auto-Repair into separate isolated sibling folder
        RepairEngine.RepairResult repairResult = engine.repair(report, null);
        Path repairedRoot = report.getRepairedRoot();
        try {
            assertNotNull(repairedRoot);
            assertNotEquals(projectRoot.toAbsolutePath().normalize(), repairedRoot.toAbsolutePath().normalize());
            assertTrue(repairedRoot.getFileName().toString().startsWith("six-defects-app-autodebug-repaired-"));
            assertTrue(repairResult.applied() >= 3, "Must apply supported defect repairs: " + repairResult.summary());
            assertTrue(repairResult.skipped() >= 1, "Must safely skip STYLE magic number: " + repairResult.summary());

            // 4. Original file MUST remain completely untouched
            assertEquals(origSource, Files.readString(mainDir.resolve("SixDefects.java")));

            // 5. Repaired file MUST contain context-aware AST fixes & NOT extract magic numbers
            String repairedSource = Files.readString(repairedRoot.resolve("src/main/java/com/six/SixDefects.java"));
            assertTrue(repairedSource.contains("\"ADMIN\".equals(role)"), "String comparison fixed");
            assertTrue(repairedSource.contains("e.printStackTrace();"), "Empty catch fixed");
            assertTrue(repairedSource.contains("try (FileInputStream fis = new FileInputStream(path))"), "Resource leak fixed");
            assertFalse(repairedSource.contains("AUTO_DEBUG_MAGIC_NUMBER_80"), "Magic number must NOT be auto-extracted");
            assertTrue(repairedSource.contains("x / 0"), "Return-statement division cannot be wrapped without inventing return value — must skip safely");

            // 6. Verify against repaired folder
            VerificationEngine.VerificationResult verResult = new DefaultVerificationEngine().verify(report);
            assertTrue(verResult.compilationPassed(), "Repaired project must compile: " + verResult.details());
            assertTrue(verResult.testsPassed(), "Repaired project tests must pass: " + verResult.details());
            assertTrue(verResult.verifiedCount() >= 3);

            // 7. Persist & reload from database
            String sessionId = sessionDAO.saveBugReport(report);
            sessionDAO.saveVerificationState(sessionId, report, verResult, verificationDAO);
            List<RepairDAO.RepairRecord> storedRepairs = repairDAO.findBySessionId(sessionId);
            assertEquals(repairResult.applied(), storedRepairs.size());
            List<RepairVerificationResult> storedVer = verificationDAO.findIssueVerificationsBySessionId(sessionId);
            assertEquals(report.getTotalIssues(), storedVer.size());
            assertTrue(storedVer.stream().anyMatch(v -> "SKIPPED".equals(v.repairStatus())));
            assertTrue(storedVer.stream().anyMatch(v -> v.status() == com.autodebug.model.VerificationStatus.VERIFIED));
        } finally {
            DefaultRepairEngine.deleteRecursivelyQuietly(repairedRoot);
        }
    }
}
