package com.autodebug.web.servlet;

import com.autodebug.database.ScanSessionDAO;
import com.autodebug.database.VerificationDAO;
import com.autodebug.model.BugReport;
import com.autodebug.report.ReportSummaryHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.io.PrintWriter;
import java.sql.SQLException;
import java.util.Map;
import java.util.Optional;

/**
 * Low-level Servlet demonstrating direct HTTP response streaming,
 * JSON content-type negotiation, and safe Jackson serialization.
 */
@WebServlet(name = "ApiServlet", urlPatterns = {"/api-servlet/report"})
public class ApiServlet extends HttpServlet {

    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private final ScanSessionDAO sessionDAO = new ScanSessionDAO();
    private final VerificationDAO verificationDAO = new VerificationDAO();

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String sessionId = req.getParameter("sessionId");
        resp.setContentType("application/json; charset=UTF-8");

        PrintWriter out = resp.getWriter();
        if (sessionId == null || sessionId.trim().isEmpty()) {
            resp.setStatus(HttpServletResponse.SC_BAD_REQUEST);
            out.write(mapper.writeValueAsString(Map.of("error", "Missing sessionId parameter")));
            return;
        }

        try {
            Optional<BugReport> reportOpt = sessionDAO.loadBugReport(sessionId);
            if (reportOpt.isEmpty()) {
                resp.setStatus(HttpServletResponse.SC_NOT_FOUND);
                out.write(mapper.writeValueAsString(Map.of("error", "Session not found")));
                return;
            }

            BugReport report = reportOpt.get();
            Map<String, Object> payload = ReportSummaryHelper.buildScanPayload(sessionId, report);
            verificationDAO.findBySessionId(sessionId).ifPresent(v -> payload.put("verification", v));

            resp.setStatus(HttpServletResponse.SC_OK);
            out.write(mapper.writeValueAsString(payload));

        } catch (SQLException e) {
            resp.setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
            String msg = e.getMessage() != null ? e.getMessage() : "Database error";
            out.write(mapper.writeValueAsString(Map.of("error", msg)));
        }
    }
}
