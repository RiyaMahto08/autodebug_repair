package com.autodebug.net;

import com.autodebug.TestSampleProject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests verifying Section C Part 2: Networking Concepts:
 * ServerSocket, Socket, multi-threading, InetAddress, and NetworkHealthChecker.
 */
class NetworkingTest {

    private AutoDebugServer server;
    private int dynamicPort;

    @BeforeEach
    void setUp() throws IOException {
        // Find an open port by opening and closing an ephemeral ServerSocket
        try (ServerSocket s = new ServerSocket(0)) {
            dynamicPort = s.getLocalPort();
        }
        server = new AutoDebugServer(dynamicPort);
        server.start();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    @DisplayName("InetAddress: NetworkUtils resolves localhost and IP addresses")
    void testNetworkUtilsInetAddress() throws Exception {
        InetAddress local = NetworkUtils.resolveHost("localhost");
        assertNotNull(local);
        assertTrue(local.isLoopbackAddress() || local.getHostAddress().startsWith("127."));

        String ip = NetworkUtils.getLocalHostAddress();
        assertNotNull(ip);
        assertFalse(ip.isEmpty());

        String hostName = NetworkUtils.getLocalHostName();
        assertNotNull(hostName);
        assertFalse(hostName.isEmpty());
    }

    @Test
    @DisplayName("ServerSocket & Socket: Client connects, sends PING, STATUS, HELP, and QUIT")
    void testClientServerProtocol() throws IOException {
        try (AutoDebugClient client = new AutoDebugClient("127.0.0.1", dynamicPort)) {
            client.connect();
            assertNotNull(client.getServerGreeting());
            assertTrue(client.getServerGreeting().contains("AutoDebug Server Ready"));

            String pingResponse = client.ping();
            assertEquals("PONG", pingResponse);

            String statusResponse = client.getStatus();
            assertTrue(statusResponse.contains("200 STATUS"));
            assertTrue(statusResponse.contains("Engine=1.0.0"));

            String helpResponse = client.getHelp();
            assertTrue(helpResponse.contains("200 COMMANDS"));
        }
    }

    @Test
    @DisplayName("Client-Server: Remote SCAN and GET_REPORT over TCP Socket")
    void testRemoteScanAndReport(@TempDir Path tempParent) throws IOException {
        try (AutoDebugClient client = new AutoDebugClient("127.0.0.1", dynamicPort)) {
            client.connect();

            // Scan sample project
            Path demoPath = TestSampleProject.create(tempParent);
            String scanResponse = client.requestScan(demoPath.toString());
            assertNotNull(scanResponse);
            assertTrue(scanResponse.startsWith("200 SCAN_COMPLETE"), "Expected SCAN_COMPLETE, got: " + scanResponse);

            // Extract sessionId
            String[] tokens = scanResponse.split("\\s+");
            String sessionIdToken = tokens[2]; // SessionId=<id>
            String sessionId = sessionIdToken.substring("SessionId=".length());

            String reportResponse = client.requestReport(sessionId);
            assertTrue(reportResponse.startsWith("200 REPORT"), "Expected REPORT, got: " + reportResponse);
            assertTrue(reportResponse.contains("sample_project"));

            // Test GET_SCAN_HISTORY
            String historyResponse = client.getScanHistory();
            assertTrue(historyResponse.startsWith("200 SCAN_HISTORY"), "Expected SCAN_HISTORY, got: " + historyResponse);

            // Test GET_ISSUES
            String issuesResponse = client.getIssues(sessionId);
            assertTrue(issuesResponse.startsWith("200 ISSUES"), "Expected ISSUES, got: " + issuesResponse);

            // Verify BEFORE repair must refuse (no repairedRoot) and never test original files
            String earlyVerify = client.requestVerify(sessionId);
            assertTrue(earlyVerify.startsWith("200 VERIFY_COMPLETE"), "Expected VERIFY_COMPLETE, got: " + earlyVerify);
            assertTrue(earlyVerify.contains("Verified=FAILED"), "Must fail without repair state: " + earlyVerify);
            assertTrue(earlyVerify.contains("repairedRoot"), "Must explain missing repairedRoot: " + earlyVerify);

            // Test REPAIR (persists repairedRoot, appliedChanges, and repaired flags)
            String repairResponse = client.requestRepair(sessionId);
            assertTrue(repairResponse.startsWith("200 REPAIR_COMPLETE"), "Expected REPAIR_COMPLETE, got: " + repairResponse);
            assertTrue(repairResponse.contains("RepairedRoot="), "Expected RepairedRoot token: " + repairResponse);
            String repairedRootStr = repairResponse.substring(repairResponse.indexOf("RepairedRoot=") + "RepairedRoot=".length()).trim();
            Path repairedRoot = Path.of(repairedRootStr);
            assertNotEquals(demoPath.normalize(), repairedRoot.toAbsolutePath().normalize());

            try {
                // Test VERIFY (reloads persisted repairedRoot and verifies the isolated copy)
                String verifyResponse = client.requestVerify(sessionId);
                assertTrue(verifyResponse.startsWith("200 VERIFY_COMPLETE"), "Expected VERIFY_COMPLETE, got: " + verifyResponse);
                assertTrue(verifyResponse.contains("Verified=PASSED"), "Expected Verified=PASSED, got: " + verifyResponse);
                assertTrue(verifyResponse.contains("VerifiedCount=3"), "Expected VerifiedCount=3, got: " + verifyResponse);
                assertTrue(verifyResponse.contains("UnverifiableCount=2"), "Expected UnverifiableCount=2, got: " + verifyResponse);

                String verificationsResponse = client.getVerifications(sessionId);
                assertTrue(verificationsResponse.startsWith("200 VERIFICATIONS Total=5"),
                        "Expected 5 individual verification records, got: " + verificationsResponse);
            } finally {
                if (Files.exists(repairedRoot)) {
                    try (var stream = Files.walk(repairedRoot)) {
                        stream.sorted(Comparator.reverseOrder()).forEach(p -> {
                            try { Files.deleteIfExists(p); } catch (IOException ignored) {}
                        });
                    } catch (IOException ignored) {}
                }
            }
        }
    }

    @Test
    @DisplayName("HttpURLConnection: NetworkHealthChecker probes reachability and response")
    void testNetworkHealthChecker() {
        // Probing an unreachable local port should return reachable = false gracefully
        NetworkHealthChecker.HealthResult result = NetworkHealthChecker.checkEndpoint("http://127.0.0.1:54321/nonexistent", 500);
        assertFalse(result.reachable());
        assertEquals(-1, result.statusCode());
    }
}

