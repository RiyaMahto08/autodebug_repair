package com.autodebug.web.spring;

import com.autodebug.database.BugIssueDAO;
import com.autodebug.database.DatabaseManager;
import com.autodebug.database.ScanSessionDAO;
import com.autodebug.database.VerificationDAO;
import com.autodebug.entity.BugIssueEntity;
import com.autodebug.entity.ProjectEntity;
import com.autodebug.entity.ScanSessionEntity;
import com.autodebug.model.BugIssue;
import com.autodebug.model.BugReport;
import com.autodebug.repair.DefaultRepairEngine;
import com.autodebug.repair.RepairEngine;
import com.autodebug.report.ReportSummaryHelper;
import com.autodebug.repository.BugIssueRepository;
import com.autodebug.repository.ProjectRepository;
import com.autodebug.repository.ScanSessionRepository;
import com.autodebug.scanner.BasicProjectScanner;
import com.autodebug.verifier.DefaultVerificationEngine;
import com.autodebug.verifier.VerificationEngine;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Instant;
import java.util.*;

@RestController
@RequestMapping("/api")
public class AutoDebugApiController {

    private final ProjectRepository projectRepo;
    private final ScanSessionRepository sessionRepo;
    private final BugIssueRepository issueRepo;
    private final ScanSessionDAO sessionDAO = new ScanSessionDAO();
    private final BugIssueDAO bugIssueDAO = new BugIssueDAO();
    private final VerificationDAO verificationDAO = new VerificationDAO();
    private final BasicProjectScanner scanner = new BasicProjectScanner();
    private final RepairEngine repairEngine = new DefaultRepairEngine();
    private final VerificationEngine verifier = new DefaultVerificationEngine();

    public AutoDebugApiController(ProjectRepository projectRepo,
                                  ScanSessionRepository sessionRepo,
                                  BugIssueRepository issueRepo) {
        this.projectRepo = projectRepo;
        this.sessionRepo = sessionRepo;
        this.issueRepo = issueRepo;
    }

    @GetMapping(value = {"/health", "/status"})
    public Map<String, Object> health() {
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("status", "UP");
        res.put("service", "AutoDebug Engine");
        res.put("version", "1.0.0");
        res.put("timestamp", Instant.now().toString());
        res.put("databaseConnected", DatabaseManager.getInstance().checkStatus().connected());
        return res;
    }

    @GetMapping("/projects")
    public List<ProjectEntity> getProjects() {
        return projectRepo.findAll();
    }

    @PostMapping("/projects")
    public ResponseEntity<ProjectEntity> registerProject(@RequestBody Map<String, String> payload) {
        String name = payload.get("name");
        String path = payload.get("path");
        if (name == null || path == null || name.isBlank() || path.isBlank()) {
            return ResponseEntity.badRequest().build();
        }
        String id = UUID.nameUUIDFromBytes(path.getBytes()).toString();
        ProjectEntity p = new ProjectEntity(id, name, path, Instant.now());
        return ResponseEntity.status(HttpStatus.CREATED).body(projectRepo.save(p));
    }

    @GetMapping(value = {"/scans", "/sessions"})
    public List<ScanSessionEntity> getSessions() {
        return sessionRepo.findRecentSessions();
    }

    @GetMapping("/scans/{id}")
    public ResponseEntity<Map<String, Object>> getScanById(@PathVariable String id) {
        try {
            Optional<BugReport> reportOpt = sessionDAO.loadBugReport(id);
            if (reportOpt.isEmpty()) {
                return ResponseEntity.notFound().build();
            }
            BugReport report = reportOpt.get();
            Map<String, Object> data = ReportSummaryHelper.buildScanPayload(id, report);
            verificationDAO.findBySessionId(id).ifPresent(v -> data.put("verification", v));
            return ResponseEntity.ok(data);
        } catch (SQLException e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", e.getMessage() != null ? e.getMessage() : "Database error"));
        }
    }

    @GetMapping("/issues/{sessionId}")
    public List<BugIssueEntity> getIssuesBySession(@PathVariable String sessionId) {
        return issueRepo.findBySessionIdOrderByLineNumberAsc(sessionId);
    }

    @GetMapping("/issues/detail/{issueId}")
    public ResponseEntity<?> getIssueById(@PathVariable String issueId) {
        try {
            Optional<BugIssue> issueOpt = bugIssueDAO.findById(issueId);
            return issueOpt.<ResponseEntity<?>>map(ResponseEntity::ok)
                    .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND)
                            .body(Map.of("error", "Issue not found: " + issueId)));
        } catch (SQLException e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", e.getMessage() != null ? e.getMessage() : "Database error"));
        }
    }

    @GetMapping("/verifications/{sessionId}")
    public ResponseEntity<?> getVerificationsBySession(@PathVariable String sessionId) {
        try {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("sessionId", sessionId);
            data.put("summary", verificationDAO.findBySessionId(sessionId).orElse(null));
            data.put("issueVerifications", verificationDAO.findIssueVerificationsBySessionId(sessionId));
            return ResponseEntity.ok(data);
        } catch (SQLException e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", e.getMessage() != null ? e.getMessage() : "Database error"));
        }
    }

    @PostMapping("/scan")
    public ResponseEntity<Map<String, Object>> triggerScan(@RequestBody Map<String, String> payload) {
        String pathStr = payload.get("projectPath");
        if (pathStr == null || pathStr.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "projectPath is required"));
        }

        Path target = Path.of(pathStr);
        if (!Files.exists(target) || !Files.isDirectory(target)) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("error", "Directory not found: " + pathStr));
        }

        try {
            BugReport report = scanner.scan(target, (file, done, total) -> {});

            // Persist project, single scan session, and all issues atomically with one consistent session UUID
            String sessionId = sessionDAO.saveBugReport(report);

            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("sessionId", sessionId);
            resp.put("projectName", report.getProjectName());
            resp.put("filesScanned", report.getFilesScanned());
            resp.put("totalIssues", report.getTotalIssues());
            resp.put("scanDurationMs", report.getScanDurationMs());
            return ResponseEntity.status(HttpStatus.CREATED).body(resp);

        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()));
        }
    }

    @PostMapping("/repair/{sessionId}")
    public ResponseEntity<Map<String, Object>> repairSession(@PathVariable String sessionId) {
        try {
            Optional<BugReport> reportOpt = sessionDAO.loadBugReport(sessionId);
            if (reportOpt.isEmpty()) {
                return ResponseEntity.notFound().build();
            }
            BugReport report = reportOpt.get();
            RepairEngine.RepairResult res = repairEngine.repair(report, null);
            sessionDAO.saveRepairState(sessionId, report);

            Map<String, Object> m = new LinkedHashMap<>();
            boolean ok = report.getRepairedRoot() != null;
            m.put("status", ok ? "SUCCESS" : "FAILED");
            m.put("sessionId", sessionId);
            m.put("attempted", res.attempted());
            m.put("applied", res.applied());
            m.put("succeeded", res.succeeded());
            m.put("failed", res.failed());
            m.put("repairFailed", res.repairFailed());
            m.put("skipped", res.skipped());
            m.put("repairedRoot", report.getRepairedRoot() != null ? report.getRepairedRoot().toString() : null);
            m.put("appliedChangesCount", report.getAppliedChanges().size());
            m.put("appliedChanges", report.getAppliedChanges());
            return ResponseEntity.status(ok ? HttpStatus.OK : HttpStatus.INTERNAL_SERVER_ERROR).body(m);
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()));
        }
    }

    @PostMapping("/verify/{sessionId}")
    public ResponseEntity<Map<String, Object>> verifySession(@PathVariable String sessionId) {
        try {
            Optional<BugReport> reportOpt = sessionDAO.loadBugReport(sessionId);
            if (reportOpt.isEmpty()) {
                return ResponseEntity.notFound().build();
            }
            BugReport report = reportOpt.get();
            boolean missingOrInvalidRoot = report.getRepairedRoot() == null
                    || !Files.isDirectory(report.getRepairedRoot())
                    || report.getRepairedRoot().toAbsolutePath().normalize()
                            .equals(report.getProjectRoot().toAbsolutePath().normalize());

            VerificationEngine.VerificationResult ver = verifier.verify(report);
            sessionDAO.saveVerificationState(sessionId, report, ver, verificationDAO);

            Map<String, Object> m = new LinkedHashMap<>();
            m.put("status", ver.isFullyVerified() ? "SUCCESS" : "FAILED");
            m.put("sessionId", sessionId);
            m.put("repairedRoot", report.getRepairedRoot() != null ? report.getRepairedRoot().toString() : null);
            m.put("verified", ver.isFullyVerified());
            m.put("attemptedCount", report.countAttempted());
            m.put("appliedCount", report.countApplied());
            m.put("verifiedCount", report.countVerified());
            m.put("failedCount", report.countVerificationFailed());
            m.put("unverifiableCount", report.countUnverifiable());
            m.put("newlyIntroducedCompileErrors", ver.newlyIntroducedCompileErrors());
            m.put("newlyIntroducedTestFailures", ver.newlyIntroducedTestFailures());
            m.put("baselineCompared", ver.baselineCompared());
            m.put("compilationPassed", ver.compilationPassed());
            m.put("testsPassed", ver.testsPassed());
            m.put("testTotal", ver.testTotal());
            m.put("testFailed", ver.testFailed());
            m.put("details", ver.details());
            m.put("issueVerifications", ver.issueResults());
            return ResponseEntity.status(missingOrInvalidRoot ? HttpStatus.CONFLICT : HttpStatus.OK).body(m);
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()));
        }
    }
}
