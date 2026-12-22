<%@ page language="java" contentType="text/html; charset=UTF-8" pageEncoding="UTF-8"%>
<%@ taglib prefix="c" uri="jakarta.tags.core" %>
<!DOCTYPE html>
<html lang="en">
<head>
    <meta charset="UTF-8">
    <title>AutoDebug — Scan Results & Repairs</title>
    <style>
        :root {
            --bg-dark: #0d1117;
            --bg-panel: #131a24;
            --bg-card: #1b2533;
            --accent-blue: #38bdf8;
            --accent-purple: #a78bfa;
            --text-primary: #f1f5f9;
            --text-secondary: #94a3b8;
            --border-color: #1e2d3f;
            --col-critical: #ef4444;
            --col-high: #f97316;
            --col-medium: #fbbf24;
            --col-low: #34d399;
            --col-info: #60a5fa;
            --btn-green: #22c55e;
        }
        body {
            font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
            background-color: var(--bg-dark);
            color: var(--text-primary);
            margin: 0;
            padding: 0;
        }
        .header {
            background-color: var(--bg-panel);
            border-bottom: 1px solid var(--border-color);
            padding: 16px 32px;
            display: flex;
            justify-content: space-between;
            align-items: center;
        }
        .header h1 { margin: 0; font-size: 20px; color: var(--accent-blue); }
        .nav-links a { color: var(--text-secondary); text-decoration: none; margin-left: 20px; font-size: 14px; }
        .nav-links a:hover, .nav-links a.active { color: var(--accent-blue); }
        .container { max-width: 1200px; margin: 30px auto; padding: 0 20px; }
        .card {
            background-color: var(--bg-card);
            border: 1px solid var(--border-color);
            border-radius: 8px;
            padding: 24px;
            margin-bottom: 24px;
        }
        .flex-between { display: flex; justify-content: space-between; align-items: center; }
        .stats-grid {
            display: grid;
            grid-template-columns: repeat(auto-fit, minmax(130px, 1fr));
            gap: 12px;
            margin-bottom: 20px;
        }
        .stat-box {
            background-color: var(--bg-panel);
            border: 1px solid var(--border-color);
            border-radius: 6px;
            padding: 12px;
            text-align: center;
        }
        .stat-val { font-size: 20px; font-weight: bold; margin-bottom: 4px; }
        .stat-lbl { font-size: 11px; color: var(--text-secondary); text-transform: uppercase; }
        table { width: 100%; border-collapse: collapse; margin-top: 14px; }
        th, td { text-align: left; padding: 12px; border-bottom: 1px solid var(--border-color); font-size: 13px; }
        th { color: var(--text-secondary); text-transform: uppercase; font-size: 11px; }
        tr:hover { background-color: #263d56; }
        .badge { padding: 3px 8px; border-radius: 4px; font-size: 11px; font-weight: bold; }
        .badge-CRITICAL { background-color: var(--col-critical); color: #fff; }
        .badge-HIGH { background-color: var(--col-high); color: #fff; }
        .badge-MEDIUM { background-color: var(--col-medium); color: #000; }
        .badge-LOW { background-color: var(--col-low); color: #000; }
        .badge-INFO { background-color: var(--col-info); color: #fff; }
        .badge-VERIFIED { background-color: #065f46; color: #6ee7b7; }
        .badge-FAILED { background-color: #7f1d1d; color: #fca5a5; }
        .badge-UNVERIFIABLE { background-color: #78350f; color: #fcd34d; }
        button, .btn {
            background-color: var(--accent-purple);
            color: #0d1117;
            border: none;
            border-radius: 6px;
            padding: 10px 20px;
            font-weight: bold;
            cursor: pointer;
            text-decoration: none;
            display: inline-block;
        }
        .alert { padding: 12px 16px; border-radius: 6px; margin-bottom: 20px; font-size: 14px; }
        .alert-success { background-color: #064e3b; color: #6ee7b7; border: 1px solid #059669; }
    </style>
</head>
<body>

<div class="header">
    <div>
        <h1>AutoDebug Web Console</h1>
        <small style="color: var(--text-secondary)">Scan Results for <strong>${report.projectName}</strong></small>
    </div>
    <div class="nav-links">
        <a href="${pageContext.request.contextPath}/dashboard">Dashboard</a>
        <a href="${pageContext.request.contextPath}/history">History</a>
        <a href="${pageContext.request.contextPath}/syllabus">Syllabus Guide</a>
    </div>
</div>

<div class="container">
    <c:if test="${not empty sessionScope.flashMessage}">
        <div class="alert alert-success">${sessionScope.flashMessage}</div>
        <c:remove var="flashMessage" scope="session" />
    </c:if>

    <!-- Top Summary & Action Card -->
    <div class="card">
        <div class="flex-between">
            <div>
                <h2 style="margin: 0; color: var(--accent-blue)">Project: ${report.projectName}</h2>
                <small style="color: var(--text-secondary)">Location: ${report.projectRoot}</small>
                <c:if test="${not empty report.repairedRoot}">
                    <br/><small style="color: var(--col-low)">Isolated Repaired Copy: ${report.repairedRoot}</small>
                </c:if>
            </div>
            <form action="${pageContext.request.contextPath}/repair" method="POST">
                <input type="hidden" name="sessionId" value="${sessionId}" />
                <button type="submit">🔧 Run Autonomous Auto-Repair & Verification</button>
            </form>
        </div>

        <div class="stats-grid" style="margin-top: 20px;">
            <div class="stat-box">
                <div class="stat-val" style="color: var(--accent-blue)">${report.totalIssues}</div>
                <div class="stat-lbl">Total Issues</div>
            </div>
            <div class="stat-box">
                <div class="stat-val" style="color: var(--accent-purple)">${report.filesScanned}</div>
                <div class="stat-lbl">Files Scanned</div>
            </div>
            <div class="stat-box">
                <div class="stat-val" style="color: var(--text-secondary)">${attemptedCount}</div>
                <div class="stat-lbl">Attempted</div>
            </div>
            <div class="stat-box">
                <div class="stat-val" style="color: var(--btn-green)">${appliedCount}</div>
                <div class="stat-lbl">Applied</div>
            </div>
            <div class="stat-box">
                <div class="stat-val" style="color: var(--col-low)">${verifiedCount}</div>
                <div class="stat-lbl">Verified</div>
            </div>
            <div class="stat-box">
                <div class="stat-val" style="color: var(--col-critical)">${failedCount}</div>
                <div class="stat-lbl">Failed</div>
            </div>
            <div class="stat-box">
                <div class="stat-val" style="color: var(--col-medium)">${unverifiableCount}</div>
                <div class="stat-lbl">Unverifiable</div>
            </div>
            <div class="stat-box">
                <div class="stat-val" style="color: #38bdf8">
                    <c:choose>
                        <c:when test="${not empty verification and verification.compilationPassed and verification.testsPassed}">
                            PASSED
                        </c:when>
                        <c:when test="${not empty verification}">
                            FAILED
                        </c:when>
                        <c:otherwise>
                            UNTESTED
                        </c:otherwise>
                    </c:choose>
                </div>
                <div class="stat-lbl">Verification</div>
            </div>
            <div class="stat-box">
                <div class="stat-val" style="color: var(--text-secondary)">${report.scanDurationMs}ms</div>
                <div class="stat-lbl">Scan Duration</div>
            </div>
        </div>
    </div>

    <!-- Issues Table Card -->
    <div class="card">
        <div class="flex-between">
            <h3 style="margin: 0; color: var(--text-primary)">Detected Code Issues</h3>
            <div>
                <a class="btn" style="padding: 4px 10px; font-size: 12px; background-color: var(--bg-panel); color: var(--text-primary); border: 1px solid var(--border-color);"
                   href="${pageContext.request.contextPath}/results?sessionId=${sessionId}&severity=ALL">All</a>
                <a class="btn" style="padding: 4px 10px; font-size: 12px; background-color: var(--col-critical); color: #fff;"
                   href="${pageContext.request.contextPath}/results?sessionId=${sessionId}&severity=CRITICAL">Critical</a>
                <a class="btn" style="padding: 4px 10px; font-size: 12px; background-color: var(--col-high); color: #fff;"
                   href="${pageContext.request.contextPath}/results?sessionId=${sessionId}&severity=HIGH">High</a>
                <a class="btn" style="padding: 4px 10px; font-size: 12px; background-color: var(--col-medium); color: #000;"
                   href="${pageContext.request.contextPath}/results?sessionId=${sessionId}&severity=MEDIUM">Medium</a>
            </div>
        </div>

        <table>
            <thead>
                <tr>
                    <th>Severity</th>
                    <th>Category</th>
                    <th>Description</th>
                    <th>File & Line</th>
                    <th>Suggested Fix</th>
                    <th>Repaired</th>
                    <th>Verified</th>
                </tr>
            </thead>
            <tbody>
                <c:forEach var="issue" items="${issues}">
                    <tr>
                        <td><span class="badge badge-${issue.severity}">${issue.severity}</span></td>
                        <td>${issue.category}</td>
                        <td>
                            <strong>${issue.description}</strong>
                            <br/><small style="color: var(--text-secondary); font-family: monospace;">ID: ${issue.id}</small>
                        </td>
                        <td style="font-family: monospace; font-size: 12px;">${issue.filePath}:${issue.lineNumber}</td>
                        <td style="color: var(--text-secondary); font-size: 12px;">${issue.suggestedFix}</td>
                        <td>
                            <c:choose>
                                <c:when test="${issue.repaired}">✅ Yes</c:when>
                                <c:otherwise>— No</c:otherwise>
                            </c:choose>
                        </td>
                        <td>
                            <span class="badge badge-${issue.verificationStatus}">${issue.verificationStatus}</span>
                            <c:if test="${not empty issue.verificationReason}">
                                <br/><small style="color: var(--text-secondary);">${issue.verificationReason}</small>
                            </c:if>
                        </td>
                    </tr>
                </c:forEach>
            </tbody>
        </table>
    </div>

    <c:if test="${not empty issueVerifications}">
        <div class="card">
            <h3 style="margin: 0 0 10px 0; color: var(--accent-blue)">Individual Verification Evidence</h3>
            <c:if test="${not empty verification}">
                <p style="color: var(--text-secondary); font-size: 12px; margin-top: 0;">${verification.details()}</p>
            </c:if>
            <table>
                <thead>
                    <tr>
                        <th>Issue ID</th>
                        <th>File &amp; Line</th>
                        <th>Strategy</th>
                        <th>Repair</th>
                        <th>Status</th>
                        <th>Reason</th>
                    </tr>
                </thead>
                <tbody>
                    <c:forEach var="vr" items="${issueVerifications}">
                        <tr>
                            <td style="font-family: monospace; font-size: 11px;">${vr.issueId()}</td>
                            <td style="font-family: monospace; font-size: 12px;">${vr.filePath()}:${vr.lineNumber()}</td>
                            <td>${vr.repairStrategy()}</td>
                            <td>${vr.repairStatus()}</td>
                            <td><span class="badge badge-${vr.status()}">${vr.status()}</span></td>
                            <td style="font-size: 12px; color: var(--text-secondary);">${vr.reason()}</td>
                        </tr>
                    </c:forEach>
                </tbody>
            </table>
        </div>
    </c:if>
</div>

</body>
</html>

