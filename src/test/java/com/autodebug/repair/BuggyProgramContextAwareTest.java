package com.autodebug.repair;

import com.autodebug.database.DatabaseManager;
import com.autodebug.database.RepairDAO;
import com.autodebug.database.ScanSessionDAO;
import com.autodebug.database.VerificationDAO;
import com.autodebug.model.BugIssue;
import com.autodebug.model.BugReport;
import com.autodebug.model.VerificationStatus;
import com.autodebug.repair.ai.OpenAIRepairProvider;
import com.autodebug.repair.pipeline.RepairPlan;
import com.autodebug.scanner.BasicProjectScanner;
import com.autodebug.verifier.DefaultVerificationEngine;
import com.autodebug.verifier.VerificationEngine;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Context-Aware Intelligent Repair Pipeline Tests (All 6 Defect Categories)")
class BuggyProgramContextAwareTest {

    @Test
    @DisplayName("BuggyProgram.java: repairs NPE, ArrayOOB, and DivByZero context-awarely, ignores magic numbers, compiles and runs cleanly")
    void repairsBuggyProgramAndRunsSafely(@TempDir Path tempParent) throws Exception {
        String dbUrl = "jdbc:h2:mem:buggy_ctx_" + UUID.randomUUID().toString().replace('-', '_')
                + ";MODE=MySQL;DATABASE_TO_UPPER=false;DB_CLOSE_DELAY=-1";
        DatabaseManager dbManager = new DatabaseManager(dbUrl, "sa", "");
        ScanSessionDAO sessionDAO = new ScanSessionDAO(dbManager);
        RepairDAO repairDAO = new RepairDAO(dbManager);
        VerificationDAO verificationDAO = new VerificationDAO(dbManager);

        Path projectRoot = tempParent.resolve("testing-buggy");
        Files.createDirectories(projectRoot);

        String originalSource = """
                public class BuggyProgram {

                    public static void main(String[] args) {

                        // BUG 1: NullPointerException
                        String name = null;
                        System.out.println("Name length: " + name.length());

                        // BUG 2: ArrayIndexOutOfBoundsException
                        int[] marks = {80, 75, 90};
                        System.out.println("Fourth student's marks: " + marks[3]);

                        // BUG 3: Division by zero
                        int total = 100;
                        int students = 0;
                        int average = total / students;

                        System.out.println("Average marks: " + average);
                    }
                }
                """;
        Path origFile = projectRoot.resolve("BuggyProgram.java");
        Files.writeString(origFile, originalSource, StandardCharsets.UTF_8);

        // 1. Scan & assert magic numbers in array initializer / index are NOT flagged
        BugReport report = new BasicProjectScanner().scan(projectRoot, null);
        assertFalse(report.getIssues().stream()
                        .anyMatch(i -> i.getDescription().contains("'80'")
                                || i.getDescription().contains("'75'")
                                || i.getDescription().contains("'90'")
                                || i.getDescription().contains("'3'")),
                "Array initializer elements and array indices must NOT be flagged as magic numbers: "
                        + report.getIssues().stream().map(BugIssue::getDescription).toList());

        assertTrue(report.getIssues().stream().anyMatch(i -> i.getCategory() == BugIssue.Category.NULL_POINTER),
                "Must detect nullable variable dereference on 'name'");
        assertTrue(report.getIssues().stream().anyMatch(i -> i.getDescription().contains("Array index out of bounds")),
                "Must detect out-of-bounds access on 'marks[3]'");
        assertTrue(report.getIssues().stream().anyMatch(i -> i.getDescription().contains("Division by zero")),
                "Must detect division by zero on 'total / students'");

        // 2. Preview repair plans BEFORE modifying anything
        DefaultRepairEngine engine = new DefaultRepairEngine();
        List<RepairPlan> plans = engine.generateRepairPlans(report, false);
        assertFalse(plans.isEmpty());
        for (RepairPlan plan : plans) {
            assertFalse(plan.aiPowered(), "Rule-based mode must never pretend to be AI-powered");
            assertNotNull(plan.rootCause());
            assertFalse(plan.rootCause().isBlank(), "Every plan must provide a root cause");
            assertNotNull(plan.explanation());
            assertFalse(plan.explanation().isBlank(), "Every plan must provide an explanation");
        }
        assertEquals(originalSource, Files.readString(origFile), "Previewing plans must not modify source files");

        // 3. Apply repairs into isolated copy
        RepairEngine.RepairResult result = engine.repair(report, null);
        Path repairedRoot = report.getRepairedRoot();
        try {
            assertNotNull(repairedRoot);
            assertNotEquals(projectRoot, repairedRoot);
            assertTrue(result.applied() >= 3, "Expected all 3 runtime bugs repaired: " + result.summary());
            assertEquals(0, result.repairFailed(), "0 repairs should fail: " + result.summary());

            // Original MUST remain untouched
            assertEquals(originalSource, Files.readString(origFile));

            // Check repaired code quality & absence of AUTO_DEBUG_MAGIC_NUMBER constants
            String repaired = Files.readString(repairedRoot.resolve("BuggyProgram.java"));
            assertFalse(repaired.contains("AUTO_DEBUG_MAGIC_NUMBER"),
                    "Must NOT extract arbitrary magic number constants:\n" + repaired);
            assertTrue(repaired.contains("if (name != null)"),
                    "NPE must be fixed with a null guard:\n" + repaired);
            assertTrue(repaired.contains("index >= 0 && index < marks.length"),
                    "ArrayOOB must be fixed with a bounds check:\n" + repaired);
            assertTrue(repaired.contains("if (students != 0)"),
                    "Division by zero must be fixed with a divisor guard:\n" + repaired);
            assertTrue(repaired.contains("String name = null;"),
                    "Must NOT blindly replace null with empty string:\n" + repaired);
            assertTrue(repaired.contains("int[] marks = {80, 75, 90};")
                            || repaired.contains("int[] marks = { 80, 75, 90 };"),
                    "Must preserve original array contents:\n" + repaired);

            // 4. Compile AND EXECUTE repaired BuggyProgram.java using JDK 17
            Path classesDir = tempParent.resolve("buggy-classes");
            Files.createDirectories(classesDir);
            String javaHome = System.getProperty("java.home");
            Path javacExe = Path.of(javaHome, "bin", "javac.exe");
            if (!Files.exists(javacExe)) javacExe = Path.of(javaHome, "bin", "javac");
            Path javaExe = Path.of(javaHome, "bin", "java.exe");
            if (!Files.exists(javaExe)) javaExe = Path.of(javaHome, "bin", "java");

            Process compileProc = new ProcessBuilder(
                    javacExe.toString(),
                    "-d", classesDir.toString(),
                    repairedRoot.resolve("BuggyProgram.java").toString()
            ).redirectErrorStream(true).start();
            String compileOut = new String(compileProc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(0, compileProc.waitFor(), "Repaired BuggyProgram.java must compile cleanly:\n" + compileOut + "\nCode:\n" + repaired);

            Process runProc = new ProcessBuilder(
                    javaExe.toString(), "-cp", classesDir.toString(), "BuggyProgram"
            ).redirectErrorStream(true).start();
            String runOut = new String(runProc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(0, runProc.waitFor(), "Repaired BuggyProgram must run without crashing:\n" + runOut);
            assertTrue(runOut.contains("Name is not available."), "Expected graceful null message:\n" + runOut);
            assertTrue(runOut.contains("Invalid index 3"), "Expected graceful bounds message:\n" + runOut);
            assertTrue(runOut.contains("cannot be calculated"), "Expected graceful divisor message:\n" + runOut);

            // 5. Persist to DB and confirm stored records
            String sessionId = sessionDAO.saveBugReport(report);
            VerificationEngine.VerificationResult verResult = new DefaultVerificationEngine().verify(report);
            sessionDAO.saveVerificationState(sessionId, report, verResult, verificationDAO);

            List<RepairDAO.RepairRecord> stored = repairDAO.findBySessionId(sessionId);
            assertEquals(result.applied(), stored.size());
            assertTrue(stored.stream().anyMatch(r -> "NullPointerRepairStrategy".equals(r.strategy())));
            assertTrue(stored.stream().anyMatch(r -> "ArrayIndexOutOfBoundsRepairStrategy".equals(r.strategy())));
            assertTrue(stored.stream().anyMatch(r -> "DivisionByZeroRepairStrategy".equals(r.strategy())));
        } finally {
            DefaultRepairEngine.deleteRecursivelyQuietly(repairedRoot);
        }
    }

    @Test
    @DisplayName("All 6 defect strategies work together and respect user approval in applyRepairPlans()")
    void repairsAllSixCategoriesAndRespectsApproval(@TempDir Path tempParent) throws Exception {
        Path projectRoot = tempParent.resolve("all-six-ctx");
        Files.createDirectories(projectRoot);

        String source = """
                import java.io.FileInputStream;
                import java.io.IOException;
                public class AllSix {
                    public void demo(String role, String path) throws IOException {
                        // 1. NPE
                        String name = null;
                        System.out.println(name.length());
                        // 2. Array OOB
                        int[] marks = {80, 75, 90};
                        System.out.println(marks[3]);
                        // 3. Division by zero
                        int total = 100;
                        int students = 0;
                        int avg = total / students;
                        System.out.println(avg);
                        // 4. String comparison
                        if (role == "ADMIN") {
                            System.out.println("ok");
                        }
                        // 5. Empty catch
                        try {
                            Integer.parseInt("x");
                        } catch (NumberFormatException e) {
                        }
                        // 6. Resource leak
                        FileInputStream fis = new FileInputStream(path);
                        int first = fis.read();
                        System.out.println(first);
                    }
                }
                """;
        Files.writeString(projectRoot.resolve("AllSix.java"), source, StandardCharsets.UTF_8);

        BugReport report = new BasicProjectScanner().scan(projectRoot, null);
        DefaultRepairEngine engine = new DefaultRepairEngine();
        assertEquals(List.of(
                "NullPointerRepairStrategy",
                "ArrayIndexOutOfBoundsRepairStrategy",
                "DivisionByZeroRepairStrategy",
                "StringComparisonRepairStrategy",
                "EmptyCatchRepairStrategy",
                "ResourceLeakRepairStrategy"
        ), engine.getStrategies().stream().map(s -> s.getName()).toList());

        // Test user rejecting one plan (e.g., EmptyCatchRepairStrategy)
        List<RepairPlan> plans = engine.generateRepairPlans(report, false).stream()
                .map(p -> "EmptyCatchRepairStrategy".equals(p.strategyName()) ? p.withApproved(false) : p)
                .toList();

        RepairEngine.RepairResult result = engine.applyRepairPlans(report, plans, false, null);
        Path repairedRoot = report.getRepairedRoot();
        try {
            assertTrue(result.applied() >= 5, "Should apply 5 approved defect strategies: " + result.summary());
            assertTrue(result.skipped() >= 1, "Rejected plan must be skipped: " + result.summary());
            String repaired = Files.readString(repairedRoot.resolve("AllSix.java"));
            assertTrue(repaired.contains("if (name != null)"));
            assertTrue(repaired.contains("index >= 0 && index < marks.length"));
            assertTrue(repaired.contains("if (students != 0)"));
            assertTrue(repaired.contains("\"ADMIN\".equals(role)"));
            assertTrue(repaired.contains("try (FileInputStream fis = new FileInputStream(path))"));
            assertFalse(repaired.contains("e.printStackTrace();"), "Rejected EmptyCatch plan must NOT be applied");
            assertFalse(repaired.contains("AUTO_DEBUG_MAGIC_NUMBER"));
            assertEquals(source, Files.readString(projectRoot.resolve("AllSix.java")));
        } finally {
            DefaultRepairEngine.deleteRecursivelyQuietly(repairedRoot);
        }
    }

    @Test
    @DisplayName("OpenAIRepairProvider reports unavailable honestly when no API key is configured")
    void openAiProviderIsHonestWhenUnconfigured() {
        OpenAIRepairProvider provider = new OpenAIRepairProvider("", null, null);
        assertFalse(provider.isAvailable());
        assertNotNull(provider.getUnavailableReason());
        assertTrue(provider.getUnavailableReason().contains("OPENAI_API_KEY"));
        assertTrue(provider.proposeRepair(null).isEmpty());
    }
}
