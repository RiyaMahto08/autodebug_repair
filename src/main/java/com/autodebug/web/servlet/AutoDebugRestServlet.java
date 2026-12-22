package com.autodebug.web.servlet;

import com.autodebug.database.BugIssueDAO;
import com.autodebug.database.DatabaseManager;
import com.autodebug.database.ProjectDAO;
import com.autodebug.database.ScanSessionDAO;
import com.autodebug.database.VerificationDAO;
import com.autodebug.model.BugIssue;
import com.autodebug.model.BugReport;
import com.autodebug.repair.DefaultRepairEngine;
import com.autodebug.repair.RepairEngine;
import com.autodebug.report.ReportSummaryHelper;
import com.autodebug.scanner.BasicProjectScanner;
import com.autodebug.verifier.DefaultVerificationEngine;
import com.autodebug.verifier.VerificationEngine;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Priority Three: Pure {@link HttpServlet} implementing full REST API endpoints.
 *
 * <p>Demonstrates:
 * <ul>
 *   <li>Servlet Lifecycle: {@code init(ServletConfig)}, {@code service()}, {@code doGet()}, {@code doPost()}, {@code destroy()}</li>
 *   <li>{@link ServletConfig} parameter reading and {@link jakarta.servlet.ServletContext} attributes</li>
 *   <li>{@link HttpServletRequest} parameter extraction, path info parsing, headers</li>
 *   <li>{@link HttpServletResponse} HTTP status codes (200, 201, 400, 404, 500) and Content-Type negotiation</li>
 *   <li>Direct JSON streaming using {@link PrintWriter}</li>
 * </ul>
 */
@WebServlet(name = "AutoDebugRestServlet", urlPatterns = {"/servlet/api/*", "/api/v1/*"})
public class AutoDebugRestServlet extends HttpServlet {

    private static final Logger log = LoggerFactory.getLogger(AutoDebugRestServlet.class);
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();

    private DatabaseManager dbManager;
    private ProjectDAO projectDAO;
    private ScanSessionDAO sessionDAO;
    private BugIssueDAO bugIssueDAO;
    private VerificationDAO verificationDAO;
    private BasicProjectScanner scanner;
    private RepairEngine repairEngine;
    private VerificationEngine verifier;

    @Override
    public void init(ServletConfig config) throws ServletException {
        super.init(config);
        this.dbManager = DatabaseManager.getInstance();
        this.projectDAO = new ProjectDAO(dbManager);
        this.sessionDAO = new ScanSessionDAO(dbManager);
        this.bugIssueDAO = new BugIssueDAO(dbManager);
        this.verificationDAO = new VerificationDAO(dbManager);
        this.scanner = new BasicProjectScanner();
        this.repairEngine = new DefaultRepairEngine();
        this.verifier = new DefaultVerificationEngine();

        config.getServletContext().log("AutoDebugRestServlet initialized successfully");
        log.info("AutoDebugRestServlet initialized on /servlet/api/* and /api/v1/*");
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        resp.setContentType("application/json; charset=UTF-8");
        resp.setHeader("X-AutoDebug-Version", "1.0.0");

        String pathInfo = req.getPathInfo();
        if (pathInfo == null || pathInfo.equals("/") || pathInfo.equalsIgnoreCase("/status")) {
            handleStatus(req, resp);
            return;
        }

        try {
            if (pathInfo.equalsIgnoreCase("/projects")) {
                handleGetProjects(resp);
            } else if (pathInfo.equalsIgnoreCase("/scans")) {
                handleGetScans(resp);
            } else if (pathInfo.startsWith("/scans/")) {
                String scanId = pathInfo.substring("/scans/".length()).trim();
                handleGetScanById(scanId, resp);
            } else if (pathInfo.equalsIgnoreCase("/issues")) {
                String sessionId = req.getParameter("sessionId");
                handleGetIssues(sessionId, resp);
            } else if (pathInfo.startsWith("/issues/")) {
                String issueId = pathInfo.substring("/issues/".length()).trim();
                handleGetIssueById(issueId, resp);
            } else if (pathInfo.startsWith("/reports/")) {
                String reportId = pathInfo.substring("/reports/".length()).trim();
                handleGetReport(reportId, resp);
            } else {
                sendError(resp, HttpServletResponse.SC_NOT_FOUND, "Unknown GET endpoint: " + pathInfo);
            }
        } catch (Exception e) {
            log.error("Error processing GET " + pathInfo, e);
            sendError(resp, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, e.getMessage());
        }
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        resp.setContentType("application/json; charset=UTF-8");
        resp.setHeader("X-AutoDebug-Version", "1.0.0");

        String pathInfo = req.getPathInfo();
        if (pathInfo == null) {
            sendError(resp, HttpServletResponse.SC_BAD_REQUEST, "Missing endpoint path");
            return;
        }

        try {
            if (pathInfo.equalsIgnoreCase("/projects")) {
                handleCreateProject(req, resp);
            } else if (pathInfo.equalsIgnoreCase("/scan")) {
                handleScan(req, resp);
            } else if (pathInfo.startsWith("/repair/")) {
                String sessionId = pathInfo.substring("/repair/".length()).trim();
                handleRepair(sessionId, resp);
            } else if (pathInfo.startsWith("/verify/")) {
                String sessionId = pathInfo.substring("/verify/".length()).trim();
                handleVerify(sessionId, resp);
            } else {
                sendError(resp, HttpServletResponse.SC_NOT_FOUND, "Unknown POST endpoint: " + pathInfo);
            }
        } catch (Exception e) {
            log.error("Error processing POST " + pathInfo, e);
            sendError(resp, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, e.getMessage());
        }
    }

    private void handleStatus(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        DatabaseManager.DatabaseStatus dbStatus = dbManager.checkStatus();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("status", "UP");
        data.put("engine", "AutoDebug Autonomous Repair Engine");
        data.put("version", "1.0.0");
        data.put("serverTime", Instant.now().toString());
        data.put("databaseConnected", dbStatus.connected());
        data.put("databaseProduct", dbStatus.databaseProductName());
        data.put("jdbcUrl", dbStatus.jdbcUrl());

        resp.setStatus(HttpServletResponse.SC_OK);
        resp.getWriter().write(mapper.writeValueAsString(data));
    }

    private void handleGetProjects(HttpServletResponse resp) throws SQLException, IOException {
        List<ProjectDAO.ProjectRecord> projects = projectDAO.findAll();
        resp.setStatus(HttpServletResponse.SC_OK);
        resp.getWriter().write(mapper.writeValueAsString(projects));
    }

    private void handleCreateProject(HttpServletRequest req, HttpServletResponse resp) throws IOException, SQLException {
        Map<String, String> body = readJsonBody(req);
        String name = body.get("name");
        String path = body.get("path");

        if (name == null || path == null || name.isBlank() || path.isBlank()) {
            sendError(resp, HttpServletResponse.SC_BAD_REQUEST, "Parameters 'name' and 'path' are required");
            return;
        }

        String id = UUID.nameUUIDFromBytes(path.getBytes()).toString();
        ProjectDAO.ProjectRecord record = new ProjectDAO.ProjectRecord(id, name, path, Instant.now());
        projectDAO.save(record);

        resp.setStatus(HttpServletResponse.SC_CREATED);
        resp.getWriter().write(mapper.writeValueAsString(record));
    }

    private void handleScan(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        Map<String, String> body = readJsonBody(req);
        String pathStr = body.get("projectPath");
        if (pathStr == null || pathStr.isBlank()) {
            sendError(resp, HttpServletResponse.SC_BAD_REQUEST, "Parameter 'projectPath' is required");
            return;
        }

        Path path = Path.of(pathStr);
        if (!Files.exists(path) || !Files.isDirectory(path)) {
            sendError(resp, HttpServletResponse.SC_NOT_FOUND, "Target directory does not exist: " + pathStr);
            return;
        }

        try {
            BugReport report = scanner.scan(path, (currentFile, done, total) -> {});
            String sessionId = sessionDAO.saveBugReport(report);

            Map<String, Object> res = new LinkedHashMap<>();
            res.put("status", "SUCCESS");
            res.put("sessionId", sessionId);
            res.put("projectName", report.getProjectName());
            res.put("filesScanned", report.getFilesScanned());
            res.put("totalIssues", report.getTotalIssues());
            res.put("scanDurationMs", report.getScanDurationMs());

            resp.setStatus(HttpServletResponse.SC_CREATED);
            resp.getWriter().write(mapper.writeValueAsString(res));
        } catch (Exception e) {
            sendError(resp, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Scan error: " + e.getMessage());
        }
    }

    private void handleGetScans(HttpServletResponse resp) throws SQLException, IOException {
        List<ScanSessionDAO.SessionSummary> sessions = sessionDAO.getRecentSessions(50);
        resp.setStatus(HttpServletResponse.SC_OK);
        resp.getWriter().write(mapper.writeValueAsString(sessions));
    }

    private void handleGetScanById(String scanId, HttpServletResponse resp) throws SQLException, IOException {
        Optional<BugReport> reportOpt = sessionDAO.loadBugReport(scanId);
        if (reportOpt.isEmpty()) {
            sendError(resp, HttpServletResponse.SC_NOT_FOUND, "Scan session not found: " + scanId);
            return;
        }
        BugReport report = reportOpt.get();
        Map<String, Object> data = ReportSummaryHelper.buildScanPayload(scanId, report);
        verificationDAO.findBySessionId(scanId).ifPresent(v -> data.put("verification", v));

        resp.setStatus(HttpServletResponse.SC_OK);
        resp.getWriter().write(mapper.writeValueAsString(data));
    }

    private void handleGetIssues(String sessionId, HttpServletResponse resp) throws SQLException, IOException {
        if (sessionId == null || sessionId.isBlank()) {
            sendError(resp, HttpServletResponse.SC_BAD_REQUEST, "Parameter 'sessionId' is required to list issues");
            return;
        }
        List<BugIssue> issues = bugIssueDAO.findBySessionId(sessionId);
        resp.setStatus(HttpServletResponse.SC_OK);
        resp.getWriter().write(mapper.writeValueAsString(issues));
    }

    private void handleGetIssueById(String issueId, HttpServletResponse resp) throws SQLException, IOException {
        Optional<BugIssue> issueOpt = bugIssueDAO.findById(issueId);
        if (issueOpt.isEmpty()) {
            sendError(resp, HttpServletResponse.SC_NOT_FOUND, "Issue not found: " + issueId);
            return;
        }
        resp.setStatus(HttpServletResponse.SC_OK);
        resp.getWriter().write(mapper.writeValueAsString(issueOpt.get()));
    }

    private void handleRepair(String sessionId, HttpServletResponse resp) throws SQLException, IOException {
        Optional<BugReport> reportOpt = sessionDAO.loadBugReport(sessionId);
        if (reportOpt.isEmpty()) {
            sendError(resp, HttpServletResponse.SC_NOT_FOUND, "Session not found: " + sessionId);
            return;
        }

        BugReport report = reportOpt.get();
        RepairEngine.RepairResult res = repairEngine.repair(report, null);
        sessionDAO.saveRepairState(sessionId, report);

        boolean ok = report.getRepairedRoot() != null;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", ok ? "SUCCESS" : "FAILED");
        result.put("sessionId", sessionId);
        result.put("attempted", res.attempted());
        result.put("applied", res.applied());
        result.put("succeeded", res.succeeded());
        result.put("failed", res.failed());
        result.put("repairFailed", res.repairFailed());
        result.put("skipped", res.skipped());
        result.put("repairedRoot", report.getRepairedRoot() != null ? report.getRepairedRoot().toString() : null);
        result.put("appliedChangesCount", report.getAppliedChanges().size());
        result.put("appliedChanges", report.getAppliedChanges());

        resp.setStatus(ok ? HttpServletResponse.SC_OK : HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
        resp.getWriter().write(mapper.writeValueAsString(result));
    }

    private void handleVerify(String sessionId, HttpServletResponse resp) throws SQLException, IOException {
        Optional<BugReport> reportOpt = sessionDAO.loadBugReport(sessionId);
        if (reportOpt.isEmpty()) {
            sendError(resp, HttpServletResponse.SC_NOT_FOUND, "Session not found: " + sessionId);
            return;
        }

        BugReport report = reportOpt.get();
        boolean missingOrInvalidRoot = report.getRepairedRoot() == null
                || !Files.isDirectory(report.getRepairedRoot())
                || report.getRepairedRoot().toAbsolutePath().normalize()
                        .equals(report.getProjectRoot().toAbsolutePath().normalize());

        VerificationEngine.VerificationResult ver = verifier.verify(report);
        sessionDAO.saveVerificationState(sessionId, report, ver, verificationDAO);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", ver.isFullyVerified() ? "SUCCESS" : "FAILED");
        result.put("sessionId", sessionId);
        result.put("repairedRoot", report.getRepairedRoot() != null ? report.getRepairedRoot().toString() : null);
        result.put("verified", ver.isFullyVerified());
        result.put("attemptedCount", report.countAttempted());
        result.put("appliedCount", report.countApplied());
        result.put("verifiedCount", report.countVerified());
        result.put("failedCount", report.countVerificationFailed());
        result.put("unverifiableCount", report.countUnverifiable());
        result.put("newlyIntroducedCompileErrors", ver.newlyIntroducedCompileErrors());
        result.put("newlyIntroducedTestFailures", ver.newlyIntroducedTestFailures());
        result.put("baselineCompared", ver.baselineCompared());
        result.put("compilationPassed", ver.compilationPassed());
        result.put("testsPassed", ver.testsPassed());
        result.put("testTotal", ver.testTotal());
        result.put("testFailed", ver.testFailed());
        result.put("details", ver.details());
        result.put("issueVerifications", ver.issueResults());

        resp.setStatus(missingOrInvalidRoot ? HttpServletResponse.SC_CONFLICT : HttpStatusCodeSafe(missingOrInvalidRoot));
        resp.getWriter().write(mapper.writeValueAsString(result));
    }

    private void handleGetReport(String reportId, HttpServletResponse resp) throws SQLException, IOException {
        handleGetScanById(reportId, resp);
    }

    @SuppressWarnings("unchecked")
    private Map<String, String> readJsonBody(HttpServletRequest req) {
        try (BufferedReader reader = req.getReader()) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
            if (sb.isEmpty()) return Map.of();
            return mapper.readValue(sb.toString(), Map.class);
        } catch (Exception e) {
            return Map.of();
        }
    }

    private static int HttpStatusCodeSafe(boolean conflict) {
        return conflict ? HttpServletResponse.SC_CONFLICT : HttpServletResponse.SC_OK;
    }

    private void sendError(HttpServletResponse resp, int status, String message) throws IOException {
        resp.setStatus(status);
        String safe = (message != null && !message.isBlank()) ? message : "Internal server error";
        resp.getWriter().write(mapper.writeValueAsString(Map.of("error", safe)));
    }

    @Override
    public void destroy() {
        getServletContext().log("AutoDebugRestServlet destroyed gracefully");
        super.destroy();
    }
}
