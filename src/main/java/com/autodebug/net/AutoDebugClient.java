package com.autodebug.net;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Section C Part 2: TCP Client using {@link Socket} for remote communication with {@link AutoDebugServer}.
 */
public class AutoDebugClient implements Closeable {

    private final String host;
    private final int port;
    private Socket socket;
    private PrintWriter out;
    private BufferedReader in;
    private String serverGreeting;

    public AutoDebugClient(String host, int port) {
        this.host = Objects.requireNonNull(host, "host cannot be null");
        this.port = port;
    }

    public void connect() throws IOException {
        this.socket = new Socket(host, port);
        this.socket.setSoTimeout(60000); // 60s socket timeout to allow background scans
        this.out = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.UTF_8);
        this.in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        this.serverGreeting = in.readLine();
    }

    public boolean isConnected() {
        return socket != null && socket.isConnected() && !socket.isClosed();
    }

    public String getServerGreeting() {
        return serverGreeting;
    }

    public synchronized String sendCommand(String command) throws IOException {
        if (socket == null || socket.isClosed()) {
            throw new IOException("Socket is not connected");
        }
        out.println(command);
        return in.readLine();
    }

    public String ping() throws IOException {
        return sendCommand("PING");
    }

    public String getStatus() throws IOException {
        return sendCommand("STATUS");
    }

    public String getHelp() throws IOException {
        return sendCommand("HELP");
    }

    public String requestScan(String projectPath) throws IOException {
        return sendCommand("SCAN " + projectPath);
    }

    public String getScanHistory() throws IOException {
        return sendCommand("GET_SCAN_HISTORY");
    }

    public String getIssues(String sessionId) throws IOException {
        return sendCommand("GET_ISSUES " + sessionId);
    }

    public String getVerifications(String sessionId) throws IOException {
        return sendCommand("GET_VERIFICATIONS " + sessionId);
    }

    public String requestReport(String sessionId) throws IOException {
        return sendCommand("GET_REPORT " + sessionId);
    }

    public String requestRepair(String sessionId) throws IOException {
        return sendCommand("REPAIR " + sessionId);
    }

    public String requestVerify(String sessionId) throws IOException {
        return sendCommand("VERIFY " + sessionId);
    }

    public String exportReport(String sessionId, String outputPath) throws IOException {
        return sendCommand("EXPORT_REPORT " + sessionId + " " + outputPath);
    }

    @Override
    public void close() {
        try {
            if (out != null) {
                out.println("QUIT");
            }
        } catch (Exception ignored) {}
        try {
            if (socket != null && !socket.isClosed()) {
                socket.close();
            }
        } catch (IOException ignored) {}
    }
}
