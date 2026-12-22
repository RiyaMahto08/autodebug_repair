package com.autodebug.web.servlet;

import com.autodebug.database.BugIssueDAO;
import com.autodebug.database.ScanSessionDAO;
import com.autodebug.database.VerificationDAO;
import com.autodebug.model.BugIssue;
import com.autodebug.model.BugReport;
import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

/**
 * Section D Part 1: Serves scan results and filtered issues using MVC architecture.
 */
@WebServlet(name = "ScanResultsServlet", urlPatterns = {"/results"})
public class ScanResultsServlet extends HttpServlet {

    private final ScanSessionDAO sessionDAO = new ScanSessionDAO();
    private final BugIssueDAO bugIssueDAO = new BugIssueDAO();
    private final VerificationDAO verificationDAO = new VerificationDAO();

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        String sessionId = req.getParameter("sessionId");
        if (sessionId == null || sessionId.trim().isEmpty()) {
            resp.sendRedirect(req.getContextPath() + "/dashboard");
            return;
        }

        try {
            Optional<BugReport> reportOpt = sessionDAO.loadBugReport(sessionId);
            if (reportOpt.isEmpty()) {
                resp.sendRedirect(req.getContextPath() + "/dashboard?error=SessionNotFound");
                return;
            }

            BugReport report = reportOpt.get();
            List<BugIssue> issues = report.getIssues();

            // Severity filtering
            String sevParam = req.getParameter("severity");
            if (sevParam != null && !sevParam.equalsIgnoreCase("ALL")) {
                try {
                    BugIssue.Severity targetSev = BugIssue.Severity.valueOf(sevParam.toUpperCase());
                    issues = issues.stream().filter(i -> i.getSeverity() == targetSev).toList();
                } catch (IllegalArgumentException ignored) {}
            }

            // Retrieve verification record if exists
            var verOpt = verificationDAO.findBySessionId(sessionId);

            req.setAttribute("sessionId", sessionId);
            req.setAttribute("report", report);
            req.setAttribute("issues", issues);
            req.setAttribute("verification", verOpt.orElse(null));
            req.setAttribute("issueVerifications", report.getIssueVerifications());
            req.setAttribute("attemptedCount", report.countAttempted());
            req.setAttribute("appliedCount", report.countApplied());
            req.setAttribute("verifiedCount", report.countVerified());
            req.setAttribute("failedCount", report.countVerificationFailed());
            req.setAttribute("unverifiableCount", report.countUnverifiable());
            req.setAttribute("activeTab", "results");

            req.getRequestDispatcher("/WEB-INF/jsp/scan-results.jsp").forward(req, resp);

        } catch (SQLException e) {
            req.setAttribute("errorMessage", "Database error: " + e.getMessage());
            req.getRequestDispatcher("/WEB-INF/jsp/dashboard.jsp").forward(req, resp);
        }
    }
}

