package com.autodebug.net;

import com.autodebug.database.BugIssueDAO;
import com.autodebug.database.DatabaseManager;
import com.autodebug.database.ScanSessionDAO;
import com.autodebug.database.VerificationDAO;
import com.autodebug.model.BugIssue;
import com.autodebug.model.BugReport;
import com.autodebug.model.RepairVerificationResult;
import com.autodebug.repair.DefaultRepairEngine;
import com.autodebug.repair.RepairEngine;
import com.autodebug.report.BugReportExporter;
import com.autodebug.scanner.BasicProjectScanner;
import com.autodebug.scanner.ProjectScanner.ScanException;
import com.autodebug.verifier.DefaultVerificationEngine;
import com.autodebug.verifier.VerificationEngine;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Section C Part 2: Multi-threaded Client-Server Architecture using {@link ServerSocket} and {@link Socket}.
 *
 * <p>Listens for client connections on a configured TCP port, spawning worker threads
 * to execute remote scan, query, repair, and verification requests over a request-response protocol.
 */
public class AutoDebugServer implements Runnable {

    private final int port;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private ServerSocket serverSocket;
    private ExecutorService threadPool;
    private final List<ClientHandler> activeClients = new CopyOnWriteArrayList<>();

    // Shared backend engines
    final ScanSessionDAO sessionDAO = new ScanSessionDAO();
    final BugIssueDAO bugIssueDAO = new BugIssueDAO();
    final VerificationDAO verificationDAO = new VerificationDAO();
    final RepairEngine repairEngine = new DefaultRepairEngine();
    final VerificationEngine verifier = new DefaultVerificationEngine();

    public AutoDebugServer(int port) {
        this.port = port;
    }

    public void start() throws IOException {
        serverSocket = new ServerSocket(port);
        threadPool = Executors.newCachedThreadPool();
        running.set(true);
        Thread serverThread = new Thread(this, "AutoDebugServer-Main");
        serverThread.setDaemon(true);
        serverThread.start();
    }

    public int getBoundPort() {
        return serverSocket != null ? serverSocket.getLocalPort() : port;
    }

    public boolean isRunning() {
        return running.get() && serverSocket != null && !serverSocket.isClosed();
    }

    @Override
    public void run() {
        while (running.get()) {
            try {
                Socket clientSocket = serverSocket.accept();
                ClientHandler handler = new ClientHandler(clientSocket, this);
                activeClients.add(handler);
                threadPool.submit(handler);
            } catch (IOException e) {
                if (!running.get()) {
                    break; // Expected on shutdown
                }
            }
        }
    }

    public void stop() {
        running.set(false);
        try {
            if (serverSocket != null && !serverSocket.isClosed()) {
                serverSocket.close();
            }
        } catch (IOException ignored) {}

        for (ClientHandler handler : activeClients) {
            handler.close();
        }
        activeClients.clear();

        if (threadPool != null && !threadPool.isShutdown()) {
            threadPool.shutdownNow();
        }
    }

    public int getActiveClientCount() {
        return activeClients.size();
    }

    void removeClient(ClientHandler handler) {
        activeClients.remove(handler);
    }

    /**
     * Worker thread handling communication with an individual connected socket client.
     */
    static class ClientHandler implements Runnable {

        private final Socket socket;
        private final AutoDebugServer server;
        private PrintWriter out;
        private BufferedReader in;

        public ClientHandler(Socket socket, AutoDebugServer server) {
            this.socket = socket;
            this.server = server;
        }

        @Override
        public void run() {
            try {
                in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                out = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.UTF_8);

                out.println("200 AutoDebug Server Ready (version 1.0.0)");

                String line;
                while ((line = in.readLine()) != null) {
                    String trimmed = line.trim();
                    if (trimmed.isEmpty()) {
                        continue;
                    }
                    if ("QUIT".equalsIgnoreCase(trimmed)) {
                        out.println("200 Goodbye");
                        break;
                    }
                    handleCommand(trimmed);
                }
            } catch (IOException ignored) {
            } finally {
                close();
                server.removeClient(this);
            }
        }

        private void handleCommand(String line) {
            String[] parts = line.split("\\s+", 2);
            String command = parts[0].toUpperCase();
            String argument = parts.length > 1 ? parts[1].trim() : "";

            switch (command) {
                case "PING" -> out.println("PONG");
                case "STATUS" -> {
                    boolean dbConnected = DatabaseManager.getInstance().checkStatus().connected();
                    out.println("200 STATUS Engine=1.0.0 ActiveClients=" + server.getActiveClientCount()
                            + " DB=" + (dbConnected ? "Connected" : "Disconnected"));
                }
                case "HELP" -> out.println("200 COMMANDS: PING, STATUS, SCAN <path>, GET_SCAN_HISTORY, GET_ISSUES <sessionId>, GET_REPORT <sessionId>, GET_VERIFICATIONS <sessionId>, REPAIR <sessionId>, VERIFY <sessionId>, EXPORT_REPORT <sessionId> <outputPath>, HELP, QUIT");
                case "SCAN" -> executeScan(argument);
                case "GET_SCAN_HISTORY", "HISTORY" -> executeGetScanHistory();
                case "GET_ISSUES", "ISSUES" -> executeGetIssues(argument);
                case "GET_REPORT" -> executeGetReport(argument);
                case "GET_VERIFICATIONS", "VERIFICATIONS" -> executeGetVerifications(argument);
                case "REPAIR" -> executeRepair(argument);
                case "VERIFY" -> executeVerify(argument);
                case "EXPORT_REPORT" -> executeExportReport(argument);
                default -> out.println("400 UNKNOWN_COMMAND " + sanitize(command));
            }
        }

        private void executeScan(String pathStr) {
            if (pathStr.isEmpty()) {
                out.println("400 MISSING_ARGUMENT Expected project path");
                return;
            }
            Path path = Path.of(pathStr);
            if (!Files.exists(path) || !Files.isDirectory(path)) {
                out.println("404 DIRECTORY_NOT_FOUND " + pathStr);
                return;
            }

            try {
                BasicProjectScanner scanner = new BasicProjectScanner();
                BugReport report = scanner.scan(path, (currentFile, done, total) -> {});

                // Persist scan session via JDBC
                String sessionId = server.sessionDAO.saveBugReport(report);
                out.println("200 SCAN_COMPLETE SessionId=" + sessionId + " Files=" + report.getFilesScanned() + " Issues=" + report.getTotalIssues());
            } catch (SQLException | ScanException e) {
                out.println("500 SCAN_ERROR " + e.getMessage());
            }
        }

        private void executeGetScanHistory() {
            try {
                List<ScanSessionDAO.SessionSummary> sessions = server.sessionDAO.getRecentSessions(20);
                StringBuilder sb = new StringBuilder("200 SCAN_HISTORY Total=").append(sessions.size()).append(" [");
                for (int i = 0; i < sessions.size(); i++) {
                    ScanSessionDAO.SessionSummary s = sessions.get(i);
                    sb.append(s.id()).append(": ").append(s.projectName()).append(" (")
                      .append(s.totalIssues()).append(" issues, ").append(s.filesScanned()).append(" files)");
                    if (i < sessions.size() - 1) {
                        sb.append(" | ");
                    }
                }
                sb.append("]");
                out.println(sb);
            } catch (SQLException e) {
                out.println("500 DATABASE_ERROR " + e.getMessage());
            }
        }

        private void executeGetIssues(String sessionId) {
            if (sessionId.isEmpty()) {
                out.println("400 MISSING_ARGUMENT Expected sessionId");
                return;
            }
            try {
                List<BugIssue> issues = server.bugIssueDAO.findBySessionId(sessionId);
                List<RepairVerificationResult> verifications = server.verificationDAO.findIssueVerificationsBySessionId(sessionId);
                java.util.Map<String, RepairVerificationResult> verByIssue = new java.util.HashMap<>();
                for (RepairVerificationResult v : verifications) {
                    verByIssue.put(v.issueId(), v);
                }
                StringBuilder sb = new StringBuilder("200 ISSUES Total=").append(issues.size()).append(" [");
                for (int i = 0; i < issues.size(); i++) {
                    BugIssue bi = issues.get(i);
                    RepairVerificationResult v = verByIssue.get(bi.getId());
                    String strategy = v != null && v.repairStrategy() != null ? v.repairStrategy() : "NONE";
                    String status = v != null ? v.status().name() : bi.getVerificationStatus().name();
                    sb.append(bi.getId()).append(" ")
                      .append(bi.getCategory()).append("@line").append(bi.getLineNumber())
                      .append(" Strategy=").append(strategy)
                      .append(" Repaired=").append(bi.isRepaired())
                      .append(" Status=").append(status)
                      .append(": ").append(sanitize(bi.getDescription()));
                    if (i < issues.size() - 1) {
                        sb.append(" | ");
                    }
                }
                sb.append("]");
                out.println(sb);
            } catch (SQLException e) {
                out.println("500 DATABASE_ERROR " + sanitize(e.getMessage()));
            }
        }

        private void executeGetVerifications(String sessionId) {
            if (sessionId.isEmpty()) {
                out.println("400 MISSING_ARGUMENT Expected sessionId");
                return;
            }
            try {
                List<RepairVerificationResult> results = server.verificationDAO.findIssueVerificationsBySessionId(sessionId);
                StringBuilder sb = new StringBuilder("200 VERIFICATIONS Total=").append(results.size()).append(" [");
                for (int i = 0; i < results.size(); i++) {
                    RepairVerificationResult r = results.get(i);
                    sb.append(r.issueId()).append(" ")
                      .append(sanitize(r.filePath())).append(":").append(r.lineNumber())
                      .append(" Strategy=").append(r.repairStrategy())
                      .append(" Status=").append(r.status())
                      .append(" Reason=").append(sanitize(r.reason()));
                    if (i < results.size() - 1) {
                        sb.append(" | ");
                    }
                }
                sb.append("]");
                out.println(sb);
            } catch (SQLException e) {
                out.println("500 DATABASE_ERROR " + sanitize(e.getMessage()));
            }
        }

        private void executeGetReport(String sessionId) {
            if (sessionId.isEmpty()) {
                out.println("400 MISSING_ARGUMENT Expected sessionId");
                return;
            }
            try {
                var reportOpt = server.sessionDAO.loadBugReport(sessionId);
                if (reportOpt.isEmpty()) {
                    out.println("404 REPORT_NOT_FOUND " + sessionId);
                } else {
                    BugReport report = reportOpt.get();
                    out.println("200 REPORT Project=" + sanitize(report.getProjectName())
                            + " Files=" + report.getFilesScanned()
                            + " Issues=" + report.getTotalIssues()
                            + " Applied=" + report.countApplied()
                            + " Verified=" + report.countVerified()
                            + " Failed=" + report.countVerificationFailed()
                            + " Unverifiable=" + report.countUnverifiable());
                }
            } catch (SQLException e) {
                out.println("500 DATABASE_ERROR " + e.getMessage());
            }
        }

        private void executeRepair(String sessionId) {
            if (sessionId.isEmpty()) {
                out.println("400 MISSING_ARGUMENT Expected sessionId");
                return;
            }
            try {
                var reportOpt = server.sessionDAO.loadBugReport(sessionId);
                if (reportOpt.isEmpty()) {
                    out.println("404 SESSION_NOT_FOUND " + sessionId);
                    return;
                }
                BugReport report = reportOpt.get();
                RepairEngine.RepairResult res = server.repairEngine.repair(report, null);
                server.sessionDAO.saveRepairState(sessionId, report);
                String repRoot = report.getRepairedRoot() != null ? report.getRepairedRoot().toString() : "NONE";
                out.println("200 REPAIR_COMPLETE SessionId=" + sessionId
                        + " Attempted=" + res.attempted()
                        + " Applied=" + res.applied()
                        + " Succeeded=" + res.succeeded()
                        + " Failed=" + res.failed()
                        + " RepairFailed=" + res.repairFailed()
                        + " Skipped=" + res.skipped()
                        + " RepairedRoot=" + sanitize(repRoot));
            } catch (Exception e) {
                out.println("500 REPAIR_ERROR " + sanitize(e.getMessage()));
            }
        }

        private void executeVerify(String sessionId) {
            if (sessionId.isEmpty()) {
                out.println("400 MISSING_ARGUMENT Expected sessionId");
                return;
            }
            try {
                var reportOpt = server.sessionDAO.loadBugReport(sessionId);
                if (reportOpt.isEmpty()) {
                    out.println("404 SESSION_NOT_FOUND " + sessionId);
                    return;
                }
                BugReport report = reportOpt.get();
                VerificationEngine.VerificationResult ver = server.verifier.verify(report);
                server.sessionDAO.saveVerificationState(sessionId, report, ver, server.verificationDAO);
                out.println("200 VERIFY_COMPLETE Verified=" + (ver.isFullyVerified() ? "PASSED" : "FAILED")
                        + " VerifiedCount=" + report.countVerified()
                        + " FailedCount=" + report.countVerificationFailed()
                        + " UnverifiableCount=" + report.countUnverifiable()
                        + " TestTotal=" + ver.testTotal()
                        + " TestFailed=" + ver.testFailed()
                        + " Compilation=" + (ver.compilationPassed() ? "Passed" : "Failed")
                        + " Tests=" + (ver.testsPassed() ? "Passed" : "Failed")
                        + " Details=" + sanitize(ver.details()));
            } catch (Exception e) {
                out.println("500 VERIFICATION_ERROR " + sanitize(e.getMessage()));
            }
        }

        private void executeExportReport(String args) {
            String[] tokens = args.split("\\s+", 2);
            if (tokens.length < 2) {
                out.println("400 MISSING_ARGUMENT Expected <sessionId> <outputPath>");
                return;
            }
            String sessionId = tokens[0].trim();
            Path outPath = Path.of(tokens[1].trim());
            try {
                var reportOpt = server.sessionDAO.loadBugReport(sessionId);
                if (reportOpt.isEmpty()) {
                    out.println("404 SESSION_NOT_FOUND " + sessionId);
                    return;
                }
                new BugReportExporter().export(reportOpt.get(), outPath);
                out.println("200 EXPORT_COMPLETE Path=" + outPath.toAbsolutePath());
            } catch (Exception e) {
                out.println("500 EXPORT_ERROR " + e.getMessage());
            }
        }

        private static String sanitize(String s) {
            if (s == null) return "";
            return s.replace("\r\n", " | ").replace('\n', ' ').replace('\r', ' ').trim();
        }

        public void close() {
            try {
                if (socket != null && !socket.isClosed()) {
                    socket.close();
                }
            } catch (IOException ignored) {}
        }
    }
}
