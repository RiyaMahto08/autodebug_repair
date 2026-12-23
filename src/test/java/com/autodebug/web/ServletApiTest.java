package com.autodebug.web;

import com.autodebug.TestSampleProject;
import com.autodebug.web.servlet.AutoDebugRestServlet;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletConfig;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests verifying the Section D Servlet REST endpoints implemented via {@link AutoDebugRestServlet}.
 */
class ServletApiTest {

    private AutoDebugRestServlet servlet;

    @BeforeEach
    void setUp() throws Exception {
        System.setProperty("autodebug.db.url", "jdbc:h2:mem:autodebug_test;MODE=MySQL;DATABASE_TO_UPPER=false;DB_CLOSE_DELAY=-1");
        servlet = new AutoDebugRestServlet();
        servlet.init(new MockServletConfig("AutoDebugRestServlet"));
    }

    @Test
    @DisplayName("Servlet GET /status: returns HTTP 200 and system metadata")
    void testGetStatus() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/servlet/api/status");
        req.setPathInfo("/status");
        MockHttpServletResponse resp = new MockHttpServletResponse();

        servlet.service(req, resp);

        assertEquals(200, resp.getStatus());
        assertTrue(resp.getContentType().contains("application/json"));
        String json = resp.getContentAsString();
        assertTrue(json.contains("\"status\":\"UP\""));
        assertTrue(json.contains("AutoDebug Autonomous Repair Engine"));
    }

    @Test
    @DisplayName("Servlet GET /projects: returns HTTP 200 array")
    void testGetProjects() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/servlet/api/projects");
        req.setPathInfo("/projects");
        MockHttpServletResponse resp = new MockHttpServletResponse();

        servlet.service(req, resp);

        assertEquals(200, resp.getStatus());
        assertNotNull(resp.getContentAsString());
    }

    @Test
    @DisplayName("Servlet POST /scan: scans sample project and returns HTTP 201 Created")
    void testPostScan(@TempDir Path tempParent) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/servlet/api/scan");
        req.setPathInfo("/scan");
        Path demo = TestSampleProject.create(tempParent);
        String jsonBody = "{\"projectPath\": \"" + demo.toString().replace("\\", "\\\\") + "\"}";
        req.setContent(jsonBody.getBytes());
        MockHttpServletResponse resp = new MockHttpServletResponse();

        servlet.service(req, resp);

        assertEquals(201, resp.getStatus());
        String json = resp.getContentAsString();
        assertTrue(json.contains("\"status\":\"SUCCESS\""));
        assertTrue(json.contains("sessionId"));
        assertTrue(json.contains("sample_project"));
    }

    @Test
    @DisplayName("Servlet GET unknown path: returns HTTP 404")
    void testUnknownEndpoint() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/servlet/api/unknown");
        req.setPathInfo("/unknown");
        MockHttpServletResponse resp = new MockHttpServletResponse();

        servlet.service(req, resp);

        assertEquals(404, resp.getStatus());
    }

    @Test
    @DisplayName("Servlet: Separate POST /scan -> POST /repair/{id} -> POST /verify/{id} requests persist repair state")
    @SuppressWarnings("unchecked")
    void testSeparateServletScanRepairVerifyWorkflow(@TempDir Path tempParent) throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        Path demo = TestSampleProject.create(tempParent);

        // 1. Scan
        MockHttpServletRequest scanReq = new MockHttpServletRequest("POST", "/servlet/api/scan");
        scanReq.setPathInfo("/scan");
        scanReq.setContent(("{\"projectPath\": \"" + demo.toString().replace("\\", "\\\\") + "\"}").getBytes());
        MockHttpServletResponse scanResp = new MockHttpServletResponse();
        servlet.service(scanReq, scanResp);
        assertEquals(201, scanResp.getStatus());
        String sessionId = (String) mapper.readValue(scanResp.getContentAsString(), Map.class).get("sessionId");
        assertNotNull(sessionId);

        // Premature verify must return 409 Conflict (never verifies original directory)
        MockHttpServletRequest earlyVerifyReq = new MockHttpServletRequest("POST", "/servlet/api/verify/" + sessionId);
        earlyVerifyReq.setPathInfo("/verify/" + sessionId);
        MockHttpServletResponse earlyVerifyResp = new MockHttpServletResponse();
        servlet.service(earlyVerifyReq, earlyVerifyResp);
        assertEquals(409, earlyVerifyResp.getStatus());
        assertTrue(earlyVerifyResp.getContentAsString().contains("\"verified\":false"));

        // 2. Repair
        MockHttpServletRequest repairReq = new MockHttpServletRequest("POST", "/servlet/api/repair/" + sessionId);
        repairReq.setPathInfo("/repair/" + sessionId);
        MockHttpServletResponse repairResp = new MockHttpServletResponse();
        servlet.service(repairReq, repairResp);
        assertEquals(200, repairResp.getStatus());
        Map<String, Object> repairJson = mapper.readValue(repairResp.getContentAsString(), Map.class);
        String repairedRootStr = (String) repairJson.get("repairedRoot");
        assertNotNull(repairedRootStr);
        Path repairedRoot = Path.of(repairedRootStr);
        assertNotEquals(demo, repairedRoot.toAbsolutePath().normalize());

        try {
            // 3. Verify
            MockHttpServletRequest verifyReq = new MockHttpServletRequest("POST", "/servlet/api/verify/" + sessionId);
            verifyReq.setPathInfo("/verify/" + sessionId);
            MockHttpServletResponse verifyResp = new MockHttpServletResponse();
            servlet.service(verifyReq, verifyResp);
            assertEquals(200, verifyResp.getStatus());
            Map<String, Object> verifyJson = mapper.readValue(verifyResp.getContentAsString(), Map.class);
            assertEquals(Boolean.TRUE, verifyJson.get("verified"), "Details: " + verifyJson.get("details"));
            assertEquals(3, ((Number) verifyJson.get("verifiedCount")).intValue());
            assertEquals(0, ((Number) verifyJson.get("failedCount")).intValue());
            assertEquals(2, ((Number) verifyJson.get("unverifiableCount")).intValue());
            assertEquals(repairedRootStr, verifyJson.get("repairedRoot"));
            List<Map<String, Object>> verResults = (List<Map<String, Object>>) verifyJson.get("issueVerifications");
            assertEquals(5, verResults.size());

            // 4. Reload GET /scans/{id} and verify issue IDs match appliedChanges
            MockHttpServletRequest getReq = new MockHttpServletRequest("GET", "/servlet/api/scans/" + sessionId);
            getReq.setPathInfo("/scans/" + sessionId);
            MockHttpServletResponse getResp = new MockHttpServletResponse();
            servlet.service(getReq, getResp);
            assertEquals(200, getResp.getStatus());
            Map<String, Object> scanJson = mapper.readValue(getResp.getContentAsString(), Map.class);
            assertEquals(repairedRootStr, scanJson.get("repairedRoot"));
            List<Map<String, Object>> issues = (List<Map<String, Object>>) scanJson.get("issues");
            List<Map<String, Object>> changes = (List<Map<String, Object>>) scanJson.get("appliedChanges");
            Set<String> issueIds = issues.stream().map(i -> (String) i.get("id")).collect(Collectors.toSet());
            assertEquals(3, changes.size());
            for (Map<String, Object> change : changes) {
                assertTrue(issueIds.contains(change.get("issueId")),
                        "Persisted RepairChange.issueId must match reloaded BugIssue.id");
            }

            // 5. Verify individual issue lookup endpoint GET /issues/{issueId} works (no longer stub)
            String sampleIssueId = (String) issues.get(0).get("id");
            MockHttpServletRequest issueReq = new MockHttpServletRequest("GET", "/servlet/api/issues/" + sampleIssueId);
            issueReq.setPathInfo("/issues/" + sampleIssueId);
            MockHttpServletResponse issueResp = new MockHttpServletResponse();
            servlet.service(issueReq, issueResp);
            assertEquals(200, issueResp.getStatus());
            assertTrue(issueResp.getContentAsString().contains(sampleIssueId));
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

