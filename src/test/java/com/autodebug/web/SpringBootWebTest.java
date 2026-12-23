package com.autodebug.web;

import com.autodebug.TestSampleProject;
import com.autodebug.database.DatabaseManager;
import com.autodebug.model.BugIssue;
import com.autodebug.model.RepairChange;
import com.autodebug.repository.BugIssueRepository;
import com.autodebug.repository.ScanSessionRepository;
import com.autodebug.web.spring.AutoDebugApiController;
import com.autodebug.web.spring.AutoDebugWebApplication;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = AutoDebugWebApplication.class)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:autodebug_test;MODE=MySQL;DATABASE_TO_UPPER=false;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=update",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect"
})
class SpringBootWebTest {

    static {
        System.setProperty("autodebug.db.url", "jdbc:h2:mem:autodebug_test;MODE=MySQL;DATABASE_TO_UPPER=false;DB_CLOSE_DELAY=-1");
        System.setProperty("autodebug.db.user", "sa");
        System.setProperty("autodebug.db.password", "");
    }

    @BeforeAll
    static void setupDatabase() {
        DatabaseManager.resetInstance();
    }

    @Autowired
    private AutoDebugApiController apiController;

    @Autowired
    private ScanSessionRepository sessionRepository;

    @Autowired
    private BugIssueRepository issueRepository;

    @Test
    @DisplayName("Spring Boot: Context loads and REST health endpoint returns UP")
    void testHealthEndpoint() {
        assertNotNull(apiController);
        Map<String, Object> health = apiController.health();
        assertEquals("UP", health.get("status"));
        assertEquals("AutoDebug Engine", health.get("service"));
    }

    @Test
    @DisplayName("Spring Data JPA: Projects and Sessions querying via REST controller")
    void testProjectsAndSessionsQueries() {
        assertNotNull(apiController.getProjects());
        assertNotNull(apiController.getSessions());
    }

    @Test
    @DisplayName("REST API: Trigger scan creates exactly one session row with consistent UUID")
    void testTriggerScanEndpoint(@TempDir Path tempParent) throws IOException {
        long sessionsBefore = sessionRepository.count();
        Path demoPath = TestSampleProject.create(tempParent);
        ResponseEntity<Map<String, Object>> response = apiController.triggerScan(
                Map.of("projectPath", demoPath.toString())
        );

        assertTrue(response.getStatusCode().is2xxSuccessful());
        Map<String, Object> body = response.getBody();
        assertNotNull(body);
        String sessionId = (String) body.get("sessionId");
        assertNotNull(sessionId);
        assertEquals("sample_project", body.get("projectName"));
        assertTrue((Integer) body.get("filesScanned") >= 3);

        // Exactly one session created, matching JPA entity and issues
        assertEquals(sessionsBefore + 1, sessionRepository.count(), "Scan must not create duplicate session rows");
        assertTrue(sessionRepository.findById(sessionId).isPresent(), "Returned sessionId must exist in scan_sessions");
        assertEquals(body.get("totalIssues"), issueRepository.findBySessionIdOrderByLineNumberAsc(sessionId).size(),
                "All issues must reference the single session UUID");
    }

    @Test
    @DisplayName("REST API: Separate Scan -> Repair -> Verify requests persist and reload repair state")
    @SuppressWarnings("unchecked")
    void testSeparateRestScanRepairVerifyWorkflow(@TempDir Path tempParent) throws IOException {
        Path demoPath = TestSampleProject.create(tempParent);
        ResponseEntity<Map<String, Object>> scanResp = apiController.triggerScan(
                Map.of("projectPath", demoPath.toString())
        );
        assertEquals(HttpStatus.CREATED, scanResp.getStatusCode());
        String sessionId = (String) scanResp.getBody().get("sessionId");

        // Verify BEFORE repair must refuse with HTTP 409 Conflict (never tests original files)
        ResponseEntity<Map<String, Object>> prematureVerify = apiController.verifySession(sessionId);
        assertEquals(HttpStatus.CONFLICT, prematureVerify.getStatusCode());
        assertEquals(Boolean.FALSE, prematureVerify.getBody().get("verified"));
        assertTrue(((String) prematureVerify.getBody().get("details")).contains("repairedRoot"));

        // Separate REPAIR request
        ResponseEntity<Map<String, Object>> repairResp = apiController.repairSession(sessionId);
        assertEquals(HttpStatus.OK, repairResp.getStatusCode());
        Map<String, Object> repairBody = repairResp.getBody();
        assertNotNull(repairBody);
        String repairedRootStr = (String) repairBody.get("repairedRoot");
        assertNotNull(repairedRootStr, "Repair must persist repairedRoot");
        Path repairedRoot = Path.of(repairedRootStr);
        assertNotEquals(demoPath, repairedRoot.toAbsolutePath().normalize());
        assertEquals(3, repairBody.get("succeeded"));

        try {
            // Separate VERIFY request must reload persisted repairedRoot and verify it
            ResponseEntity<Map<String, Object>> verifyResp = apiController.verifySession(sessionId);
            assertEquals(HttpStatus.OK, verifyResp.getStatusCode());
            Map<String, Object> verifyBody = verifyResp.getBody();
            assertNotNull(verifyBody);
            assertEquals(Boolean.TRUE, verifyBody.get("verified"), "Details: " + verifyBody.get("details"));
            assertEquals(Boolean.TRUE, verifyBody.get("compilationPassed"));
            assertEquals(Boolean.TRUE, verifyBody.get("testsPassed"));
            assertEquals(3L, ((Number) verifyBody.get("verifiedCount")).longValue());
            assertEquals(0L, ((Number) verifyBody.get("failedCount")).longValue());
            assertEquals(2L, ((Number) verifyBody.get("unverifiableCount")).longValue());
            assertEquals(repairedRootStr, verifyBody.get("repairedRoot"));

            // Reload via GET /api/scans/{id} and check ID preservation + RepairChange matching
            ResponseEntity<Map<String, Object>> getResp = apiController.getScanById(sessionId);
            assertEquals(HttpStatus.OK, getResp.getStatusCode());
            Map<String, Object> scanData = getResp.getBody();
            assertEquals(repairedRootStr, scanData.get("repairedRoot"));
            assertEquals(3L, ((Number) scanData.get("repairedCount")).longValue());
            assertEquals(3L, ((Number) scanData.get("verifiedCount")).longValue());
            assertEquals(2L, ((Number) scanData.get("unverifiableCount")).longValue());

            List<BugIssue> issues = (List<BugIssue>) scanData.get("issues");
            List<RepairChange> changes = (List<RepairChange>) scanData.get("appliedChanges");
            Set<String> issueIds = issues.stream().map(BugIssue::getId).collect(Collectors.toSet());
            assertEquals(3, changes.size());
            for (RepairChange change : changes) {
                assertTrue(issueIds.contains(change.issueId()),
                        "RepairChange.issueId() must match reloaded BugIssue.getId()");
            }

            // Check individual issue detail & verifications endpoints
            ResponseEntity<?> detailResp = apiController.getIssueById(issues.get(0).getId());
            assertEquals(HttpStatus.OK, detailResp.getStatusCode());
            ResponseEntity<?> verListResp = apiController.getVerificationsBySession(sessionId);
            assertEquals(HttpStatus.OK, verListResp.getStatusCode());
        } finally {
            deleteTempDir(repairedRoot);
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

