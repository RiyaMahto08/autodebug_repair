package com.autodebug.repair;

import com.autodebug.model.BugIssue;
import com.autodebug.model.BugReport;
import com.autodebug.scanner.BasicProjectScanner;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Comparator;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("DefaultRepairEngine tests")
class DefaultRepairEngineTest {

    private final DefaultRepairEngine repairEngine = new DefaultRepairEngine();
    private final BasicProjectScanner scanner = new BasicProjectScanner();

    @Test
    @DisplayName("Repairs string comparison on isolated copy while leaving original file untouched")
    void repairsStringComparisonSafely(@TempDir Path projectDir) throws Exception {
        String originalContent = """
                package demo;
                public class Demo {
                    public boolean check(String val) {
                        return val == "approved";
                    }
                }
                """;
        Path javaFile = projectDir.resolve("demo/Demo.java");
        Files.createDirectories(javaFile.getParent());
        Files.writeString(javaFile, originalContent);

        BugReport report = scanner.scan(projectDir, null);
        assertEquals(1, report.getTotalIssues());
        BugIssue issue = report.getIssues().get(0);
        assertEquals(BugIssue.Category.LOGIC_ERROR, issue.getCategory());

        RepairEngine.RepairResult result = repairEngine.repair(report, null);

        assertEquals(1, result.attempted());
        assertEquals(1, result.succeeded());
        assertEquals(0, result.failed());
        assertTrue(issue.isRepaired());

        // 1. Verify original file is completely UNTOUCHED
        String currentOriginal = Files.readString(javaFile);
        assertEquals(originalContent, currentOriginal, "Original source file must be protected and untouched");

        // 2. Verify isolated copy contains the fix
        Path isolatedRoot = report.getRepairedRoot();
        assertNotNull(isolatedRoot, "Isolated working directory must be created");
        assertNotEquals(projectDir, isolatedRoot);

        Path repairedFile = isolatedRoot.resolve("demo/Demo.java");
        assertTrue(Files.exists(repairedFile));
        String repairedContent = Files.readString(repairedFile);
        assertTrue(repairedContent.contains("\"approved\".equals(val)"),
                "Repaired file should contain null-safe .equals() comparison. Content was:\n" + repairedContent);

        // 3. Verify applied changes recorded
        assertEquals(1, report.getAppliedChanges().size());
        assertEquals(issue.getId(), report.getAppliedChanges().get(0).issueId());
    }

    @Test
    @DisplayName("Repairs empty catch block with printStackTrace() on isolated copy")
    void repairsEmptyCatchSafely(@TempDir Path projectDir) throws Exception {
        String originalContent = """
                package demo;
                public class CatchDemo {
                    public void process() {
                        try {
                            int x = Integer.parseInt("invalid");
                        } catch (NumberFormatException ex) {
                        }
                    }
                }
                """;
        Path javaFile = projectDir.resolve("demo/CatchDemo.java");
        Files.createDirectories(javaFile.getParent());
        Files.writeString(javaFile, originalContent);

        BugReport report = scanner.scan(projectDir, null);
        assertTrue(report.getIssues().stream().anyMatch(i -> i.getCategory() == BugIssue.Category.UNHANDLED_EXCEPTION));

        RepairEngine.RepairResult result = repairEngine.repair(report, null);

        assertTrue(result.succeeded() >= 1);

        // Original file must remain untouched
        assertEquals(originalContent, Files.readString(javaFile));

        // Isolated copy must have ex.printStackTrace()
        Path repairedFile = report.getRepairedRoot().resolve("demo/CatchDemo.java");
        assertTrue(Files.exists(repairedFile));
        String repairedContent = Files.readString(repairedFile);
        assertTrue(repairedContent.contains("ex.printStackTrace();"),
                "Catch block should contain stack trace printing. Content was:\n" + repairedContent);
    }

    @Test
    @DisplayName("Skips uncertain or speculative issues without modifying code")
    void skipsUncertainIssues(@TempDir Path projectDir) throws Exception {
        String originalContent = """
                package demo;
                public class MagicDemo {
                    public int getTimeout() {
                        return 86400; // style issue
                    }
                }
                """;
        Path javaFile = projectDir.resolve("demo/MagicDemo.java");
        Files.createDirectories(javaFile.getParent());
        Files.writeString(javaFile, originalContent);

        BugReport report = scanner.scan(projectDir, null);
        assertEquals(1, report.getTotalIssues());
        assertEquals(BugIssue.Category.STYLE, report.getIssues().get(0).getCategory());

        RepairEngine.RepairResult result = repairEngine.repair(report, null);

        assertEquals(1, result.attempted());
        assertEquals(0, result.succeeded());
        assertEquals(1, result.failed());
        assertFalse(report.getIssues().get(0).isRepaired(), "Uncertain issues must not be marked repaired");
        assertEquals(0, report.getAppliedChanges().size());
    }

    @Test
    @DisplayName("Excludes data/, runtime/generated dirs, and H2 database files while preserving project sources")
    void excludesRuntimeDirsAndH2Files(@TempDir Path projectDir) throws Exception {
        // Essential project files that MUST be preserved
        Path pomFile = projectDir.resolve("pom.xml");
        Path javaFile = projectDir.resolve("src/main/java/demo/App.java");
        Path configFile = projectDir.resolve("src/main/resources/application.properties");
        Files.createDirectories(javaFile.getParent());
        Files.createDirectories(configFile.getParent());
        Files.writeString(pomFile, "<project/>");
        Files.writeString(javaFile, "package demo; public class App { public boolean ok(String s) { return s == \"ok\"; } }");
        Files.writeString(configFile, "app.name=demo");

        // Excluded directories and H2 DB files
        Path[] excludedPaths = {
                projectDir.resolve("data/autodebug.mv.db"),
                projectDir.resolve("data/autodebug.trace.db"),
                projectDir.resolve("data/autodebug.lock.db"),
                projectDir.resolve("config/local.mv.db"),
                projectDir.resolve("config/local.trace.db"),
                projectDir.resolve("config/local.lock.db"),
                projectDir.resolve("target/App.class"),
                projectDir.resolve(".git/HEAD"),
                projectDir.resolve("build/output.txt"),
                projectDir.resolve("out/compiled.class")
        };
        for (Path p : excludedPaths) {
            Files.createDirectories(p.getParent());
            Files.writeString(p, "dummy");
        }

        BugReport report = scanner.scan(projectDir, null);
        // Remove pom.xml compilation issue check interference by asserting isolated copy directly
        RepairEngine.RepairResult result = repairEngine.repair(report, null);
        Path isolatedRoot = report.getRepairedRoot();
        try {
            assertNotNull(isolatedRoot, "Isolated working copy must be created");
            assertTrue(result.succeeded() >= 1, "String comparison repair should succeed");

            // Preserved files
            assertTrue(Files.isRegularFile(isolatedRoot.resolve("pom.xml")));
            assertTrue(Files.isRegularFile(isolatedRoot.resolve("src/main/java/demo/App.java")));
            assertTrue(Files.isRegularFile(isolatedRoot.resolve("src/main/resources/application.properties")));

            // Excluded directories and database files
            assertFalse(Files.exists(isolatedRoot.resolve("data")));
            assertFalse(Files.exists(isolatedRoot.resolve("target")));
            assertFalse(Files.exists(isolatedRoot.resolve(".git")));
            assertFalse(Files.exists(isolatedRoot.resolve("build")));
            assertFalse(Files.exists(isolatedRoot.resolve("out")));
            assertFalse(Files.exists(isolatedRoot.resolve("config/local.mv.db")));
            assertFalse(Files.exists(isolatedRoot.resolve("config/local.trace.db")));
            assertFalse(Files.exists(isolatedRoot.resolve("config/local.lock.db")));
        } finally {
            deleteTempDir(isolatedRoot);
        }
    }

    @Test
    @DisplayName("Locked H2 database file cannot prevent isolated copying")
    void lockedDatabaseFileDoesNotBreakCopy(@TempDir Path projectDir) throws Exception {
        Path javaFile = projectDir.resolve("demo/LockedDemo.java");
        Files.createDirectories(javaFile.getParent());
        Files.writeString(javaFile, """
                package demo;
                public class LockedDemo {
                    public boolean isReady(String s) {
                        return s == "ready";
                    }
                }
                """);

        Path dataDb = projectDir.resolve("data/autodebug.mv.db");
        Path rootDb = projectDir.resolve("local.mv.db");
        Files.createDirectories(dataDb.getParent());
        Files.writeString(dataDb, "locked-content");
        Files.writeString(rootDb, "locked-content-root");

        try (FileChannel ch1 = FileChannel.open(dataDb, StandardOpenOption.READ, StandardOpenOption.WRITE);
             FileLock lock1 = ch1.lock();
             FileChannel ch2 = FileChannel.open(rootDb, StandardOpenOption.READ, StandardOpenOption.WRITE);
             FileLock lock2 = ch2.lock()) {

            BugReport report = scanner.scan(projectDir, null);
            RepairEngine.RepairResult result = repairEngine.repair(report, null);
            Path isolatedRoot = report.getRepairedRoot();
            try {
                assertNotNull(isolatedRoot, "Isolated copy must succeed despite locked H2 database files");
                assertEquals(1, result.succeeded());
                assertFalse(Files.exists(isolatedRoot.resolve("data/autodebug.mv.db")));
                assertFalse(Files.exists(isolatedRoot.resolve("local.mv.db")));
            } finally {
                deleteTempDir(isolatedRoot);
            }
        }
    }

    @Test
    @DisplayName("Parses and repairs Java 17 record, text block, pattern instanceof, and switch expression files")
    void repairsJava17SyntaxFiles(@TempDir Path projectDir) throws Exception {
        String originalContent = """
                package demo;
                public class ModernJava {
                    public record Item(String name) {}

                    public String format(Object obj, String code) {
                        String label = switch (code) {
                            case "A", "B" -> \"\"\"
                                    Alpha
                                    \"\"\";
                            default -> "Other";
                        };
                        if (obj instanceof String s) {
                            try {
                                return label + s;
                            } catch (RuntimeException ex) {
                            }
                        }
                        return label;
                    }
                }
                """;
        Path javaFile = projectDir.resolve("demo/ModernJava.java");
        Files.createDirectories(javaFile.getParent());
        Files.writeString(javaFile, originalContent);

        BugReport report = scanner.scan(projectDir, null);
        long parseErrors = report.getIssues().stream()
                .filter(i -> i.getCategory() == BugIssue.Category.OTHER)
                .count();
        assertEquals(0, parseErrors, "Java 17 syntax must parse with zero parse errors");

        RepairEngine.RepairResult result = repairEngine.repair(report, null);
        Path isolatedRoot = report.getRepairedRoot();
        try {
            assertNotNull(isolatedRoot);
            assertEquals(1, result.succeeded());
            String repaired = Files.readString(isolatedRoot.resolve("demo/ModernJava.java"));
            assertTrue(repaired.contains("ex.printStackTrace();"));
            assertEquals(originalContent, Files.readString(javaFile));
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

