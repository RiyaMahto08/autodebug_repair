<%@ page language="java" contentType="text/html; charset=UTF-8" pageEncoding="UTF-8"%>
<%@ taglib prefix="c" uri="jakarta.tags.core" %>
<!DOCTYPE html>
<html lang="en">
<head>
    <meta charset="UTF-8">
    <title>AutoDebug Web Console — Dashboard</title>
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
            --btn-green: #22c55e;
            --btn-danger: #ef4444;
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
        .header h1 {
            margin: 0;
            font-size: 20px;
            color: var(--accent-blue);
        }
        .nav-links a {
            color: var(--text-secondary);
            text-decoration: none;
            margin-left: 20px;
            font-size: 14px;
        }
        .nav-links a:hover, .nav-links a.active {
            color: var(--accent-blue);
            font-weight: bold;
        }
        .container {
            max-width: 1200px;
            margin: 30px auto;
            padding: 0 20px;
        }
        .card {
            background-color: var(--bg-card);
            border: 1px solid var(--border-color);
            border-radius: 8px;
            padding: 24px;
            margin-bottom: 24px;
        }
        .card h2 {
            margin-top: 0;
            font-size: 16px;
            color: var(--accent-purple);
        }
        .form-row {
            display: flex;
            gap: 12px;
            margin-top: 14px;
        }
        input[type="text"] {
            flex-grow: 1;
            padding: 10px 14px;
            background-color: var(--bg-dark);
            border: 1px solid var(--border-color);
            border-radius: 6px;
            color: var(--text-primary);
            font-size: 14px;
        }
        button, .btn {
            background-color: var(--btn-green);
            color: #fff;
            border: none;
            border-radius: 6px;
            padding: 10px 20px;
            font-weight: bold;
            cursor: pointer;
            text-decoration: none;
            display: inline-block;
        }
        button:hover, .btn:hover {
            opacity: 0.9;
        }
        .btn-purple { background-color: var(--accent-purple); color: #000; }
        .alert {
            padding: 12px 16px;
            border-radius: 6px;
            margin-bottom: 20px;
            font-size: 14px;
        }
        .alert-success { background-color: #064e3b; color: #6ee7b7; border: 1px solid #059669; }
        .alert-error { background-color: #7f1d1d; color: #fca5a5; border: 1px solid #dc2626; }
        table {
            width: 100%;
            border-collapse: collapse;
            margin-top: 12px;
        }
        th, td {
            text-align: left;
            padding: 12px;
            border-bottom: 1px solid var(--border-color);
            font-size: 13px;
        }
        th {
            color: var(--text-secondary);
            text-transform: uppercase;
            font-size: 11px;
        }
        tr:hover {
            background-color: #263d56;
        }
        .badge {
            padding: 4px 8px;
            border-radius: 4px;
            font-size: 11px;
            font-weight: bold;
        }
        .badge-info { background-color: #1e3a8a; color: #93c5fd; }
    </style>
</head>
<body>

<div class="header">
    <div>
        <h1>AutoDebug Web Console</h1>
        <small style="color: var(--text-secondary)">Autonomous Software Debugging & Repair Engine — Servlet/JSP MVC View</small>
    </div>
    <div class="nav-links">
        <a href="${pageContext.request.contextPath}/dashboard" class="active">Dashboard</a>
        <a href="${pageContext.request.contextPath}/history">History</a>
        <a href="${pageContext.request.contextPath}/syllabus">Syllabus Guide</a>
        <a href="${pageContext.request.contextPath}/api/health" target="_blank">REST API</a>
    </div>
</div>

<div class="container">
    <c:if test="${not empty sessionScope.flashMessage}">
        <div class="alert alert-success">${sessionScope.flashMessage}</div>
        <c:remove var="flashMessage" scope="session" />
    </c:if>

    <c:if test="${not empty errorMessage}">
        <div class="alert alert-error">${errorMessage}</div>
    </c:if>

    <!-- Scan Form Card -->
    <div class="card">
        <h2>▶ Autonomous Project Scan</h2>
        <p style="color: var(--text-secondary); font-size: 13px;">
            Enter an absolute directory path to scan with the autonomous AST bug detectors and Maven compiler checks.
        </p>
        <form action="${pageContext.request.contextPath}/scan" method="POST">
            <div class="form-row">
                <input type="text" name="projectPath" placeholder="Enter absolute path to a Java/Maven project (e.g. C:\path\to\project)" required />
                <button type="submit">Run Autonomous Scan</button>
            </div>
        </form>
    </div>

    <!-- Recent Scans Card -->
    <div class="card">
        <h2>🗄 Recent Scan Sessions (H2 Database / JDBC)</h2>
        <table>
            <thead>
                <tr>
                    <th>Project Name</th>
                    <th>Scanned At</th>
                    <th>Files</th>
                    <th>Issues Found</th>
                    <th>Duration</th>
                    <th>Actions</th>
                </tr>
            </thead>
            <tbody>
                <c:choose>
                    <c:when test="${not empty recentScans}">
                        <c:forEach var="s" items="${recentScans}">
                            <tr>
                                <td><strong>${s.projectName()}</strong></td>
                                <td>${s.scannedAt()}</td>
                                <td>${s.filesScanned()}</td>
                                <td><span class="badge badge-info">${s.totalIssues()} Issues</span></td>
                                <td>${s.scanDurationMs()} ms</td>
                                <td>
                                    <a class="btn" style="padding: 4px 10px; font-size: 12px;"
                                       href="${pageContext.request.contextPath}/results?sessionId=${s.id()}">View Results</a>
                                </td>
                            </tr>
                        </c:forEach>
                    </c:when>
                    <c:otherwise>
                        <tr>
                            <td colspan="6" style="text-align: center; color: var(--text-secondary); padding: 24px;">
                                No scan sessions recorded in database yet. Run a scan above to populate!
                            </td>
                        </tr>
                    </c:otherwise>
                </c:choose>
            </tbody>
        </table>
    </div>
</div>

</body>
</html>

