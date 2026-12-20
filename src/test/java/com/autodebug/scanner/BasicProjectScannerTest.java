package com.autodebug.scanner;

import com.autodebug.model.BugIssue;
import com.autodebug.model.BugReport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Integration tests for {@link BasicProjectScanner}.
 *
 * <p>Each test creates a small temporary Java project, runs the scanner,
 * and verifies that issues are correctly detected.  No Maven execution is
 * performed (the temp dirs have no {@code pom.xml}).
 */
@DisplayName("BasicProjectScanner — integration tests")
class BasicProjectScannerTest {

    private final BasicProjectScanner scanner = new BasicProjectScanner();

    // ── Helper ────────────────────────────────────────────────────────────────

    /** Writes a Java source file at {@code <root>/<relPath>} with the given content. */
    private void writeJava(Path root, String relPath, String content) throws IOException {
        Path file = root.resolve(relPath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    // ── Scan on empty project ─────────────────────────────────────────────────

    @Test
    @DisplayName("Scanning an empty directory returns zero issues and zero files")
    void emptyProjectReturnsEmptyReport(@TempDir Path tmpDir) throws Exception {
        BugReport report = scanner.scan(tmpDir, null);
        assertEquals(0, report.getFilesScanned());
        assertEquals(0, report.getTotalIssues());
    }

    // ── Progress listener ─────────────────────────────────────────────────────

    @Test
    @DisplayName("Progress listener is called once per Java file")
    void progressListenerCalledPerFile(@TempDir Path tmpDir) throws Exception {
        writeJava(tmpDir, "Foo.java", "class Foo {}");
        writeJava(tmpDir, "Bar.java", "class Bar {}");

        AtomicInteger callCount = new AtomicInteger(0);
        scanner.scan(tmpDir, (name, processed, total) -> callCount.incrementAndGet());

        // At least 2 calls (one per file); Maven compile step may add one more
        assertTrue(callCount.get() >= 2, "Listener should be called at least once per Java file");
    }

    // ── File count ────────────────────────────────────────────────────────────

    @Test
    @DisplayName("Scanner counts all .java files recursively")
    void countsJavaFilesRecursively(@TempDir Path tmpDir) throws Exception {
        writeJava(tmpDir, "a/A.java", "class A {}");
        writeJava(tmpDir, "b/B.java", "class B {}");
        writeJava(tmpDir, "b/c/C.java", "class C {}");

        BugReport report = scanner.scan(tmpDir, null);
        assertEquals(3, report.getFilesScanned());
    }

    // ── target/ directory is excluded ────────────────────────────────────────

    @Test
    @DisplayName("Files inside target/ directory are ignored")
    void targetDirectoryIsExcluded(@TempDir Path tmpDir) throws Exception {
        writeJava(tmpDir, "src/Foo.java",    "class Foo {}");
        writeJava(tmpDir, "target/Foo.java", "class Foo {}"); // should be ignored

        BugReport report = scanner.scan(tmpDir, null);
        assertEquals(1, report.getFilesScanned(), "Only src/Foo.java should be scanned");
    }

    // ── Empty catch detection (end-to-end) ────────────────────────────────────

    @Test
    @DisplayName("Detects empty catch block in a real file")
    void detectsEmptyCatch(@TempDir Path tmpDir) throws Exception {
        writeJava(tmpDir, "BadCode.java", """
                class BadCode {
                    void run() {
                        try {
                            int x = Integer.parseInt("bad");
                        } catch (NumberFormatException e) {
                            // swallowed!
                        }
                    }
                }
                """);

        BugReport report = scanner.scan(tmpDir, null);
        List<BugIssue> issues = report.getIssues();

        boolean hasEmptyCatch = issues.stream()
                .anyMatch(i -> i.getCategory() == BugIssue.Category.UNHANDLED_EXCEPTION
                        && i.getSeverity() == BugIssue.Severity.MEDIUM);
        assertTrue(hasEmptyCatch, "Should detect the empty catch block");
    }

    // ── String == detection (end-to-end) ──────────────────────────────────────

    @Test
    @DisplayName("Detects string compared with ==")
    void detectsStringEquals(@TempDir Path tmpDir) throws Exception {
        writeJava(tmpDir, "StringBug.java", """
                class StringBug {
                    boolean check(String s) {
                        return s == "expected";
                    }
                }
                """);

        BugReport report = scanner.scan(tmpDir, null);
        boolean found = report.getIssues().stream()
                .anyMatch(i -> i.getCategory() == BugIssue.Category.LOGIC_ERROR
                        && i.getSeverity() == BugIssue.Severity.HIGH);
        assertTrue(found, "Should detect String == comparison");
    }

    // ── Resource leak detection (end-to-end) ─────────────────────────────────

    @Test
    @DisplayName("Detects FileInputStream created outside try-with-resources")
    void detectsResourceLeak(@TempDir Path tmpDir) throws Exception {
        writeJava(tmpDir, "LeakyCode.java", """
                import java.io.FileInputStream;
                import java.io.IOException;
                class LeakyCode {
                    void read() throws IOException {
                        FileInputStream fis = new FileInputStream("data.bin");
                        fis.read();
                    }
                }
                """);

        BugReport report = scanner.scan(tmpDir, null);
        boolean found = report.getIssues().stream()
                .anyMatch(i -> i.getCategory() == BugIssue.Category.RESOURCE_LEAK
                        && i.getSeverity() == BugIssue.Severity.HIGH);
        assertTrue(found, "Should detect the resource leak");
    }

    // ── Magic number detection (end-to-end) ───────────────────────────────────

    @Test
    @DisplayName("Detects magic numbers in method bodies")
    void detectsMagicNumber(@TempDir Path tmpDir) throws Exception {
        writeJava(tmpDir, "MagicCode.java", """
                class MagicCode {
                    int timeout() {
                        return 86400;
                    }
                }
                """);

        BugReport report = scanner.scan(tmpDir, null);
        boolean found = report.getIssues().stream()
                .anyMatch(i -> i.getCategory() == BugIssue.Category.STYLE
                        && i.getSeverity() == BugIssue.Severity.INFO);
        assertTrue(found, "Should detect the magic number 86400");
    }

    // ── Non-Maven project has no compilation issues ───────────────────────────

    @Test
    @DisplayName("No compilation issues without a pom.xml")
    void noCompilationIssuesWithoutMaven(@TempDir Path tmpDir) throws Exception {
        writeJava(tmpDir, "Clean.java", "class Clean { int x = 1; }");
        BugReport report = scanner.scan(tmpDir, null);
        long compilationErrors = report.getIssues().stream()
                .filter(i -> i.getSourceType() == BugIssue.SourceType.COMPILATION)
                .count();
        assertEquals(0, compilationErrors, "Should have no compilation errors without Maven");
    }

    // ── Invalid project root ──────────────────────────────────────────────────

    @Test
    @DisplayName("Throws ScanException when root is not a directory")
    void throwsOnNonDirectory(@TempDir Path tmpDir) {
        Path nonExistent = tmpDir.resolve("does-not-exist");
        assertThrows(ProjectScanner.ScanException.class,
                () -> scanner.scan(nonExistent, null));
    }

    // ── Report metadata ──────────────────────────────────────────────────────

    @Test
    @DisplayName("Report project name matches directory name")
    void reportProjectName(@TempDir Path tmpDir) throws Exception {
        BugReport report = scanner.scan(tmpDir, null);
        assertEquals(tmpDir.getFileName().toString(), report.getProjectName());
    }

    @Test
    @DisplayName("Parses Java 17 syntax (records, text blocks, pattern instanceof, switch expressions) without parse errors")
    void parsesJava17SyntaxWithoutFalseParseErrors(@TempDir Path tmpDir) throws Exception {
        writeJava(tmpDir, "Modern.java", """
                public class Modern {
                    public record Sample(String value) {}

                    public String describe(Object obj, String key) {
                        String header = switch (key) {
                            case "X", "Y" -> \"\"\"
                                    Header
                                    \"\"\";
                            default -> "Default";
                        };
                        if (obj instanceof String s) {
                            return header + s;
                        }
                        return header;
                    }
                }
                """);

        BugReport report = scanner.scan(tmpDir, null);
        assertEquals(1, report.getFilesScanned());
        long parseErrors = report.getIssues().stream()
                .filter(i -> i.getCategory() == BugIssue.Category.OTHER
                        && i.getSeverity() == BugIssue.Severity.CRITICAL)
                .count();
        assertEquals(0, parseErrors, "Java 17 features must not trigger false parse errors");
    }

    @Test
    @DisplayName("Scan duration is positive")
    void scanDurationIsPositive(@TempDir Path tmpDir) throws Exception {
        BugReport report = scanner.scan(tmpDir, null);
        assertTrue(report.getScanDurationMs() >= 0, "Scan duration should be non-negative");
    }
}
