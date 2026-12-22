package com.autodebug.verifier;

import com.autodebug.model.BugIssue;
import com.autodebug.model.BugReport;
import com.autodebug.model.RepairChange;
import com.autodebug.model.VerificationStatus;
import com.autodebug.repair.DefaultRepairEngine;
import com.autodebug.scanner.BasicProjectScanner;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("DefaultVerificationEngine tests")
class DefaultVerificationEngineTest {

    private final DefaultVerificationEngine verifier = new DefaultVerificationEngine();

    @Test
    @DisplayName("Returns failure when report is null")
    void handlesNullReport() {
        VerificationEngine.VerificationResult res = verifier.verify(null);
        assertFalse(res.compilationPassed());
        assertFalse(res.isFullyVerified());
    }

    @Test
    @DisplayName("Returns explicit failure when repairedRoot is missing instead of falling back to projectRoot")
    void failsWhenRepairedRootIsMissing(@TempDir Path tmpDir) throws IOException {
        Path origDir = tmpDir.resolve("original");
        Files.createDirectories(origDir);
        Files.writeString(origDir.resolve("Valid.java"), "public class Valid { public int foo() { return 42; } }");

        BugReport report = new BugReport("test", origDir);
        VerificationEngine.VerificationResult res = verifier.verify(report);

        assertFalse(res.compilationPassed(), "Must not silently fall back to original projectRoot");
        assertFalse(res.testsPassed());
        assertFalse(res.isFullyVerified());
        assertTrue(res.details().contains("repairedRoot"), "Failure message should explain missing repairedRoot");
    }

    @Test
    @DisplayName("Returns explicit failure when repairedRoot points to the original project directory")
    void failsWhenRepairedRootEqualsProjectRoot(@TempDir Path tmpDir) throws IOException {
        Path origDir = tmpDir.resolve("original");
        Files.createDirectories(origDir);
        Files.writeString(origDir.resolve("Valid.java"), "public class Valid { public int foo() { return 42; } }");

        BugReport report = new BugReport("test", origDir);
        report.setRepairedRoot(origDir);
        VerificationEngine.VerificationResult res = verifier.verify(report);

        assertFalse(res.compilationPassed(), "Must refuse to verify the original project directory");
        assertFalse(res.isFullyVerified());
        assertTrue(res.details().contains("original project directory"));
    }

    @Test
    @DisplayName("Returns failure when directory does not exist")
    void handlesNonExistentDirectory(@TempDir Path tmpDir) {
        BugReport report = new BugReport("test", tmpDir.resolve("original"));
        report.setRepairedRoot(tmpDir.resolve("missing"));
        VerificationEngine.VerificationResult res = verifier.verify(report);
        assertFalse(res.compilationPassed());
        assertFalse(res.isFullyVerified());
    }

    @Test
    @DisplayName("Verifies valid Java source files using javac on isolated repairedRoot")
    void verifiesValidJavaFiles(@TempDir Path tmpDir) throws IOException {
        Path origDir = tmpDir.resolve("original");
        Path repDir = tmpDir.resolve("repaired");
        Files.createDirectories(origDir);
        Files.createDirectories(repDir);
        Files.writeString(repDir.resolve("Valid.java"), "public class Valid { public int foo() { return 42; } }");

        BugReport report = new BugReport("test", origDir);
        report.setRepairedRoot(repDir);
        VerificationEngine.VerificationResult res = verifier.verify(report);

        assertTrue(res.compilationPassed(), "Valid Java code should pass compilation");
        assertTrue(res.isFullyVerified());
    }

    @Test
    @DisplayName("Detects syntax/compilation error in Java source files on isolated repairedRoot")
    void detectsCompilationFailure(@TempDir Path tmpDir) throws IOException {
        Path origDir = tmpDir.resolve("original");
        Path repDir = tmpDir.resolve("repaired");
        Files.createDirectories(origDir);
        Files.createDirectories(repDir);
        Files.writeString(repDir.resolve("Broken.java"), "public class Broken { syntax error here !@# }");

        BugReport report = new BugReport("test", origDir);
        report.setRepairedRoot(repDir);
        VerificationEngine.VerificationResult res = verifier.verify(report);

        assertFalse(res.compilationPassed(), "Invalid code should fail compilation");
        assertFalse(res.isFullyVerified());
        assertNotNull(res.details());
    }

    @Test
    @DisplayName("Verifies repairedRoot rather than projectRoot when repairedRoot is set")
    void verifiesRepairedRootPrecedence(@TempDir Path tmpDir) throws IOException {
        Path origDir = tmpDir.resolve("original");
        Path repDir  = tmpDir.resolve("repaired");
        Files.createDirectories(origDir);
        Files.createDirectories(repDir);

        // Original has broken code
        Files.writeString(origDir.resolve("Code.java"), "class Code { broken syntax here }");
        // Repaired has clean code
        Files.writeString(repDir.resolve("Code.java"), "class Code { int x = 1; }");

        BugReport report = new BugReport("test", origDir);
        report.setRepairedRoot(repDir);

        VerificationEngine.VerificationResult res = verifier.verify(report);

        assertTrue(res.compilationPassed(), "Should verify the repaired root which has valid code");
        assertTrue(res.isFullyVerified());
    }

    @Test
    @DisplayName("Non-Maven repair with javac pass and no tests is classified UNVERIFIABLE (not VERIFIED)")
    void marksNonMavenRepairUnverifiableWithoutTests(@TempDir Path tmpDir) throws IOException {
        Path origDir = tmpDir.resolve("original");
        Path repDir = tmpDir.resolve("repaired");
        Files.createDirectories(origDir);
        Files.createDirectories(repDir);

        Path origFile = origDir.resolve("Auth.java");
        Path repFile = repDir.resolve("Auth.java");
        Files.writeString(origFile, "class Auth { boolean ok(String s) { return s == \"OK\"; } }");
        Files.writeString(repFile, "class Auth { boolean ok(String s) { return \"OK\".equals(s); } }");

        BugReport report = new BugReport("nomaven", origDir);
        BugIssue issue = new BugIssue(BugIssue.Severity.HIGH, BugIssue.Category.LOGIC_ERROR,
                origFile.toString(), 1, "String compared with '=='", "Use .equals()");
        issue.setRepaired(true);
        issue.setRepairStatus("APPLIED");
        issue.setRepairStrategy("StringComparisonRepairStrategy");
        report.addIssue(issue);
        report.addAppliedChange(new RepairChange(issue.getId(), repFile.toString(), 1,
                "Replaced == with .equals()", "s == \"OK\"", "\"OK\".equals(s)", "StringComparisonRepairStrategy"));
        report.setRepairedRoot(repDir);

        VerificationEngine.VerificationResult res = verifier.verify(report);

        assertTrue(res.compilationPassed());
        assertFalse(res.isFullyVerified(), "Must not claim full verification when no tests exist for applied repair");
        assertEquals(0, res.verifiedCount());
        assertEquals(1, res.unverifiableCount());
        assertEquals(VerificationStatus.UNVERIFIABLE, issue.getVerificationStatus());
        assertFalse(issue.isVerified());
        assertTrue(issue.getVerificationReason().contains("no automated test runner"));
    }

    @Test
    @DisplayName("Detects newly introduced compilation error in repaired file as FAILED")
    void detectsNewlyIntroducedCompileError(@TempDir Path tmpDir) throws IOException {
        Path origDir = tmpDir.resolve("original");
        Path repDir = tmpDir.resolve("repaired");
        Files.createDirectories(origDir);
        Files.createDirectories(repDir);

        Path origFile = origDir.resolve("Broken.java");
        Path repFile = repDir.resolve("Broken.java");
        Files.writeString(origFile, "public class Broken { public int f() { return 1; } }");
        Files.writeString(repFile, "public class Broken { public int f() { return missingVar; } }");

        BugReport report = new BugReport("compile-regression", origDir);
        BugIssue issue = new BugIssue(BugIssue.Severity.HIGH, BugIssue.Category.LOGIC_ERROR,
                origFile.toString(), 1, "Test issue", "Fix");
        issue.setRepaired(true);
        issue.setRepairStatus("APPLIED");
        issue.setRepairStrategy("StringComparisonRepairStrategy");
        report.addIssue(issue);
        report.setRepairedRoot(repDir);

        VerificationEngine.VerificationResult res = verifier.verify(report);

        assertFalse(res.compilationPassed());
        assertEquals(1, res.newlyIntroducedCompileErrors());
        assertEquals(1, res.failedCount());
        assertEquals(VerificationStatus.FAILED, issue.getVerificationStatus());
        assertTrue(issue.getVerificationReason().contains("Newly introduced"));
    }

    @Test
    @DisplayName("Clears stale Surefire XML reports and refuses to mark repair VERIFIED with 0 executed tests")
    void wipesStaleSurefireReports(@TempDir Path tmpDir) throws Exception {
        Path origDir = tmpDir.resolve("maven-no-tests");
        Path srcDir = origDir.resolve("src/main/java/demo");
        Files.createDirectories(srcDir);
        Files.writeString(origDir.resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>demo</groupId>
                  <artifactId>no-tests</artifactId>
                  <version>1.0</version>
                  <properties>
                    <maven.compiler.source>17</maven.compiler.source>
                    <maven.compiler.target>17</maven.compiler.target>
                  </properties>
                </project>
                """);
        Files.writeString(srcDir.resolve("Greeter.java"), """
                package demo;
                public class Greeter {
                    public boolean isHi(String s) {
                        return s == "hi";
                    }
                }
                """);

        BasicProjectScanner scanner = new BasicProjectScanner();
        BugReport report = scanner.scan(origDir, null);
        DefaultRepairEngine engine = new DefaultRepairEngine();
        engine.repair(report, null);
        Path repRoot = report.getRepairedRoot();
        try {
            // Plant a fake stale Surefire report claiming 10 passing tests
            Path sfDir = repRoot.resolve("target/surefire-reports");
            Files.createDirectories(sfDir);
            Files.writeString(sfDir.resolve("TEST-StaleFakeTest.xml"),
                    "<testsuite name=\"StaleFakeTest\" tests=\"10\" failures=\"0\" errors=\"0\"/>");

            VerificationEngine.VerificationResult res = verifier.verify(report);

            assertTrue(res.compilationPassed());
            assertEquals(0, res.testTotal(), "Stale Surefire report must be deleted before running tests");
            assertFalse(res.testsPassed(), "Zero real executed tests must not claim testsPassed=true");
            assertEquals(0, res.verifiedCount(), "Repair must NOT be marked VERIFIED without real test evidence");
            assertEquals(1, res.unverifiableCount());
            assertEquals(VerificationStatus.UNVERIFIABLE, report.getIssues().get(0).getVerificationStatus());
        } finally {
            DefaultRepairEngine.deleteRecursivelyQuietly(repRoot);
        }
    }

    @Test
    @DisplayName("Distinguishes pre-existing unrelated test failure from verified targeted repair")
    void verifiesTargetedRepairDespiteUnrelatedPreExistingFailure(@TempDir Path tmpDir) throws Exception {
        Path origDir = tmpDir.resolve("maven-partial");
        Path mainDir = origDir.resolve("src/main/java/demo");
        Path testDir = origDir.resolve("src/test/java/demo");
        Files.createDirectories(mainDir);
        Files.createDirectories(testDir);
        Files.writeString(origDir.resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>demo</groupId>
                  <artifactId>partial-fail</artifactId>
                  <version>1.0</version>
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
        Files.writeString(mainDir.resolve("AuthCheck.java"), """
                package demo;
                public class AuthCheck {
                    public boolean isAdmin(String role) {
                        return role == "ADMIN";
                    }
                }
                """);
        Files.writeString(mainDir.resolve("LegacyCalc.java"), """
                package demo;
                public class LegacyCalc {
                    public int broken() { return 1; }
                }
                """);
        Files.writeString(testDir.resolve("AuthCheckTest.java"), """
                package demo;
                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;
                class AuthCheckTest {
                    @Test void adminMatchesDynamicString() {
                        assertTrue(new AuthCheck().isAdmin(new String("ADMIN")));
                    }
                }
                """);
        Files.writeString(testDir.resolve("LegacyCalcTest.java"), """
                package demo;
                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;
                class LegacyCalcTest {
                    @Test void preExistingFailure() {
                        assertEquals(99, new LegacyCalc().broken());
                    }
                }
                """);

        BugReport report = new BasicProjectScanner().scan(origDir, null);
        new DefaultRepairEngine().repair(report, null);
        Path repRoot = report.getRepairedRoot();
        try {
            VerificationEngine.VerificationResult res = verifier.verify(report);

            assertTrue(res.compilationPassed(), "Project must compile cleanly");
            assertFalse(res.testsPassed(), "Overall suite still has pre-existing failure");
            assertTrue(res.baselineCompared(), "Baseline check must run when failures occur");
            assertEquals(0, res.newlyIntroducedTestFailures(), "Failure in LegacyCalcTest is pre-existing");

            BugIssue authIssue = report.getIssues().stream()
                    .filter(i -> i.getFilePath().contains("AuthCheck.java"))
                    .findFirst().orElseThrow();
            assertEquals(VerificationStatus.VERIFIED, authIssue.getVerificationStatus(),
                    "AuthCheck repair must be individually VERIFIED because AuthCheckTest passed! Reason: "
                            + authIssue.getVerificationReason());
            assertTrue(authIssue.isVerified());
            assertTrue(authIssue.getVerificationReason().contains("pre-existing"));
        } finally {
            DefaultRepairEngine.deleteRecursivelyQuietly(repRoot);
        }
    }
}

