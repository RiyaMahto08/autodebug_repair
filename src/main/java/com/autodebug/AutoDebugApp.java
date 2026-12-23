package com.autodebug;

import com.autodebug.net.AutoDebugServer;
import com.autodebug.repair.DefaultRepairEngine;
import com.autodebug.repair.strategy.RepairStrategy;
import com.autodebug.ui.MainDashboard;
import com.autodebug.web.spring.AutoDebugWebApplication;
import com.formdev.flatlaf.FlatDarkLaf;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.*;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.Arrays;
import java.util.List;

/**
 * Entry point for the Autonomous Software Debugging and Repair Engine.
 *
 * <p>Supports multi-modal startup:
 * <ul>
 *   <li>Default / {@code --gui}: Launches the full desktop Swing dashboard</li>
 *   <li>{@code --web}: Boots Spring Boot web application with embedded Tomcat & Servlets</li>
 *   <li>{@code --server}: Starts multi-threaded TCP Socket Server on port 9876</li>
 * </ul>
 */
public class AutoDebugApp {

    private static final Logger log = LoggerFactory.getLogger(AutoDebugApp.class);

    public static void main(String[] args) {
        CodeSource codeSource = AutoDebugApp.class.getProtectionDomain().getCodeSource();
        String codeLocation = (codeSource != null && codeSource.getLocation() != null)
                ? codeSource.getLocation().toString()
                : "unknown";
        List<String> strategies = new DefaultRepairEngine().getStrategies().stream()
                .map(RepairStrategy::getName)
                .toList();

        log.info("Starting AutoDebug Repair Engine v1.0.0 with args: {}", Arrays.toString(args));
        log.info("Runtime code source: {}", codeLocation);
        log.info("Working directory: {} | Java version: {}",
                Path.of(".").toAbsolutePath().normalize(), System.getProperty("java.version"));
        log.info("Registered repair strategies ({}): {}", strategies.size(), strategies);

        boolean startWeb = false;
        boolean startServer = false;
        boolean headless = false;
        String projectPath = null;

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if ("--web".equalsIgnoreCase(arg)) {
                startWeb = true;
                headless = true;
            } else if ("--server".equalsIgnoreCase(arg)) {
                startServer = true;
            } else if ("--headless".equalsIgnoreCase(arg)) {
                headless = true;
            } else if ("--project".equalsIgnoreCase(arg) && i + 1 < args.length) {
                projectPath = args[++i];
            } else if (!arg.startsWith("-") && projectPath == null) {
                projectPath = arg;
            }
        }

        if (startWeb) {
            log.info("Launching AutoDebug Spring Boot Web Application...");
            AutoDebugWebApplication.main(args);
            return;
        }

        if (startServer) {
            try {
                int port = 9876;
                AutoDebugServer server = new AutoDebugServer(port);
                server.start();
                log.info("AutoDebug TCP Socket Server running on port {}", port);
            } catch (Exception e) {
                log.error("Failed to start socket server", e);
            }
        }

        final String autoProject = projectPath;
        if (!headless) {
            launchGui(autoProject);
        }
    }

    private static void launchGui(String initialProject) {
        try {
            FlatDarkLaf.setup();
            log.info("FlatDarkLaf installed successfully");
        } catch (Exception e) {
            log.warn("Could not install FlatDarkLaf, falling back to system L&F: {}", e.getMessage());
        }

        SwingUtilities.invokeLater(() -> {
            try {
                MainDashboard dashboard = new MainDashboard();
                if (initialProject != null) {
                    dashboard.loadProject(java.nio.file.Path.of(initialProject));
                }
                dashboard.setVisible(true);
                log.info("Swing Dashboard launched successfully");
            } catch (Exception e) {
                log.error("Fatal error while launching dashboard", e);
                JOptionPane.showMessageDialog(
                        null,
                        "Fatal error: " + e.getMessage(),
                        "AutoDebug — Startup Error",
                        JOptionPane.ERROR_MESSAGE
                );
                System.exit(1);
            }
        });
    }
}
