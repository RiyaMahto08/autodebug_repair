package com.autodebug.web.servlet;

import com.autodebug.database.ScanSessionDAO;
import com.autodebug.database.VerificationDAO;
import com.autodebug.model.BugReport;
import com.autodebug.repair.DefaultRepairEngine;
import com.autodebug.repair.RepairEngine;
import com.autodebug.verifier.DefaultVerificationEngine;
import com.autodebug.verifier.VerificationEngine;
import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.Optional;

/**
 * Section D Part 1: Web endpoint executing automated repair and verification.
 */
@WebServlet(name = "RepairServlet", urlPatterns = {"/repair"})
public class RepairServlet extends HttpServlet {

    private final ScanSessionDAO sessionDAO = new ScanSessionDAO();
    private final VerificationDAO verificationDAO = new VerificationDAO();
    private final RepairEngine repairEngine = new DefaultRepairEngine();
    private final VerificationEngine verifier = new DefaultVerificationEngine();

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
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

            // Run isolated auto-repair and persist repair state
            RepairEngine.RepairResult repairResult = repairEngine.repair(report, null);
            sessionDAO.saveRepairState(sessionId, report);

            // Run compilation & test verification and persist verification state
            VerificationEngine.VerificationResult verResult = verifier.verify(report);
            sessionDAO.saveVerificationState(sessionId, report, verResult, verificationDAO);

            HttpSession session = req.getSession(true);
            session.setAttribute("flashMessage", String.format(
                    "Auto-Repair completed! Attempted: %d | Applied: %d | Verified: %d | Failed: %d | Unverifiable: %d | %s",
                    repairResult.attempted(),
                    repairResult.applied(),
                    report.countVerified(),
                    report.countVerificationFailed(),
                    report.countUnverifiable(),
                    verResult.details()
            ));

            resp.sendRedirect(req.getContextPath() + "/results?sessionId="
                    + URLEncoder.encode(sessionId, StandardCharsets.UTF_8));

        } catch (SQLException e) {
            String err = URLEncoder.encode(e.getMessage() != null ? e.getMessage() : "Database error",
                    StandardCharsets.UTF_8);
            resp.sendRedirect(req.getContextPath() + "/results?sessionId="
                    + URLEncoder.encode(sessionId, StandardCharsets.UTF_8) + "&error=" + err);
        }
    }
}

