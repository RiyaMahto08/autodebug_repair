package com.autodebug.ui;

import com.autodebug.database.DatabaseManager;
import com.autodebug.database.ScanSessionDAO;
import com.autodebug.database.VerificationDAO;
import com.autodebug.model.BugIssue;
import com.autodebug.model.BugReport;
import com.autodebug.model.VerificationStatus;
import com.autodebug.net.AutoDebugClient;
import com.autodebug.net.AutoDebugServer;
import com.autodebug.net.NetworkHealthChecker;
import com.autodebug.net.NetworkUtils;
import com.autodebug.repair.DefaultRepairEngine;
import com.autodebug.repair.RepairEngine;
import com.autodebug.repair.ai.OpenAIRepairProvider;
import com.autodebug.repair.pipeline.RepairPlan;
import com.autodebug.scanner.BasicProjectScanner;
import com.autodebug.scanner.ProjectScanner;
import com.autodebug.verifier.DefaultVerificationEngine;
import com.autodebug.verifier.VerificationEngine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.*;
import javax.swing.border.CompoundBorder;
import javax.swing.border.EmptyBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.filechooser.FileSystemView;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableColumnModel;
import javax.swing.table.TableRowSorter;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * Main application window for the Autonomous Software Debugging and Repair Engine.
 *
 * <p>Demonstrates:
 * <ul>
 *   <li>Priority 1: JDBC Database Integration (MySQL / H2, Connection, Statement, PreparedStatement, ResultSet, Transactions)</li>
 *   <li>Priority 2: Socket Programming Console (ServerSocket, Socket, Multi-threading, Live TCP Request-Response Log)</li>
 *   <li>Priority 3: Servlet / Web Console Integration</li>
 *   <li>Section B Swing Architecture: JFrame, JPanel, JTable, JTree, JList, JComboBox, JTextField, JRadioButton, SwingWorker</li>
 * </ul>
 */
public class MainDashboard extends JFrame {

    private static final Logger log = LoggerFactory.getLogger(MainDashboard.class);

    // ── Colour palette ───────────────────────────────────────────────────────
    private static final Color BG_DARK        = new Color(0x0D, 0x11, 0x17);
    private static final Color BG_PANEL       = new Color(0x13, 0x1A, 0x24);
    private static final Color BG_CARD        = new Color(0x1B, 0x25, 0x33);
    private static final Color ACCENT_BLUE    = new Color(0x38, 0xBD, 0xF8);
    private static final Color ACCENT_PURPLE  = new Color(0xA7, 0x8B, 0xFA);
    private static final Color COL_CRITICAL   = new Color(0xEF, 0x44, 0x44);
    private static final Color COL_HIGH       = new Color(0xF9, 0x73, 0x16);
    private static final Color COL_MEDIUM     = new Color(0xFB, 0xBF, 0x24);
    private static final Color COL_LOW        = new Color(0x34, 0xD3, 0x99);
    private static final Color COL_INFO       = new Color(0x60, 0xA5, 0xFA);
    private static final Color TEXT_PRIMARY   = new Color(0xF1, 0xF5, 0xF9);
    private static final Color TEXT_SECONDARY = new Color(0x94, 0xA3, 0xB8);
    private static final Color BORDER_COLOR   = new Color(0x1E, 0x2D, 0x3F);

    // ── Fonts ────────────────────────────────────────────────────────────────
    private static final Font FONT_TITLE  = new Font("Segoe UI", Font.BOLD,  20);
    private static final Font FONT_H2     = new Font("Segoe UI", Font.BOLD,  13);
    private static final Font FONT_BODY   = new Font("Segoe UI", Font.PLAIN, 12);
    private static final Font FONT_MONO   = new Font("Consolas", Font.PLAIN, 12);
    private static final Font FONT_SMALL  = new Font("Segoe UI", Font.PLAIN, 11);

    // ── Backend Services ─────────────────────────────────────────────────────
    private final ScanSessionDAO sessionDAO = new ScanSessionDAO();
    private final VerificationDAO verificationDAO = new VerificationDAO();
    private AutoDebugServer tcpServer = null;
    private AutoDebugClient tcpClient = null;

    // ── UI state ─────────────────────────────────────────────────────────────
    private Path selectedProject = null;
    private BugReport lastReport = null;
    private String currentSessionId = null;

    // ── Components ───────────────────────────────────────────────────────────
    private JLabel       lblProjectPath;
    private JButton      btnChooseProject;
    private JButton      btnScan;
    private JButton      btnPreviewPlans;
    private JButton      btnRepair;
    private JButton      btnExport;
    private JButton      btnSaveDb;
    private JProgressBar progressBar;
    private JLabel       lblStatus;
    private JLabel       lblRepairedCopy;
    private JLabel       lblServerStatus;

    // Stat cards
    private JLabel lblCriticalCount;
    private JLabel lblHighCount;
    private JLabel lblMediumCount;
    private JLabel lblLowCount;
    private JLabel lblTotalCount;
    private JLabel lblFilesCount;
    private JLabel lblRepairsAttempted;
    private JLabel lblRepairsSucceeded;
    private JLabel lblRepairsFailed;
    private JLabel lblRepairsSkipped;
    private JLabel lblRepairsUnverifiable;
    private JLabel lblVerificationResult;
    private JLabel lblDuration;
    private JLabel  lblRepairedLocation;
    private JButton btnOpenRepaired;

    // Table & Filtering (Section B controls)
    private IssueTableModel                   tableModel;
    private JTable                            issueTable;
    private TableRowSorter<IssueTableModel>   rowSorter;
    private JTextField                        txtSearch;
    private JComboBox<String>                 cmbSeverityFilter;
    private JComboBox<String>                 cmbCategoryFilter;
    private JRadioButton                      rbIsolatedMode;
    private JRadioButton                      rbDirectMode;
    private JRadioButton                      rbRuleBasedRepair;
    private JRadioButton                      rbAiRepair;
    private JLabel                            lblAiStatus;

    // Sidebar: JTabbedPane containing JTree, JList, and Socket Console
    private JTabbedPane                       sidebarTabs;
    private JTree                             projectTree;
    private DefaultTreeModel                  treeModel;
    private JList<String>                     recentScansList;
    private DefaultListModel<String>          recentScansModel;
    private List<ScanSessionDAO.SessionSummary> cachedSessions = new ArrayList<>();

    // Socket Console Components
    private JLabel                            lblSocketServerState;
    private JLabel                            lblSocketClientState;
    private JButton                           btnStartServer;
    private JButton                           btnStopServer;
    private JButton                           btnConnectClient;
    private JButton                           btnDisconnectClient;
    private JTextArea                         txtSocketLog;

    // Detail panel
    private JTextArea       txtDescription;
    private JTextArea       txtSuggestedFix;

    // ── Constructor ──────────────────────────────────────────────────────────

    public MainDashboard() {
        super("AutoDebug — Autonomous Software Debugging & Repair Engine");
        initUI();
    }

    // ── UI construction ──────────────────────────────────────────────────────

    private void initUI() {
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setSize(1360, 880);
        setMinimumSize(new Dimension(1080, 720));
        setLocationRelativeTo(null);
        getContentPane().setBackground(BG_DARK);

        setJMenuBar(buildMenuBar());

        setLayout(new BorderLayout(0, 0));
        add(buildHeaderPanel(), BorderLayout.NORTH);
        add(buildMainSplit(),   BorderLayout.CENTER);
        add(buildStatusBar(),   BorderLayout.SOUTH);

        resetStats();
        refreshRecentScansList();

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                if (tcpClient != null) {
                    tcpClient.close();
                    tcpClient = null;
                }
                if (tcpServer != null) {
                    tcpServer.stop();
                    tcpServer = null;
                }
            }
        });
    }

    // ── Menu Bar (Section B: JMenuBar, JMenu, JMenuItem) ──────────────────────

    private JMenuBar buildMenuBar() {
        JMenuBar bar = new JMenuBar();
        bar.setBackground(BG_PANEL);
        bar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, BORDER_COLOR));

        // File Menu
        JMenu fileMenu = new JMenu("File");
        fileMenu.setForeground(TEXT_PRIMARY);

        JMenuItem miOpen = new JMenuItem("Open Project Directory...");
        miOpen.addActionListener(e -> chooseProject());

        JMenuItem miScan = new JMenuItem("Run Project Scan");
        miScan.addActionListener(e -> runScan());

        JMenuItem miSaveDb = new JMenuItem("Save Current Scan to Database");
        miSaveDb.addActionListener(e -> saveScanToDatabase());

        JMenuItem miDbInspect = new JMenuItem("JDBC Database Status & Inspector...");
        miDbInspect.addActionListener(e -> showDatabaseInspector());

        JMenuItem miExport = new JMenuItem("Export JSON Report...");
        miExport.addActionListener(e -> exportReport());

        JMenuItem miExit = new JMenuItem("Exit");
        miExit.addActionListener(e -> System.exit(0));

        fileMenu.add(miOpen);
        fileMenu.add(miScan);
        fileMenu.addSeparator();
        fileMenu.add(miSaveDb);
        fileMenu.add(miDbInspect);
        fileMenu.add(miExport);
        fileMenu.addSeparator();
        fileMenu.add(miExit);

        // Network / Server Menu
        JMenu serverMenu = new JMenu("Network & Sockets");
        serverMenu.setForeground(TEXT_PRIMARY);

        JMenuItem miOpenSocketTab = new JMenuItem("Open Live Socket Console");
        miOpenSocketTab.addActionListener(e -> sidebarTabs.setSelectedIndex(2));

        JMenuItem miStartServer = new JMenuItem("Start TCP Socket Server (Port 9876)");
        miStartServer.addActionListener(e -> startSocketServer(9876));

        JMenuItem miStopServer = new JMenuItem("Stop TCP Socket Server");
        miStopServer.addActionListener(e -> stopSocketServer());

        JMenuItem miNetDiag = new JMenuItem("Network Host & Health Diagnostics...");
        miNetDiag.addActionListener(e -> showNetworkDiagnostics());

        serverMenu.add(miOpenSocketTab);
        serverMenu.addSeparator();
        serverMenu.add(miStartServer);
        serverMenu.add(miStopServer);
        serverMenu.addSeparator();
        serverMenu.add(miNetDiag);

        // Web Menu
        JMenu webMenu = new JMenu("Web & Servlets");
        webMenu.setForeground(TEXT_PRIMARY);

        JMenuItem miWeb = new JMenuItem("Open Web Dashboard (http://localhost:8080/dashboard)");
        miWeb.addActionListener(e -> openWebUrl("http://localhost:8080/dashboard"));

        JMenuItem miRest = new JMenuItem("Open Servlet REST Status (http://localhost:8080/servlet/api/status)");
        miRest.addActionListener(e -> openWebUrl("http://localhost:8080/servlet/api/status"));

        webMenu.add(miWeb);
        webMenu.add(miRest);

        // Help Menu
        JMenu helpMenu = new JMenu("Help");
        helpMenu.setForeground(TEXT_PRIMARY);

        JMenuItem miSyllabus = new JMenuItem("Evaluation Guide (JDBC, Sockets, Servlets)");
        miSyllabus.addActionListener(e -> showEvaluationGuide());

        JMenuItem miAbout = new JMenuItem("About AutoDebug Engine");
        miAbout.addActionListener(e -> showAboutDialog());

        helpMenu.add(miSyllabus);
        helpMenu.add(miAbout);

        bar.add(fileMenu);
        bar.add(serverMenu);
        bar.add(webMenu);
        bar.add(helpMenu);

        return bar;
    }

    // ── Header ────────────────────────────────────────────────────────────────

    private JPanel buildHeaderPanel() {
        JPanel header = new JPanel(new BorderLayout(16, 0));
        header.setBackground(BG_PANEL);
        header.setBorder(new CompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, BORDER_COLOR),
                new EmptyBorder(12, 16, 12, 16)
        ));

        // Logo + title
        JPanel titleBox = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        titleBox.setOpaque(false);

        JLabel lblIcon = new JLabel("⚙");
        lblIcon.setFont(new Font("Segoe UI Emoji", Font.PLAIN, 28));
        lblIcon.setForeground(ACCENT_BLUE);

        JPanel titleText = new JPanel();
        titleText.setOpaque(false);
        titleText.setLayout(new BoxLayout(titleText, BoxLayout.Y_AXIS));
        JLabel title = new JLabel("AutoDebug Repair Engine");
        title.setFont(FONT_TITLE);
        title.setForeground(TEXT_PRIMARY);
        JLabel subtitle = new JLabel("Autonomous Java Debugger • JDBC Persistence • TCP Sockets • Servlets");
        subtitle.setFont(FONT_SMALL);
        subtitle.setForeground(TEXT_SECONDARY);
        titleText.add(title);
        titleText.add(subtitle);

        titleBox.add(lblIcon);
        titleBox.add(titleText);

        // Project selector & Action buttons
        JPanel projectBar = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        projectBar.setOpaque(false);

        lblProjectPath = new JLabel("No project selected");
        lblProjectPath.setFont(FONT_BODY);
        lblProjectPath.setForeground(TEXT_SECONDARY);

        btnChooseProject = styledButton("📂  Open Project", ACCENT_BLUE);
        btnChooseProject.addActionListener(e -> chooseProject());

        btnScan = styledButton("▶  Scan", new Color(0x22, 0xC5, 0x5E));
        btnScan.setEnabled(false);
        btnScan.addActionListener(e -> runScan());

        btnPreviewPlans = styledButton("🔎  Review Plans", new Color(0x0E, 0xA5, 0xE9));
        btnPreviewPlans.setEnabled(false);
        btnPreviewPlans.setToolTipText("Analyze root causes and preview proposed repairs before applying any edits.");
        btnPreviewPlans.addActionListener(e -> previewRepairPlans());

        btnRepair = styledButton("🔧  Auto-Repair", ACCENT_PURPLE);
        btnRepair.setEnabled(false);
        btnRepair.addActionListener(e -> runRepair());

        btnSaveDb = styledButton("🗄  Save to DB", new Color(0x02, 0x84, 0xC7));
        btnSaveDb.setEnabled(false);
        btnSaveDb.addActionListener(e -> saveScanToDatabase());

        btnExport = styledButton("💾  Export JSON", new Color(0x64, 0x74, 0x8B));
        btnExport.setEnabled(false);
        btnExport.addActionListener(e -> exportReport());

        projectBar.add(lblProjectPath);
        projectBar.add(btnChooseProject);
        projectBar.add(btnScan);
        projectBar.add(btnPreviewPlans);
        projectBar.add(btnRepair);
        projectBar.add(btnSaveDb);
        projectBar.add(btnExport);

        header.add(titleBox,   BorderLayout.WEST);
        header.add(projectBar, BorderLayout.EAST);
        return header;
    }

    // ── Main Layout: Sidebar (JTree, JList, Sockets) + Content Pane ───────────

    private JSplitPane buildMainSplit() {
        JSplitPane mainSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,
                buildSidebarPanel(), buildCenterPanel());
        mainSplit.setDividerLocation(340);
        mainSplit.setDividerSize(5);
        mainSplit.setBackground(BG_DARK);
        mainSplit.setBorder(null);
        mainSplit.setContinuousLayout(true);
        return mainSplit;
    }

    // ── Sidebar: JTree (Project Files) + JList (Recent Scans) + Socket Console ─

    private JPanel buildSidebarPanel() {
        JPanel sidebar = new JPanel(new BorderLayout(0, 8));
        sidebar.setBackground(BG_PANEL);
        sidebar.setBorder(new CompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 0, 1, BORDER_COLOR),
                new EmptyBorder(8, 8, 8, 8)
        ));

        sidebarTabs = new JTabbedPane();
        sidebarTabs.setFont(FONT_SMALL);
        sidebarTabs.setBackground(BG_CARD);
        sidebarTabs.setForeground(TEXT_PRIMARY);

        // Tab 1: Project File Explorer (JTree)
        DefaultMutableTreeNode rootNode = new DefaultMutableTreeNode("No Project Loaded");
        treeModel = new DefaultTreeModel(rootNode);
        projectTree = new JTree(treeModel);
        projectTree.setBackground(BG_CARD);
        projectTree.setForeground(TEXT_PRIMARY);
        projectTree.setFont(FONT_BODY);
        projectTree.addTreeSelectionListener(e -> {
            DefaultMutableTreeNode selected = (DefaultMutableTreeNode) projectTree.getLastSelectedPathComponent();
            if (selected != null && selected.getUserObject() instanceof String fileName) {
                if (fileName.endsWith(".java")) {
                    txtSearch.setText(fileName);
                }
            }
        });

        JScrollPane treeScroll = new JScrollPane(projectTree);
        treeScroll.setBorder(BorderFactory.createLineBorder(BORDER_COLOR, 1));
        treeScroll.getViewport().setBackground(BG_CARD);
        sidebarTabs.addTab("📁 Files", treeScroll);

        // Tab 2: Recent Database Scans (JList)
        recentScansModel = new DefaultListModel<>();
        recentScansList = new JList<>(recentScansModel);
        recentScansList.setBackground(BG_CARD);
        recentScansList.setForeground(TEXT_PRIMARY);
        recentScansList.setFont(FONT_BODY);
        recentScansList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        recentScansList.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                int idx = recentScansList.getSelectedIndex();
                if (idx >= 0 && idx < cachedSessions.size()) {
                    loadScanFromSummary(cachedSessions.get(idx));
                }
            }
        });

        JScrollPane listScroll = new JScrollPane(recentScansList);
        listScroll.setBorder(BorderFactory.createLineBorder(BORDER_COLOR, 1));
        listScroll.getViewport().setBackground(BG_CARD);
        sidebarTabs.addTab("🗄 DB History", listScroll);

        // Tab 3: Socket Console
        sidebarTabs.addTab("🔌 Sockets", buildSocketConsolePanel());

        sidebar.add(sidebarTabs, BorderLayout.CENTER);
        return sidebar;
    }

    // ── Priority 2: Socket Programming Console Panel ─────────────────────────

    private JPanel buildSocketConsolePanel() {
        JPanel panel = new JPanel(new BorderLayout(0, 6));
        panel.setBackground(BG_CARD);
        panel.setBorder(new EmptyBorder(6, 6, 6, 6));

        // Top control panel
        JPanel topBox = new JPanel();
        topBox.setLayout(new BoxLayout(topBox, BoxLayout.Y_AXIS));
        topBox.setOpaque(false);

        // Server row
        JPanel serverRow = new JPanel(new BorderLayout(4, 0));
        serverRow.setOpaque(false);
        lblSocketServerState = new JLabel("Server: Stopped");
        lblSocketServerState.setFont(FONT_SMALL);
        lblSocketServerState.setForeground(TEXT_SECONDARY);

        btnStartServer = styledSmallButton("Start Server (9876)", new Color(0x22, 0xC5, 0x5E));
        btnStopServer = styledSmallButton("Stop", new Color(0xEF, 0x44, 0x44));
        btnStopServer.setEnabled(false);

        btnStartServer.addActionListener(e -> {
            startSocketServer(9876);
            if (tcpServer != null && tcpServer.isRunning()) {
                appendSocketLog("[SERVER] ServerSocket listening on port 9876");
            } else {
                appendSocketLog("[ERROR] Failed to start ServerSocket on port 9876");
            }
        });

        btnStopServer.addActionListener(e -> {
            stopSocketServer();
            lblSocketServerState.setText("Server: Stopped");
            lblSocketServerState.setForeground(TEXT_SECONDARY);
            btnStartServer.setEnabled(true);
            btnStopServer.setEnabled(false);
            appendSocketLog("[SERVER] ServerSocket stopped.");
        });

        JPanel srvBtnBox = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        srvBtnBox.setOpaque(false);
        srvBtnBox.add(btnStartServer);
        srvBtnBox.add(btnStopServer);

        serverRow.add(lblSocketServerState, BorderLayout.WEST);
        serverRow.add(srvBtnBox, BorderLayout.EAST);

        // Client row
        JPanel clientRow = new JPanel(new BorderLayout(4, 0));
        clientRow.setOpaque(false);
        lblSocketClientState = new JLabel("Client: Disconnected");
        lblSocketClientState.setFont(FONT_SMALL);
        lblSocketClientState.setForeground(TEXT_SECONDARY);

        btnConnectClient = styledSmallButton("Connect", ACCENT_BLUE);
        btnDisconnectClient = styledSmallButton("Disconnect", new Color(0x64, 0x74, 0x8B));
        btnDisconnectClient.setEnabled(false);

        btnConnectClient.addActionListener(e -> {
            try {
                if (tcpClient != null) {
                    tcpClient.close();
                }
                tcpClient = new AutoDebugClient("127.0.0.1", 9876);
                tcpClient.connect();
                lblSocketClientState.setText("Client: Connected");
                lblSocketClientState.setForeground(new Color(0x38, 0xBD, 0xF8));
                btnConnectClient.setEnabled(false);
                btnDisconnectClient.setEnabled(true);
                appendSocketLog("[CLIENT] Socket connected to 127.0.0.1:9876");
                appendSocketLog("<<< " + tcpClient.getServerGreeting());
            } catch (Exception ex) {
                appendSocketLog("[ERROR] Connection failed: " + ex.getMessage());
            }
        });

        btnDisconnectClient.addActionListener(e -> {
            if (tcpClient != null) {
                tcpClient.close();
                tcpClient = null;
            }
            lblSocketClientState.setText("Client: Disconnected");
            lblSocketClientState.setForeground(TEXT_SECONDARY);
            btnConnectClient.setEnabled(true);
            btnDisconnectClient.setEnabled(false);
            appendSocketLog("[CLIENT] Socket closed.");
        });

        JPanel cliBtnBox = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        cliBtnBox.setOpaque(false);
        cliBtnBox.add(btnConnectClient);
        cliBtnBox.add(btnDisconnectClient);

        clientRow.add(lblSocketClientState, BorderLayout.WEST);
        clientRow.add(cliBtnBox, BorderLayout.EAST);

        // Commands Grid
        JPanel cmdGrid = new JPanel(new GridLayout(4, 2, 4, 4));
        cmdGrid.setOpaque(false);
        cmdGrid.setBorder(new EmptyBorder(6, 0, 6, 0));

        JButton btnPing = styledSmallButton("PING", ACCENT_PURPLE);
        btnPing.addActionListener(e -> sendSocketCommand("PING"));

        JButton btnStatus = styledSmallButton("STATUS", ACCENT_BLUE);
        btnStatus.addActionListener(e -> sendSocketCommand("STATUS"));

        JButton btnScan = styledSmallButton("SCAN Project", new Color(0x22, 0xC5, 0x5E));
        btnScan.addActionListener(e -> {
            if (selectedProject != null) {
                sendSocketCommand("SCAN " + selectedProject.toAbsolutePath());
            } else {
                appendSocketLog("[WARN] Open a project first before running SCAN.");
            }
        });

        JButton btnHistory = styledSmallButton("GET HISTORY", new Color(0x02, 0x84, 0xC7));
        btnHistory.addActionListener(e -> sendSocketCommand("GET_SCAN_HISTORY"));

        JButton btnIssues = styledSmallButton("GET ISSUES", new Color(0xF5, 0x9E, 0x0B));
        btnIssues.addActionListener(e -> {
            String sid = (currentSessionId != null) ? currentSessionId : "";
            if (sid.isEmpty() && !cachedSessions.isEmpty()) {
                sid = cachedSessions.get(0).id();
            }
            sendSocketCommand("GET_ISSUES " + sid);
        });

        JButton btnRepair = styledSmallButton("REPAIR", new Color(0xEC, 0x48, 0x99));
        btnRepair.addActionListener(e -> {
            String sid = (currentSessionId != null) ? currentSessionId : "";
            if (sid.isEmpty() && !cachedSessions.isEmpty()) {
                sid = cachedSessions.get(0).id();
            }
            sendSocketCommand("REPAIR " + sid);
        });

        JButton btnVerify = styledSmallButton("VERIFY", new Color(0x10, 0xB9, 0x81));
        btnVerify.addActionListener(e -> {
            String sid = (currentSessionId != null) ? currentSessionId : "";
            if (sid.isEmpty() && !cachedSessions.isEmpty()) {
                sid = cachedSessions.get(0).id();
            }
            sendSocketCommand("VERIFY " + sid);
        });

        JButton btnClearLog = styledSmallButton("Clear Log", new Color(0x64, 0x74, 0x8B));
        btnClearLog.addActionListener(e -> txtSocketLog.setText(""));

        cmdGrid.add(btnPing);
        cmdGrid.add(btnStatus);
        cmdGrid.add(btnScan);
        cmdGrid.add(btnHistory);
        cmdGrid.add(btnIssues);
        cmdGrid.add(btnRepair);
        cmdGrid.add(btnVerify);
        cmdGrid.add(btnClearLog);

        topBox.add(serverRow);
        topBox.add(Box.createVerticalStrut(4));
        topBox.add(clientRow);
        topBox.add(Box.createVerticalStrut(4));
        topBox.add(cmdGrid);

        // Terminal text area
        txtSocketLog = new JTextArea();
        txtSocketLog.setFont(FONT_MONO);
        txtSocketLog.setBackground(BG_DARK);
        txtSocketLog.setForeground(TEXT_PRIMARY);
        txtSocketLog.setEditable(false);
        txtSocketLog.setLineWrap(true);
        txtSocketLog.setWrapStyleWord(true);
        txtSocketLog.append("=== AutoDebug TCP Socket Terminal ===\n1. Click 'Start Server'\n2. Click 'Connect'\n3. Click command buttons (PING, SCAN, etc.)\n\n");

        JScrollPane logScroll = new JScrollPane(txtSocketLog);
        logScroll.setBorder(BorderFactory.createLineBorder(BORDER_COLOR, 1));
        logScroll.getViewport().setBackground(BG_DARK);

        panel.add(topBox, BorderLayout.NORTH);
        panel.add(logScroll, BorderLayout.CENTER);
        return panel;
    }

    private void sendSocketCommand(String cmd) {
        if (tcpClient == null || !tcpClient.isConnected()) {
            appendSocketLog("[WARN] Socket client is not connected. Click 'Connect' first.");
            return;
        }
        appendSocketLog(">>> " + cmd);
        SwingWorker<String, Void> worker = new SwingWorker<>() {
            @Override
            protected String doInBackground() throws Exception {
                return tcpClient.sendCommand(cmd);
            }

            @Override
            protected void done() {
                try {
                    String resp = get();
                    appendSocketLog("<<< " + resp);
                    if (cmd.startsWith("SCAN ") && resp != null && resp.contains("SessionId=")) {
                        String[] tokens = resp.split("\\s+");
                        for (String t : tokens) {
                            if (t.startsWith("SessionId=")) {
                                currentSessionId = t.substring("SessionId=".length());
                                refreshRecentScansList();
                                break;
                            }
                        }
                    }
                } catch (Exception ex) {
                    appendSocketLog("[ERROR] " + ex.getMessage());
                }
            }
        };
        worker.execute();
    }

    private void appendSocketLog(String msg) {
        SwingUtilities.invokeLater(() -> {
            String time = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"));
            txtSocketLog.append("[" + time + "] " + msg + "\n");
            txtSocketLog.setCaretPosition(txtSocketLog.getDocument().getLength());
        });
    }

    // ── Centre Split: Top (Stats + Filters + Table) + Bottom (Details) ─────────

    private JSplitPane buildCenterPanel() {
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT,
                buildTopPanel(), buildDetailPanel());
        split.setDividerLocation(520);
        split.setDividerSize(4);
        split.setBackground(BG_DARK);
        split.setBorder(null);
        split.setContinuousLayout(true);
        return split;
    }

    private JPanel buildTopPanel() {
        JPanel top = new JPanel(new BorderLayout(0, 8));
        top.setBackground(BG_DARK);
        top.setBorder(new EmptyBorder(12, 16, 8, 16));

        JPanel statsAndLocation = new JPanel(new BorderLayout(0, 6));
        statsAndLocation.setOpaque(false);
        statsAndLocation.add(buildStatsRow(), BorderLayout.NORTH);
        statsAndLocation.add(buildRepairedLocationBar(), BorderLayout.SOUTH);

        top.add(statsAndLocation, BorderLayout.NORTH);
        top.add(buildTableAndFilterPanel(), BorderLayout.CENTER);
        return top;
    }

    private JPanel buildRepairedLocationBar() {
        JPanel bar = new JPanel(new BorderLayout(10, 0));
        bar.setBackground(BG_PANEL);
        bar.setBorder(new CompoundBorder(
                BorderFactory.createLineBorder(BORDER_COLOR, 1),
                new EmptyBorder(5, 10, 5, 10)
        ));

        lblRepairedLocation = new JLabel("Repaired Project: (run Auto-Repair to generate an isolated repaired copy)");
        lblRepairedLocation.setFont(FONT_SMALL);
        lblRepairedLocation.setForeground(TEXT_SECONDARY);

        btnOpenRepaired = styledSmallButton("📂  Open Repaired Project", new Color(0x22, 0xC5, 0x5E));
        btnOpenRepaired.setEnabled(false);
        btnOpenRepaired.addActionListener(e -> openRepairedProjectFolder());

        bar.add(lblRepairedLocation, BorderLayout.CENTER);
        bar.add(btnOpenRepaired, BorderLayout.EAST);
        return bar;
    }

    private void openRepairedProjectFolder() {
        if (lastReport == null || lastReport.getRepairedRoot() == null) {
            showWarningDialog("No repaired project folder exists yet. Run Auto-Repair first.", "No Repaired Project");
            return;
        }
        Path folder = lastReport.getRepairedRoot().toAbsolutePath().normalize();
        if (!Files.isDirectory(folder)) {
            showErrorDialog("Repaired project folder not found:\n" + folder, "Folder Not Found");
            return;
        }
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                Desktop.getDesktop().open(folder.toFile());
            } else {
                new ProcessBuilder("explorer.exe", folder.toString()).start();
            }
        } catch (Exception ex) {
            try {
                new ProcessBuilder("explorer.exe", folder.toString()).start();
            } catch (Exception ex2) {
                log.error("Failed to open repaired project folder {}: {}", folder, ex2.getMessage());
                showErrorDialog("Could not open folder:\n" + folder + "\n\n" + ex2.getMessage(), "Open Folder Error");
            }
        }
    }

    // ── Stat cards ────────────────────────────────────────────────────────────

    private JPanel buildStatsRow() {
        JPanel row = new JPanel(new GridLayout(1, 13, 5, 0));
        row.setOpaque(false);

        lblFilesCount          = buildStatCard("FILES",        "0", ACCENT_PURPLE, row);
        lblTotalCount          = buildStatCard("ISSUES",       "0", ACCENT_BLUE,   row);
        lblCriticalCount       = buildStatCard("CRITICAL",     "0", COL_CRITICAL,  row);
        lblHighCount           = buildStatCard("HIGH",         "0", COL_HIGH,      row);
        lblMediumCount         = buildStatCard("MEDIUM",       "0", COL_MEDIUM,    row);
        lblLowCount            = buildStatCard("LOW",          "0", COL_LOW,       row);
        lblRepairsAttempted    = buildStatCard("ATTEMPTED",    "0", TEXT_SECONDARY,row);
        lblRepairsSucceeded    = buildStatCard("APPLIED",      "0", new Color(0x22, 0xC5, 0x5E), row);
        lblRepairsFailed       = buildStatCard("FAILED",       "0", new Color(0xEF, 0x44, 0x44), row);
        lblRepairsSkipped      = buildStatCard("SKIPPED",      "0", TEXT_SECONDARY,row);
        lblRepairsUnverifiable = buildStatCard("UNVERIFIABLE", "0", COL_MEDIUM,    row);
        lblVerificationResult  = buildStatCard("VERIFIED",     "—", new Color(0x38, 0xBD, 0xF8), row);
        lblDuration            = buildStatCard("SCAN TIME",    "—", TEXT_SECONDARY,row);

        return row;
    }

    private JLabel buildStatCard(String label, String value, Color accentColor, JPanel parent) {
        JPanel card = new JPanel();
        card.setBackground(BG_CARD);
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.setBorder(new CompoundBorder(
                BorderFactory.createLineBorder(BORDER_COLOR, 1, true),
                new EmptyBorder(8, 6, 8, 6)
        ));

        JLabel lbl = new JLabel(label);
        lbl.setFont(FONT_SMALL);
        lbl.setForeground(accentColor);
        lbl.setAlignmentX(Component.CENTER_ALIGNMENT);

        JLabel cnt = new JLabel(value);
        cnt.setFont(new Font("Segoe UI", Font.BOLD, 20));
        cnt.setForeground(TEXT_PRIMARY);
        cnt.setAlignmentX(Component.CENTER_ALIGNMENT);

        card.add(Box.createVerticalGlue());
        card.add(cnt);
        card.add(Box.createVerticalStrut(3));
        card.add(lbl);
        card.add(Box.createVerticalGlue());

        parent.add(card);
        return cnt;
    }

    // ── Table and Filtering Controls (Section B) ──────────────────────────────

    private JPanel buildTableAndFilterPanel() {
        JPanel panel = new JPanel(new BorderLayout(0, 8));
        panel.setOpaque(false);

        // Filter toolbar
        JPanel filterBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 4));
        filterBar.setBackground(BG_PANEL);
        filterBar.setBorder(new CompoundBorder(
                BorderFactory.createLineBorder(BORDER_COLOR, 1),
                new EmptyBorder(4, 8, 4, 8)
        ));

        // Search text field with DocumentListener
        JLabel lblSearch = new JLabel("🔍 Search:");
        lblSearch.setFont(FONT_SMALL);
        lblSearch.setForeground(TEXT_SECONDARY);

        txtSearch = new JTextField(14);
        txtSearch.setFont(FONT_BODY);
        txtSearch.setBackground(BG_CARD);
        txtSearch.setForeground(TEXT_PRIMARY);
        txtSearch.setCaretColor(ACCENT_BLUE);
        txtSearch.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER_COLOR, 1),
                new EmptyBorder(3, 6, 3, 6)
        ));
        txtSearch.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e)  { applyTableFilter(); }
            @Override public void removeUpdate(DocumentEvent e)  { applyTableFilter(); }
            @Override public void changedUpdate(DocumentEvent e) { applyTableFilter(); }
        });

        // Severity Combo Box
        JLabel lblSev = new JLabel("Severity:");
        lblSev.setFont(FONT_SMALL);
        lblSev.setForeground(TEXT_SECONDARY);

        cmbSeverityFilter = new JComboBox<>(new String[]{
                "All Severities", "CRITICAL", "HIGH", "MEDIUM", "LOW", "INFO"
        });
        cmbSeverityFilter.setFont(FONT_SMALL);
        cmbSeverityFilter.setBackground(BG_CARD);
        cmbSeverityFilter.setForeground(TEXT_PRIMARY);
        cmbSeverityFilter.addActionListener(e -> applyTableFilter());

        // Category Combo Box
        JLabel lblCat = new JLabel("Category:");
        lblCat.setFont(FONT_SMALL);
        lblCat.setForeground(TEXT_SECONDARY);

        cmbCategoryFilter = new JComboBox<>(new String[]{
                "All Categories",
                "NULL_POINTER",
                "RESOURCE_LEAK",
                "DEAD_CODE",
                "LOGIC_ERROR",
                "STYLE",
                "SECURITY",
                "PERFORMANCE",
                "UNHANDLED_EXCEPTION",
                "COMPILATION_ERROR"
        });
        cmbCategoryFilter.setFont(FONT_SMALL);
        cmbCategoryFilter.setBackground(BG_CARD);
        cmbCategoryFilter.setForeground(TEXT_PRIMARY);
        cmbCategoryFilter.addActionListener(e -> applyTableFilter());

        // Radio buttons for Repair Mode
        JLabel lblMode = new JLabel("Mode:");
        lblMode.setFont(FONT_SMALL);
        lblMode.setForeground(TEXT_SECONDARY);

        rbIsolatedMode = new JRadioButton("Safe Isolated Copy", true);
        rbIsolatedMode.setOpaque(false);
        rbIsolatedMode.setForeground(TEXT_PRIMARY);
        rbIsolatedMode.setFont(FONT_SMALL);
        rbIsolatedMode.setToolTipText("Apply repairs in a separate timestamped folder; original project files remain untouched.");

        rbDirectMode = new JRadioButton("Repair Original Files (with Backup)", false);
        rbDirectMode.setOpaque(false);
        rbDirectMode.setForeground(TEXT_PRIMARY);
        rbDirectMode.setFont(FONT_SMALL);
        rbDirectMode.setEnabled(true);
        rbDirectMode.setToolTipText("Creates a timestamped backup folder first, then repairs your uploaded original files directly.");

        ButtonGroup bgMode = new ButtonGroup();
        bgMode.add(rbIsolatedMode);
        bgMode.add(rbDirectMode);

        // Radio buttons for Repair Engine Mode (Rule-Based vs AI-Powered)
        JLabel lblEngine = new JLabel("Engine:");
        lblEngine.setFont(FONT_SMALL);
        lblEngine.setForeground(TEXT_SECONDARY);

        OpenAIRepairProvider aiProbe = new OpenAIRepairProvider();
        boolean aiReady = aiProbe.isAvailable();

        rbRuleBasedRepair = new JRadioButton("Rule-Based", true);
        rbRuleBasedRepair.setOpaque(false);
        rbRuleBasedRepair.setForeground(TEXT_PRIMARY);
        rbRuleBasedRepair.setFont(FONT_SMALL);
        rbRuleBasedRepair.setToolTipText("Use deterministic context-aware AST repair strategies.");

        rbAiRepair = new JRadioButton("AI-Powered", false);
        rbAiRepair.setOpaque(false);
        rbAiRepair.setForeground(aiReady ? COL_LOW : COL_MEDIUM);
        rbAiRepair.setFont(FONT_SMALL);
        rbAiRepair.setToolTipText(aiReady
                ? "Use " + aiProbe.getProviderName() + " for context-aware repair (falls back to rule-based if validation fails)."
                : aiProbe.getUnavailableReason());

        ButtonGroup bgEngine = new ButtonGroup();
        bgEngine.add(rbRuleBasedRepair);
        bgEngine.add(rbAiRepair);

        lblAiStatus = new JLabel(aiReady ? "(LLM Ready)" : "(No API Key → Fallback)");
        lblAiStatus.setFont(FONT_SMALL);
        lblAiStatus.setForeground(aiReady ? COL_LOW : COL_MEDIUM);
        lblAiStatus.setToolTipText(aiReady
                ? "Connected provider: " + aiProbe.getProviderName()
                : aiProbe.getUnavailableReason());

        JButton btnResetFilter = styledSmallButton("Reset", TEXT_SECONDARY);
        btnResetFilter.addActionListener(e -> {
            txtSearch.setText("");
            cmbSeverityFilter.setSelectedIndex(0);
            cmbCategoryFilter.setSelectedIndex(0);
        });

        filterBar.add(lblSearch);
        filterBar.add(txtSearch);
        filterBar.add(lblSev);
        filterBar.add(cmbSeverityFilter);
        filterBar.add(lblCat);
        filterBar.add(cmbCategoryFilter);
        filterBar.add(Box.createHorizontalStrut(6));
        filterBar.add(lblMode);
        filterBar.add(rbIsolatedMode);
        filterBar.add(rbDirectMode);
        filterBar.add(Box.createHorizontalStrut(6));
        filterBar.add(lblEngine);
        filterBar.add(rbRuleBasedRepair);
        filterBar.add(rbAiRepair);
        filterBar.add(lblAiStatus);
        filterBar.add(btnResetFilter);

        // Issues Table
        tableModel = new IssueTableModel();
        rowSorter = new TableRowSorter<>(tableModel);
        issueTable = new JTable(tableModel);
        issueTable.setRowSorter(rowSorter);
        issueTable.setFont(FONT_BODY);
        issueTable.setForeground(TEXT_PRIMARY);
        issueTable.setBackground(BG_CARD);
        issueTable.setSelectionBackground(new Color(0x26, 0x3D, 0x56));
        issueTable.setSelectionForeground(TEXT_PRIMARY);
        issueTable.setGridColor(BORDER_COLOR);
        issueTable.setRowHeight(28);
        issueTable.setShowHorizontalLines(true);
        issueTable.setShowVerticalLines(false);
        issueTable.getTableHeader().setBackground(BG_PANEL);
        issueTable.getTableHeader().setForeground(TEXT_SECONDARY);
        issueTable.getTableHeader().setFont(FONT_SMALL);
        issueTable.getTableHeader().setReorderingAllowed(false);

        TableColumnModel cm = issueTable.getColumnModel();
        cm.getColumn(0).setPreferredWidth(75);
        cm.getColumn(1).setPreferredWidth(125);
        cm.getColumn(2).setPreferredWidth(320);
        cm.getColumn(3).setPreferredWidth(180);
        cm.getColumn(4).setPreferredWidth(50);
        cm.getColumn(5).setPreferredWidth(80);
        cm.getColumn(6).setPreferredWidth(90);

        issueTable.setDefaultRenderer(Object.class, new SeverityCellRenderer());

        issueTable.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) showIssueDetail();
        });

        JScrollPane scroll = new JScrollPane(issueTable);
        scroll.setBackground(BG_CARD);
        scroll.getViewport().setBackground(BG_CARD);
        scroll.setBorder(BorderFactory.createLineBorder(BORDER_COLOR, 1));

        panel.add(filterBar, BorderLayout.NORTH);
        panel.add(scroll,    BorderLayout.CENTER);
        return panel;
    }

    private void applyTableFilter() {
        if (rowSorter == null) return;
        String text = txtSearch.getText().trim();
        String selectedSev = (String) cmbSeverityFilter.getSelectedItem();
        String selectedCat = (String) cmbCategoryFilter.getSelectedItem();

        RowFilter<IssueTableModel, Integer> filter = new RowFilter<>() {
            @Override
            public boolean include(Entry<? extends IssueTableModel, ? extends Integer> entry) {
                BugIssue issue = tableModel.getIssueAt(entry.getIdentifier());
                if (issue == null) return false;

                if (selectedSev != null && !selectedSev.equals("All Severities")) {
                    if (!issue.getSeverity().name().equalsIgnoreCase(selectedSev)) return false;
                }

                if (selectedCat != null && !selectedCat.equals("All Categories")) {
                    if (!issue.getCategory().name().equalsIgnoreCase(selectedCat)) return false;
                }

                if (!text.isEmpty()) {
                    String lower = text.toLowerCase();
                    boolean descMatch = issue.getDescription().toLowerCase().contains(lower);
                    boolean fileMatch = issue.getFilePath() != null && issue.getFilePath().toLowerCase().contains(lower);
                    return descMatch || fileMatch;
                }
                return true;
            }
        };
        rowSorter.setRowFilter(filter);
    }

    // ── Detail panel ──────────────────────────────────────────────────────────

    private JPanel buildDetailPanel() {
        JPanel panel = new JPanel(new GridLayout(1, 2, 10, 0));
        panel.setBackground(BG_DARK);
        panel.setBorder(new EmptyBorder(4, 16, 12, 16));

        panel.add(buildDetailCard("🔍  Issue Description & Diagnosis", txtDescription = new JTextArea()));
        panel.add(buildDetailCard("💡  Suggested Fix & Auto-Repair Logic", txtSuggestedFix = new JTextArea()));

        for (JTextArea ta : new JTextArea[]{txtDescription, txtSuggestedFix}) {
            ta.setFont(FONT_MONO);
            ta.setForeground(TEXT_PRIMARY);
            ta.setBackground(BG_CARD);
            ta.setWrapStyleWord(true);
            ta.setLineWrap(true);
            ta.setEditable(false);
            ta.setBorder(new EmptyBorder(8, 10, 8, 10));
            ta.setText("Select an issue to view details…");
            ta.setCaretColor(ACCENT_BLUE);
        }

        return panel;
    }

    private JPanel buildDetailCard(String title, JTextArea content) {
        JPanel card = new JPanel(new BorderLayout(0, 6));
        card.setBackground(BG_CARD);
        card.setBorder(new CompoundBorder(
                BorderFactory.createLineBorder(BORDER_COLOR, 1, true),
                new EmptyBorder(8, 10, 8, 10)
        ));

        JLabel lbl = new JLabel(title);
        lbl.setFont(FONT_H2);
        lbl.setForeground(ACCENT_BLUE);

        JScrollPane scroll = new JScrollPane(content);
        scroll.setBorder(null);
        scroll.setBackground(BG_CARD);
        scroll.getViewport().setBackground(BG_CARD);

        card.add(lbl,    BorderLayout.NORTH);
        card.add(scroll, BorderLayout.CENTER);
        return card;
    }

    // ── Status bar ────────────────────────────────────────────────────

    private JPanel buildStatusBar() {
        JPanel bar = new JPanel(new BorderLayout(12, 0));
        bar.setBackground(BG_PANEL);
        bar.setBorder(new CompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, BORDER_COLOR),
                new EmptyBorder(6, 16, 6, 16)
        ));

        lblStatus = new JLabel("Ready  •  Select a project to begin");
        lblStatus.setFont(FONT_SMALL);
        lblStatus.setForeground(TEXT_SECONDARY);

        lblRepairedCopy = new JLabel("");
        lblRepairedCopy.setFont(FONT_SMALL);
        lblRepairedCopy.setForeground(COL_LOW);

        JPanel leftBox = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        leftBox.setOpaque(false);
        leftBox.add(lblStatus);
        leftBox.add(lblRepairedCopy);

        JPanel rightBox = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 0));
        rightBox.setOpaque(false);

        lblServerStatus = new JLabel("Socket Server: Stopped");
        lblServerStatus.setFont(FONT_SMALL);
        lblServerStatus.setForeground(new Color(0x94, 0xA3, 0xB8));

        progressBar = new JProgressBar(0, 100);
        progressBar.setPreferredSize(new Dimension(240, 14));
        progressBar.setStringPainted(true);
        progressBar.setString("");
        progressBar.setForeground(ACCENT_BLUE);
        progressBar.setBackground(BG_CARD);

        rightBox.add(lblServerStatus);
        rightBox.add(progressBar);

        bar.add(leftBox,  BorderLayout.WEST);
        bar.add(rightBox, BorderLayout.EAST);
        return bar;
    }

    // ── Actions: File Chooser & Tree Population ────────────────────────────────

    public void loadProject(Path path) {
        if (path == null || !Files.isDirectory(path)) {
            setStatus("Invalid project directory: " + path);
            return;
        }
        selectedProject = path.toAbsolutePath().normalize();
        if (lblProjectPath != null) {
            lblProjectPath.setText(truncatePath(selectedProject.toString(), 50));
            lblProjectPath.setForeground(TEXT_PRIMARY);
        }
        if (btnScan != null) btnScan.setEnabled(true);
        setStatus("Project loaded: " + selectedProject.getFileName());
        populateProjectTree(selectedProject);
        log.info("Project loaded: {}", selectedProject);
    }

    private void chooseProject() {
        JFileChooser fc = new JFileChooser(FileSystemView.getFileSystemView().getHomeDirectory());
        fc.setDialogTitle("Select Project Root Directory");
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        fc.setAcceptAllFileFilterUsed(false);

        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            File dir = fc.getSelectedFile();
            loadProject(dir.toPath());
        }
    }

    private void populateProjectTree(Path root) {
        DefaultMutableTreeNode rootNode = new DefaultMutableTreeNode(root.getFileName().toString());
        buildTreeNode(root, rootNode, 0);
        treeModel.setRoot(rootNode);
        projectTree.expandRow(0);
    }

    private void buildTreeNode(Path dir, DefaultMutableTreeNode parentNode, int depth) {
        if (depth > 5) return;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path child : stream) {
                String name = child.getFileName().toString();
                if (name.startsWith(".") || name.equals("target") || name.equals("build")) continue;
                if (Files.isDirectory(child)) {
                    DefaultMutableTreeNode dirNode = new DefaultMutableTreeNode(name);
                    parentNode.add(dirNode);
                    buildTreeNode(child, dirNode, depth + 1);
                } else if (name.endsWith(".java") || name.endsWith(".xml")) {
                    parentNode.add(new DefaultMutableTreeNode(name));
                }
            }
        } catch (IOException ignored) {}
    }

    // ── Scan Workflow (SwingWorker) ───────────────────────────────────────────

    public SwingWorker<BugReport, ScanProgress> runScan() {
        return runScan(null);
    }

    public SwingWorker<BugReport, ScanProgress> runScan(Runnable onDone) {
        if (selectedProject == null) return null;

        btnScan.setEnabled(false);
        if (btnPreviewPlans != null) btnPreviewPlans.setEnabled(false);
        btnRepair.setEnabled(false);
        btnExport.setEnabled(false);
        btnSaveDb.setEnabled(false);
        currentSessionId = null;
        if (lblRepairedCopy != null) {
            lblRepairedCopy.setText("");
            lblRepairedCopy.setToolTipText(null);
        }
        if (lblRepairedLocation != null) {
            lblRepairedLocation.setText("Repaired Project: (run Auto-Repair to generate an isolated repaired copy)");
            lblRepairedLocation.setForeground(TEXT_SECONDARY);
        }
        if (btnOpenRepaired != null) {
            btnOpenRepaired.setEnabled(false);
        }
        progressBar.setValue(0);
        progressBar.setString("Scanning…");
        tableModel.clearIssues();
        resetStats();
        setStatus("Scanning: " + selectedProject.getFileName() + "  …");

        SwingWorker<BugReport, ScanProgress> worker = new SwingWorker<>() {
            final ProjectScanner scanner = new BasicProjectScanner();

            @Override
            protected BugReport doInBackground() throws Exception {
                return scanner.scan(selectedProject, (fileName, processed, total) ->
                        publish(new ScanProgress(fileName, processed, total)));
            }

            @Override
            protected void process(List<ScanProgress> chunks) {
                ScanProgress latest = chunks.get(chunks.size() - 1);
                int pct = latest.total > 0
                        ? (int) ((latest.processed / (double) latest.total) * 100)
                        : 0;
                progressBar.setValue(pct);
                progressBar.setString(pct + "%");
                setStatus("Scanning: " + latest.fileName + " (" + latest.processed + "/" + latest.total + ")");
            }

            @Override
            protected void done() {
                try {
                    lastReport = get();
                    populateResults(lastReport);
                    if (btnPreviewPlans != null) btnPreviewPlans.setEnabled(true);
                    btnRepair.setEnabled(true);
                    btnExport.setEnabled(true);
                    btnSaveDb.setEnabled(true);
                    progressBar.setValue(100);
                    progressBar.setString("Done");
                    setStatus(String.format("Scan complete — %d issues found in %d files  (%d ms)",
                            lastReport.getTotalIssues(),
                            lastReport.getFilesScanned(),
                            lastReport.getScanDurationMs()));
                    log.info("Scan complete: {}", lastReport);
                } catch (Exception ex) {
                    log.error("Scan failed", ex);
                    setStatus("Scan failed: " + ex.getMessage());
                    progressBar.setValue(0);
                    progressBar.setString("");
                    showErrorDialog("Scan failed:\n" + ex.getMessage(), "AutoDebug — Scan Error");
                } finally {
                    btnScan.setEnabled(true);
                    if (onDone != null) onDone.run();
                }
            }
        };

        worker.execute();
        return worker;
    }

    // ── Repair Workflow (SwingWorker) ─────────────────────────────────────────

    public record RepairAndVerifyResult(
            RepairEngine.RepairResult repairResult,
            VerificationEngine.VerificationResult verificationResult,
            Path isolatedRoot
    ) {}

    public SwingWorker<List<RepairPlan>, Void> previewRepairPlans() {
        if (lastReport == null) return null;
        final boolean useAi = rbAiRepair != null && rbAiRepair.isSelected();
        if (btnPreviewPlans != null) btnPreviewPlans.setEnabled(false);
        btnRepair.setEnabled(false);
        setStatus(useAi
                ? "Generating context-aware repair plans (AI-Powered mode)…"
                : "Generating context-aware repair plans (Rule-Based mode)…");
        progressBar.setIndeterminate(true);

        SwingWorker<List<RepairPlan>, Void> worker = new SwingWorker<>() {
            final DefaultRepairEngine repairEngine = new DefaultRepairEngine();

            @Override
            protected List<RepairPlan> doInBackground() {
                return repairEngine.generateRepairPlans(lastReport, useAi);
            }

            @Override
            protected void done() {
                progressBar.setIndeterminate(false);
                if (btnPreviewPlans != null) btnPreviewPlans.setEnabled(true);
                btnRepair.setEnabled(true);
                try {
                    List<RepairPlan> plans = get();
                    showIssueDetail();
                    long applicableCount = plans.stream().filter(RepairPlan::applicable).count();
                    setStatus(String.format("Generated %d repair plan(s) (%d applicable) — review before applying.",
                            plans.size(), applicableCount));
                    if (!suppressDialogsForTesting && !GraphicsEnvironment.isHeadless()) {
                        openRepairPlanReviewDialog(plans, useAi);
                    }
                } catch (Exception ex) {
                    log.error("Repair plan generation failed", ex);
                    setStatus("Repair plan generation failed: " + ex.getMessage());
                    showErrorDialog("Failed to generate repair plans:\n" + ex.getMessage(),
                            "AutoDebug — Repair Plan Error");
                }
            }
        };
        worker.execute();
        return worker;
    }

    private void openRepairPlanReviewDialog(List<RepairPlan> plans, boolean useAi) {
        JDialog dialog = new JDialog(this, "Review Proposed Repair Plans", true);
        dialog.setSize(1020, 640);
        dialog.setLocationRelativeTo(this);
        dialog.getContentPane().setBackground(BG_DARK);
        dialog.setLayout(new BorderLayout(10, 10));

        OpenAIRepairProvider aiInfo = new OpenAIRepairProvider();
        String bannerText = useAi && !aiInfo.isAvailable()
                ? "AI-Powered mode requested, but " + aiInfo.getUnavailableReason()
                : (useAi
                    ? "Mode: AI-Powered (" + aiInfo.getProviderName() + ") with JavaParser validation & rule-based fallback."
                    : "Mode: Rule-Based context-aware AST repair. Original project files remain untouched until you apply.");
        JLabel banner = new JLabel(bannerText);
        banner.setFont(FONT_SMALL);
        banner.setForeground(useAi && !aiInfo.isAvailable() ? COL_MEDIUM : ACCENT_BLUE);
        banner.setBorder(new EmptyBorder(10, 14, 0, 14));
        dialog.add(banner, BorderLayout.NORTH);

        List<RepairPlan> mutablePlans = new ArrayList<>(plans);
        AbstractTableModel planModel = new AbstractTableModel() {
            private final String[] cols = {"Apply", "Line", "Type", "Category", "Engine / Strategy", "Proposed Solution"};
            @Override public int getRowCount() { return mutablePlans.size(); }
            @Override public int getColumnCount() { return cols.length; }
            @Override public String getColumnName(int c) { return cols[c]; }
            @Override public Class<?> getColumnClass(int c) { return c == 0 ? Boolean.class : String.class; }
            @Override public boolean isCellEditable(int r, int c) { return c == 0 && mutablePlans.get(r).applicable(); }
            @Override public Object getValueAt(int r, int c) {
                RepairPlan p = mutablePlans.get(r);
                return switch (c) {
                    case 0 -> p.applicable() && p.approved();
                    case 1 -> String.valueOf(p.lineNumber());
                    case 2 -> p.issueType().name();
                    case 3 -> p.category().name();
                    case 4 -> (p.aiPowered() ? "[AI] " : "[Rule] ") + p.strategyName();
                    case 5 -> p.proposedSolution();
                    default -> "";
                };
            }
            @Override public void setValueAt(Object val, int r, int c) {
                if (c == 0 && val instanceof Boolean b) {
                    mutablePlans.set(r, mutablePlans.get(r).withApproved(b));
                    fireTableCellUpdated(r, c);
                }
            }
        };

        JTable planTable = new JTable(planModel);
        planTable.setRowHeight(26);
        planTable.setFont(FONT_BODY);
        planTable.setBackground(BG_CARD);
        planTable.setForeground(TEXT_PRIMARY);
        planTable.setGridColor(BORDER_COLOR);
        planTable.getColumnModel().getColumn(0).setMaxWidth(55);
        planTable.getColumnModel().getColumn(1).setMaxWidth(55);
        planTable.getColumnModel().getColumn(2).setPreferredWidth(105);
        planTable.getColumnModel().getColumn(3).setPreferredWidth(135);
        planTable.getColumnModel().getColumn(4).setPreferredWidth(210);
        planTable.getColumnModel().getColumn(5).setPreferredWidth(380);

        JTextArea txtPlanDetail = new JTextArea();
        txtPlanDetail.setEditable(false);
        txtPlanDetail.setFont(FONT_MONO);
        txtPlanDetail.setBackground(BG_CARD);
        txtPlanDetail.setForeground(TEXT_PRIMARY);
        txtPlanDetail.setLineWrap(true);
        txtPlanDetail.setWrapStyleWord(true);
        txtPlanDetail.setBorder(new EmptyBorder(8, 10, 8, 10));

        planTable.getSelectionModel().addListSelectionListener(e -> {
            int row = planTable.getSelectedRow();
            if (row >= 0 && row < mutablePlans.size()) {
                RepairPlan p = mutablePlans.get(row);
                txtPlanDetail.setText(formatRepairPlan(p, null));
                txtPlanDetail.setCaretPosition(0);
            }
        });
        if (!mutablePlans.isEmpty()) {
            planTable.setRowSelectionInterval(0, 0);
        }

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT,
                new JScrollPane(planTable), new JScrollPane(txtPlanDetail));
        split.setDividerLocation(240);
        split.setBorder(new EmptyBorder(0, 14, 0, 14));
        dialog.add(split, BorderLayout.CENTER);

        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 10));
        footer.setBackground(BG_PANEL);
        JButton btnCancel = styledButton("Close", new Color(0x64, 0x74, 0x8B));
        btnCancel.addActionListener(e -> dialog.dispose());
        JButton btnApplyApproved = styledButton("Apply Approved Repairs", new Color(0x22, 0xC5, 0x5E));
        btnApplyApproved.addActionListener(e -> {
            dialog.dispose();
            applyApprovedPlans(mutablePlans);
        });
        footer.add(btnCancel);
        footer.add(btnApplyApproved);
        dialog.add(footer, BorderLayout.SOUTH);

        dialog.setVisible(true);
    }

    private SwingWorker<RepairAndVerifyResult, Void> applyApprovedPlans(List<RepairPlan> approvedPlans) {
        final boolean inPlaceMode = rbDirectMode != null && rbDirectMode.isSelected();
        btnRepair.setEnabled(false);
        if (btnPreviewPlans != null) btnPreviewPlans.setEnabled(false);
        setStatus("Applying approved repair plans and running verification…");
        progressBar.setIndeterminate(true);

        SwingWorker<RepairAndVerifyResult, Void> worker = new SwingWorker<>() {
            final DefaultRepairEngine repairEngine = new DefaultRepairEngine();
            final VerificationEngine verifier = new DefaultVerificationEngine();

            @Override
            protected RepairAndVerifyResult doInBackground() {
                lastReport.setRepairPlans(approvedPlans);
                RepairEngine.RepairResult rep = repairEngine.applyRepairPlans(lastReport, approvedPlans, inPlaceMode, null);
                VerificationEngine.VerificationResult ver = verifier.verify(lastReport);
                try {
                    if (currentSessionId == null) {
                        currentSessionId = sessionDAO.saveBugReport(lastReport);
                    } else {
                        sessionDAO.saveRepairState(currentSessionId, lastReport);
                    }
                    sessionDAO.saveVerificationState(currentSessionId, lastReport, ver, verificationDAO);
                } catch (SQLException e) {
                    log.warn("Could not auto-persist reviewed repair results: {}", e.getMessage());
                }
                return new RepairAndVerifyResult(rep, ver, lastReport.getRepairedRoot());
            }

            @Override
            protected void done() {
                progressBar.setIndeterminate(false);
                btnRepair.setEnabled(true);
                if (btnPreviewPlans != null) btnPreviewPlans.setEnabled(true);
                try {
                    handleRepairAndVerifyDone(get(), null);
                } catch (Exception ex) {
                    log.error("Applying approved repairs failed", ex);
                    setStatus("Repair/Verification error: " + ex.getMessage());
                }
            }
        };
        worker.execute();
        return worker;
    }

    public SwingWorker<RepairAndVerifyResult, Void> runRepair() {
        return runRepair(null);
    }

    public SwingWorker<RepairAndVerifyResult, Void> runRepair(Runnable onDone) {
        if (lastReport == null) return null;

        final boolean inPlaceMode = rbDirectMode != null && rbDirectMode.isSelected();
        final boolean useAi = rbAiRepair != null && rbAiRepair.isSelected();
        btnRepair.setEnabled(false);
        if (btnPreviewPlans != null) btnPreviewPlans.setEnabled(false);
        setStatus(inPlaceMode
                ? "Backing up project and repairing original files…"
                : (useAi
                    ? "Running context-aware repair (AI-Powered with rule-based fallback) on isolated copy…"
                    : "Running context-aware auto-repair on separate repaired copy…"));
        progressBar.setIndeterminate(true);

        SwingWorker<RepairAndVerifyResult, Void> worker = new SwingWorker<>() {
            final DefaultRepairEngine repairEngine = new DefaultRepairEngine();
            final VerificationEngine verifier = new DefaultVerificationEngine();

            @Override
            protected RepairAndVerifyResult doInBackground() {
                RepairEngine.RepairResult repairResult = repairEngine.repair(lastReport, null, inPlaceMode, useAi);
                VerificationEngine.VerificationResult verificationResult = verifier.verify(lastReport);
                try {
                    if (currentSessionId == null) {
                        currentSessionId = sessionDAO.saveBugReport(lastReport);
                        sessionDAO.saveVerificationState(currentSessionId, lastReport, verificationResult, verificationDAO);
                    } else {
                        sessionDAO.saveRepairState(currentSessionId, lastReport);
                        sessionDAO.saveVerificationState(currentSessionId, lastReport, verificationResult, verificationDAO);
                    }
                    log.info("Persisted repair and verification results to database (sessionId={})", currentSessionId);
                } catch (SQLException e) {
                    log.warn("Could not auto-persist repair/verification state (sessionId={}): {}",
                            currentSessionId, e.getMessage());
                }
                return new RepairAndVerifyResult(repairResult, verificationResult, lastReport.getRepairedRoot());
            }

            @Override
            protected void done() {
                progressBar.setIndeterminate(false);
                try {
                    handleRepairAndVerifyDone(get(), onDone);
                } catch (Exception ex) {
                    log.error("Repair or verification failed", ex);
                    setStatus("Repair/Verification error: " + ex.getMessage());
                    btnRepair.setEnabled(true);
                    if (btnPreviewPlans != null) btnPreviewPlans.setEnabled(true);
                    if (onDone != null) onDone.run();
                }
            }
        };

        worker.execute();
        return worker;
    }

    private void handleRepairAndVerifyDone(RepairAndVerifyResult res, Runnable onDone) {
        try {
            RepairEngine.RepairResult rep = res.repairResult();
            VerificationEngine.VerificationResult ver = res.verificationResult();

            String previouslySelectedId = getSelectedIssueId();
            populateResults(lastReport);
            restoreSelectedIssue(previouslySelectedId);

            lblRepairsAttempted.setText(String.valueOf(rep.attempted()));
            lblRepairsSucceeded.setText(String.valueOf(rep.applied()));
            lblRepairsFailed.setText(String.valueOf(rep.repairFailed()));
            lblRepairsFailed.setToolTipText("Genuinely failed repairs: " + rep.repairFailed());
            if (lblRepairsSkipped != null) {
                lblRepairsSkipped.setText(String.valueOf(rep.skipped()));
                lblRepairsSkipped.setToolTipText("Skipped (no safe automated strategy or code-quality finding): " + rep.skipped());
            }
            if (lblRepairsUnverifiable != null) {
                lblRepairsUnverifiable.setText(String.valueOf(ver.unverifiableCount()));
            }
            updateRepairedLocationUI(res.isolatedRoot());

            boolean noRepairsApplied = rep.applied() == 0 && rep.repairFailed() == 0;
            if (noRepairsApplied) {
                lblVerificationResult.setText("NO REPAIRS");
                lblVerificationResult.setForeground(COL_MEDIUM);
            } else if (ver.isFullyVerified()) {
                lblVerificationResult.setText("PASSED");
                lblVerificationResult.setForeground(COL_LOW);
            } else if (ver.verifiedCount() > 0 && ver.failedCount() == 0) {
                lblVerificationResult.setText("PARTIAL (" + ver.verifiedCount() + ")");
                lblVerificationResult.setForeground(COL_MEDIUM);
            } else if (ver.failedCount() > 0) {
                lblVerificationResult.setText("FAILED");
                lblVerificationResult.setForeground(COL_CRITICAL);
            } else {
                lblVerificationResult.setText("UNVERIFIABLE");
                lblVerificationResult.setForeground(COL_MEDIUM);
            }

            showIssueDetail();
            refreshRecentScansList();

            if (noRepairsApplied) {
                setStatus(String.format("No repairable issues applied: %d skipped (0 applied, 0 failed) | Session saved",
                        rep.skipped()));
                showWarningDialog(String.format("""
                                No Repairable Issues Were Applied!
                                
                                • Attempted: %d
                                • Applied: 0
                                • Skipped (no safe automated strategy or code-quality finding): %d
                                • Isolated Copy: %s
                                
                                Active context-aware defect repair strategies:
                                • NullPointerRepairStrategy (NULL_POINTER: nullable variable dereference)
                                • ArrayIndexOutOfBoundsRepairStrategy (LOGIC_ERROR: bounds check / off-by-one)
                                • DivisionByZeroRepairStrategy (LOGIC_ERROR: zero-divisor guard)
                                • StringComparisonRepairStrategy (LOGIC_ERROR: String == / !=)
                                • EmptyCatchRepairStrategy (UNHANDLED_EXCEPTION: contextual logging)
                                • ResourceLeakRepairStrategy (RESOURCE_LEAK: safe local Closeable)
                                
                                Note: Magic numbers are classified as CODE_QUALITY findings and are
                                intentionally NOT extracted automatically into constants.
                                
                                Original project files were left untouched.
                                """,
                                rep.attempted(),
                                rep.skipped(),
                                res.isolatedRoot() != null ? res.isolatedRoot().toAbsolutePath() : "N/A"),
                        "AutoDebug — No Repairable Issues Applied");
            } else if (ver.isFullyVerified()) {
                setStatus(String.format("Repaired & Verified: %d applied, %d verified, %d failed, %d unverifiable | %s",
                        rep.applied(), ver.verifiedCount(), ver.failedCount(), ver.unverifiableCount(), ver.details()));
                showInfoDialog(String.format("""
                                Auto-Repair & Verification Complete!
                                
                                • Attempted: %d
                                • Applied: %d (Repair Failed: %d, Skipped: %d)
                                • Individually Verified: %d | Failed: %d | Unverifiable: %d
                                • Repaired Project Location: %s
                                %s
                                
                                Verification Status: PASSED
                                • Compilation: %s
                                • Tests: %s (Ran: %d, Failed: %d)
                                • Details: %s
                                """,
                                rep.attempted(),
                                rep.applied(),
                                rep.repairFailed(),
                                rep.skipped(),
                                ver.verifiedCount(),
                                ver.failedCount(),
                                ver.unverifiableCount(),
                                res.isolatedRoot() != null ? res.isolatedRoot().toAbsolutePath() : "N/A",
                                lastReport.getBackupRoot() != null
                                        ? "• Backup Saved At: " + lastReport.getBackupRoot().toAbsolutePath() + "\n                                • Mode: Original files repaired directly"
                                        : "• Mode: Original project files left untouched",
                                ver.compilationPassed() ? "Passed" : "Failed",
                                ver.testsPassed() ? "Passed" : "Failed",
                                ver.testTotal(),
                                ver.testFailed(),
                                ver.details()),
                        "AutoDebug — Repair & Verification Succeeded");
            } else {
                setStatus("Repair verification finished with issues: " + ver.details());
                showWarningDialog(String.format("""
                                Auto-Repair Verification Notice!
                                
                                • Attempted: %d | Applied: %d | Repair Failed: %d | Skipped: %d
                                • Individually Verified: %d | Failed: %d | Unverifiable: %d
                                • Repaired Project Location: %s
                                
                                Verification Status: %s
                                • Compilation: %s
                                • Tests: %s (Ran: %d, Failed: %d)
                                • New Compile Errors: %d | New Test Failures: %d
                                • Details: %s
                                
                                Only repairs with real passing evidence were marked VERIFIED.
                                Original project files were not modified (unless In-Place mode was chosen).
                                """,
                                rep.attempted(),
                                rep.applied(),
                                rep.repairFailed(),
                                rep.skipped(),
                                ver.verifiedCount(),
                                ver.failedCount(),
                                ver.unverifiableCount(),
                                res.isolatedRoot() != null ? res.isolatedRoot().toAbsolutePath() : "N/A",
                                ver.failedCount() > 0 ? "FAILED" : "UNVERIFIABLE",
                                ver.compilationPassed() ? "Passed" : "Failed",
                                ver.testsPassed() ? "Passed" : "Failed",
                                ver.testTotal(),
                                ver.testFailed(),
                                ver.newlyIntroducedCompileErrors(),
                                ver.newlyIntroducedTestFailures(),
                                ver.details()),
                        "AutoDebug — Verification Notice");
            }
        } finally {
            btnRepair.setEnabled(true);
            if (btnPreviewPlans != null) btnPreviewPlans.setEnabled(true);
            if (onDone != null) onDone.run();
        }
    }

    // ── Priority 1: JDBC Database Operations ──────────────────────────────────

    public SwingWorker<String, Void> saveScanToDatabase() {
        return saveScanToDatabase(null);
    }

    public SwingWorker<String, Void> saveScanToDatabase(Runnable onDone) {
        if (lastReport == null) return null;
        setStatus("Saving scan to database via JDBC…");

        SwingWorker<String, Void> worker = new SwingWorker<>() {
            @Override
            protected String doInBackground() throws SQLException {
                if (currentSessionId != null && sessionDAO.loadBugReport(currentSessionId).isPresent()) {
                    sessionDAO.saveRepairState(currentSessionId, lastReport);
                    return currentSessionId;
                }
                return sessionDAO.saveBugReport(lastReport);
            }

            @Override
            protected void done() {
                try {
                    String sessionId = get();
                    currentSessionId = sessionId;
                    setStatus("Scan saved to database with Session ID: " + sessionId);
                    refreshRecentScansList();
                    showInfoDialog("Scan session successfully saved to Database via JDBC!\nSession ID: " + sessionId,
                            "JDBC Database Save Succeeded");
                } catch (Exception e) {
                    log.error("Failed to save scan to database", e);
                    setStatus("Database save error: " + e.getMessage());
                } finally {
                    if (onDone != null) onDone.run();
                }
            }
        };
        worker.execute();
        return worker;
    }

    private void refreshRecentScansList() {
        SwingWorker<List<ScanSessionDAO.SessionSummary>, Void> worker = new SwingWorker<>() {
            @Override
            protected List<ScanSessionDAO.SessionSummary> doInBackground() throws SQLException {
                return sessionDAO.getRecentSessions(25);
            }

            @Override
            protected void done() {
                try {
                    cachedSessions = get();
                    recentScansModel.clear();
                    for (ScanSessionDAO.SessionSummary s : cachedSessions) {
                        recentScansModel.addElement(String.format("%s (%d issues, %d files)",
                                s.projectName(), s.totalIssues(), s.filesScanned()));
                    }
                } catch (Exception ignored) {}
            }
        };
        worker.execute();
    }

    private void loadScanFromSummary(ScanSessionDAO.SessionSummary summary) {
        setStatus("Loading scan session " + summary.id() + " from database…");
        SwingWorker<BugReport, Void> worker = new SwingWorker<>() {
            @Override
            protected BugReport doInBackground() throws SQLException {
                return sessionDAO.loadBugReport(summary.id()).orElse(null);
            }

            @Override
            protected void done() {
                try {
                    BugReport report = get();
                    if (report != null) {
                        lastReport = report;
                        currentSessionId = summary.id();
                        selectedProject = report.getProjectRoot();
                        lblProjectPath.setText(truncatePath(selectedProject.toString(), 50));
                        populateResults(report);
                        if (btnPreviewPlans != null) btnPreviewPlans.setEnabled(true);
                        btnRepair.setEnabled(true);
                        btnExport.setEnabled(true);
                        btnSaveDb.setEnabled(true);
                        setStatus("Loaded past scan for project: " + report.getProjectName());
                    }
                } catch (Exception e) {
                    setStatus("Failed to load scan: " + e.getMessage());
                }
            }
        };
        worker.execute();
    }

    private void showDatabaseInspector() {
        DatabaseManager.DatabaseStatus status = DatabaseManager.getInstance().checkStatus();
        int projCount = 0, sessCount = 0, issueCount = 0, repCount = 0, verCount = 0, issueVerCount = 0;
        try (Connection conn = DatabaseManager.getInstance().getConnection()) {
            try (Statement s = conn.createStatement()) {
                try (ResultSet rs = s.executeQuery("SELECT count(*) FROM projects")) { if (rs.next()) projCount = rs.getInt(1); }
                try (ResultSet rs = s.executeQuery("SELECT count(*) FROM scan_sessions")) { if (rs.next()) sessCount = rs.getInt(1); }
                try (ResultSet rs = s.executeQuery("SELECT count(*) FROM bug_issues")) { if (rs.next()) issueCount = rs.getInt(1); }
                try (ResultSet rs = s.executeQuery("SELECT count(*) FROM repair_records")) { if (rs.next()) repCount = rs.getInt(1); }
                try (ResultSet rs = s.executeQuery("SELECT count(*) FROM verification_records")) { if (rs.next()) verCount = rs.getInt(1); }
                try (ResultSet rs = s.executeQuery("SELECT count(*) FROM issue_verification_records")) { if (rs.next()) issueVerCount = rs.getInt(1); }
            }
        } catch (Exception ignored) {}

        String info = String.format("""
                AutoDebug JDBC Database Inspector:
                
                • Connection Status: %s
                • Database Product: %s
                • Product Version: %s
                • Active JDBC URL: %s
                • Connected User: %s
                
                Entity Record Counts (via java.sql.Statement & ResultSet):
                • Projects Table: %d rows
                • Scan Sessions Table: %d rows
                • Bug Issues Table: %d rows
                • Repair Records Table: %d rows
                • Verification Records Table: %d rows
                • Issue Verification Records Table: %d rows
                
                Driver Configuration:
                • MySQL & H2 Dual Compatibility Enabled
                • Transactions with setAutoCommit(false) & rollback()
                """,
                status.connected() ? "CONNECTED (OK)" : "DISCONNECTED (" + status.errorMessage() + ")",
                status.databaseProductName(),
                status.databaseProductVersion(),
                status.jdbcUrl(),
                status.username(),
                projCount, sessCount, issueCount, repCount, verCount, issueVerCount
        );
        JTextArea ta = new JTextArea(info);
        ta.setFont(FONT_MONO);
        ta.setEditable(false);
        ta.setBackground(BG_CARD);
        ta.setForeground(TEXT_PRIMARY);
        JScrollPane sp = new JScrollPane(ta);
        sp.setPreferredSize(new Dimension(580, 360));
        JOptionPane.showMessageDialog(this, sp, "JDBC Database Inspector", JOptionPane.INFORMATION_MESSAGE);
    }

    // ── Priority 2: Networking Operations (Sockets) ───────────────────────────

    private void startSocketServer(int port) {
        if (tcpServer != null && tcpServer.isRunning()) {
            JOptionPane.showMessageDialog(this, "TCP Server is already running on port " + tcpServer.getBoundPort(), "Server Running", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        try {
            tcpServer = new AutoDebugServer(port);
            tcpServer.start();
            lblServerStatus.setText("Socket Server: Port " + port + " (Online)");
            lblServerStatus.setForeground(new Color(0x34, 0xD3, 0x99));
            setStatus("TCP Socket Server listening on port " + port);
            if (lblSocketServerState != null) {
                lblSocketServerState.setText("Server: Port " + port);
                lblSocketServerState.setForeground(new Color(0x34, 0xD3, 0x99));
                btnStartServer.setEnabled(false);
                btnStopServer.setEnabled(true);
            }
        } catch (IOException e) {
            JOptionPane.showMessageDialog(this, "Failed to start server: " + e.getMessage(), "Server Error", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void stopSocketServer() {
        if (tcpServer != null) {
            tcpServer.stop();
            tcpServer = null;
            lblServerStatus.setText("Socket Server: Stopped");
            lblServerStatus.setForeground(TEXT_SECONDARY);
            setStatus("TCP Socket Server stopped");
            if (lblSocketServerState != null) {
                lblSocketServerState.setText("Server: Stopped");
                lblSocketServerState.setForeground(TEXT_SECONDARY);
                btnStartServer.setEnabled(true);
                btnStopServer.setEnabled(false);
            }
        }
    }

    private void showNetworkDiagnostics() {
        setStatus("Running network diagnostics…");
        new SwingWorker<String, Void>() {
            @Override
            protected String doInBackground() {
                String host = NetworkUtils.getLocalHostName();
                String ip = NetworkUtils.getLocalHostAddress();
                boolean reachable = NetworkUtils.isHostReachable("localhost", 1000);
                NetworkHealthChecker.HealthResult hr = NetworkHealthChecker.checkEndpoint("http://localhost:8080/servlet/api/status", 1000);
                return String.format("""
                        AutoDebug Network Diagnostics:
                        
                        • Local Host Name: %s
                        • Local Host IP: %s
                        • Loopback Reachable: %s
                        • Web Server (port 8080): %s (Status: %d, Latency: %d ms)
                        • Socket Server: %s
                        """,
                        host, ip, reachable ? "Yes" : "No",
                        hr.reachable() ? "Online" : "Offline", hr.statusCode(), hr.latencyMs(),
                        (tcpServer != null && tcpServer.isRunning()) ? "Running on port " + tcpServer.getBoundPort() : "Stopped"
                );
            }

            @Override
            protected void done() {
                try {
                    setStatus("Network diagnostics complete.");
                    showInfoDialog(get(), "Network Diagnostics");
                } catch (Exception e) {
                    setStatus("Network diagnostics failed: " + e.getMessage());
                }
            }
        }.execute();
    }

    private void openWebUrl(String url) {
        try {
            Desktop.getDesktop().browse(URI.create(url));
        } catch (Exception e) {
            JOptionPane.showMessageDialog(this,
                    "Web Console URL:\n" + url + "\n\nMake sure web server is started (`--web` mode).",
                    "Web Console", JOptionPane.INFORMATION_MESSAGE);
        }
    }

    private void showEvaluationGuide() {
        String text = """
                AutoDebug — Primary Syllabus Evaluation Guide:
                
                1. PRIORITY ONE — JDBC (java.sql):
                • DatabaseManager: Connection factory, DriverManager, Statement DDL, ACID transactions.
                • DAOs: PreparedStatement & ResultSet queries (ProjectDAO, ScanSessionDAO, BugIssueDAO, RepairDAO, VerificationDAO).
                • Supports MySQL and embedded H2 seamlessly.
                
                2. PRIORITY TWO — SOCKET PROGRAMMING:
                • AutoDebugServer: ServerSocket on port 9876, multi-threaded client handler pool.
                • AutoDebugClient: Socket client with timeout handling.
                • Protocol: PING, STATUS, SCAN, GET_SCAN_HISTORY, GET_ISSUES, REPAIR, VERIFY, EXPORT_REPORT, QUIT.
                • Live GUI Socket Console available under 'Sockets' tab!
                
                3. PRIORITY THREE — SERVLET PROGRAMMING:
                • AutoDebugRestServlet: HttpServlet lifecycle (init, service, doGet, doPost, destroy), ServletConfig, ServletContext.
                • Endpoints: /servlet/api/status, /servlet/api/projects, /servlet/api/scan, /servlet/api/scans, /servlet/api/issues.
                • MVC Servlets: DashboardServlet, ScanServlet, ScanResultsServlet, RepairServlet with JSP views.
                """;
        JTextArea ta = new JTextArea(text);
        ta.setFont(FONT_MONO);
        ta.setEditable(false);
        JScrollPane sp = new JScrollPane(ta);
        sp.setPreferredSize(new Dimension(680, 480));
        JOptionPane.showMessageDialog(this, sp, "AutoDebug Evaluation Guide", JOptionPane.INFORMATION_MESSAGE);
    }

    private void showAboutDialog() {
        JOptionPane.showMessageDialog(this,
                """
                AutoDebug — Autonomous Software Debugging & Repair Engine
                Version 1.0.0-SNAPSHOT
                
                Evaluation Components:
                • JDBC Database Integration (MySQL / H2)
                • Socket Programming (Multi-threaded Client-Server)
                • Servlet Programming (HTTP REST & MVC Views)
                """,
                "About AutoDebug",
                JOptionPane.INFORMATION_MESSAGE);
    }

    // ── Export Report ─────────────────────────────────────────────────────────

    public void exportReportToFile(Path destination) throws IOException {
        if (lastReport == null) return;
        new com.autodebug.report.BugReportExporter().export(lastReport, destination);
        setStatus("Report exported to: " + destination.toAbsolutePath());
    }

    private void exportReport() {
        if (lastReport == null) return;

        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("Save Bug Report As…");
        fc.setSelectedFile(new File("bug-report.json"));
        if (fc.showSaveDialog(this) == JFileChooser.APPROVE_OPTION) {
            try {
                exportReportToFile(fc.getSelectedFile().toPath());
                showInfoDialog("Report saved to:\n" + fc.getSelectedFile().getAbsolutePath(),
                        "Export Successful");
            } catch (Exception ex) {
                log.error("Export failed", ex);
                showErrorDialog("Export failed: " + ex.getMessage(),
                        "AutoDebug — Export Error");
            }
        }
    }

    // ── Results Population & Details ──────────────────────────────────────────

    private void populateResults(BugReport report) {
        tableModel.setIssues(report.getIssues());
        applyTableFilter();

        if (issueTable.getRowCount() > 0 && issueTable.getSelectedRow() < 0) {
            issueTable.setRowSelectionInterval(0, 0);
        }

        var bySev = report.countBySeverity();
        lblCriticalCount.setText(String.valueOf(bySev.getOrDefault(BugIssue.Severity.CRITICAL, 0L)));
        lblHighCount    .setText(String.valueOf(bySev.getOrDefault(BugIssue.Severity.HIGH,     0L)));
        lblMediumCount  .setText(String.valueOf(bySev.getOrDefault(BugIssue.Severity.MEDIUM,   0L)));
        lblLowCount     .setText(String.valueOf(bySev.getOrDefault(BugIssue.Severity.LOW,      0L)));
        lblTotalCount   .setText(String.valueOf(report.getTotalIssues()));
        lblFilesCount   .setText(String.valueOf(report.getFilesScanned()));
        lblDuration     .setText(report.getScanDurationMs() + "ms");
        if (lblRepairsAttempted != null) {
            lblRepairsAttempted.setText(String.valueOf(report.countAttempted()));
        }
        if (lblRepairsSucceeded != null) {
            lblRepairsSucceeded.setText(String.valueOf(report.countApplied()));
        }
        if (lblRepairsFailed != null) {
            lblRepairsFailed.setText(String.valueOf(report.countRepairFailed()));
        }
        if (lblRepairsSkipped != null) {
            lblRepairsSkipped.setText(String.valueOf(report.countRepairSkipped()));
        }
        if (lblRepairsUnverifiable != null) {
            lblRepairsUnverifiable.setText(String.valueOf(report.countUnverifiable()));
        }
        updateRepairedLocationUI(report.getRepairedRoot());
        if (lblVerificationResult != null) {
            long verified = report.countVerified();
            long failed = report.countVerificationFailed();
            long unverifiable = report.countUnverifiable();
            long applied = report.countApplied();
            if (applied == 0 && report.countAttempted() > 0 && report.countRepairFailed() == 0) {
                lblVerificationResult.setText("NO REPAIRS");
                lblVerificationResult.setForeground(COL_MEDIUM);
            } else if (verified > 0 && failed == 0 && applied == verified) {
                lblVerificationResult.setText("PASSED");
                lblVerificationResult.setForeground(COL_LOW);
            } else if (failed > 0) {
                lblVerificationResult.setText("FAILED");
                lblVerificationResult.setForeground(COL_CRITICAL);
            } else if (unverifiable > 0 && applied > 0) {
                lblVerificationResult.setText("UNVERIFIABLE");
                lblVerificationResult.setForeground(COL_MEDIUM);
            }
        }
    }

    private void resetStats() {
        for (JLabel l : new JLabel[]{lblCriticalCount, lblHighCount, lblMediumCount,
                lblLowCount, lblTotalCount, lblFilesCount,
                lblRepairsAttempted, lblRepairsSucceeded, lblRepairsFailed,
                lblRepairsSkipped, lblRepairsUnverifiable}) {
            if (l != null) l.setText("0");
        }
        if (lblDuration != null) lblDuration.setText("—");
        if (lblVerificationResult != null) {
            lblVerificationResult.setText("—");
            lblVerificationResult.setForeground(TEXT_PRIMARY);
        }
    }

    private void showIssueDetail() {
        int viewRow = issueTable.getSelectedRow();
        if (viewRow < 0) return;
        int modelRow = issueTable.convertRowIndexToModel(viewRow);
        BugIssue issue = tableModel.getIssueAt(modelRow);
        if (issue == null) return;

        String repStatus = issue.isRepaired()
                ? "Repaired (applied to isolated working copy)"
                : ("FAILED".equals(issue.getRepairStatus()) ? "Repair Failed" : "Not Repaired");
        String strategy = issue.getRepairStrategy() != null ? issue.getRepairStrategy() : "NONE";
        VerificationStatus vs = issue.getVerificationStatus();
        String verStatus = vs.name() + (issue.getVerificationReason() != null && !issue.getVerificationReason().isBlank()
                ? " — " + issue.getVerificationReason()
                : "");

        StringBuilder descText = new StringBuilder();
        descText.append("[").append(issue.getSeverity()).append("] ")
                .append(issue.getIssueType()).append("  •  ")
                .append(issue.getCategory()).append("  •  ")
                .append(issue.getSourceType()).append("\n")
                .append("Issue ID: ").append(issue.getId()).append("\n\n")
                .append("Detected Problem:\n").append(issue.getDescription()).append("\n\n")
                .append("Location:\n").append(issue.getFilePath()).append(" (Line ").append(issue.getLineNumber()).append(")\n\n");

        RepairPlan plan = null;
        if (lastReport != null) {
            plan = lastReport.getRepairPlans().stream()
                    .filter(p -> p.issueId() != null && p.issueId().equals(issue.getId()))
                    .findFirst()
                    .orElse(null);
        }
        if (plan != null && plan.rootCause() != null && !plan.rootCause().isBlank()) {
            descText.append("Root Cause:\n").append(plan.rootCause()).append("\n\n");
        }
        descText.append("Repair Strategy:\n").append(strategy).append("\n\n")
                .append("Repair Status:\n").append(repStatus).append("\n\n")
                .append("Verification Status:\n").append(verStatus);

        txtDescription.setText(descText.toString());

        StringBuilder fixText = new StringBuilder();
        if (plan != null) {
            fixText.append(formatRepairPlan(plan, verStatus));
        } else {
            if (issue.getSuggestedFix() != null && !issue.getSuggestedFix().isBlank()) {
                fixText.append("Suggested Fix:\n").append(issue.getSuggestedFix()).append("\n\n");
            }

            if (lastReport != null && issue.isRepaired()) {
                lastReport.getAppliedChanges().stream()
                        .filter(r -> r.issueId().equals(issue.getId()))
                        .findFirst()
                        .ifPresent(change -> {
                            fixText.append("── Applied Repair Modification ──\n");
                            fixText.append("Strategy: ").append(change.strategy()).append("\n");
                            fixText.append("Proposed Solution: ").append(change.description()).append("\n");
                            fixText.append("File: ").append(change.filePath()).append(" (Line ").append(change.lineNumber()).append(")\n\n");
                            fixText.append("--- Original Code:\n").append(change.originalSnippet()).append("\n\n");
                            fixText.append("+++ Repaired Code:\n").append(change.repairedSnippet()).append("\n");
                        });
            } else if ("SKIPPED".equals(issue.getRepairStatus())) {
                fixText.append("── Auto-Repair Skipped (No Code Modified) ──\n");
                fixText.append("Reason: ").append(issue.getVerificationReason() != null
                        ? issue.getVerificationReason()
                        : "No safe automated repair strategy for " + issue.getCategory()).append("\n");
                fixText.append("Active context-aware defect strategies:\n");
                fixText.append("  • NullPointerRepairStrategy (NULL_POINTER: nullable variable dereference)\n");
                fixText.append("  • ArrayIndexOutOfBoundsRepairStrategy (LOGIC_ERROR: bounds check / off-by-one)\n");
                fixText.append("  • DivisionByZeroRepairStrategy (LOGIC_ERROR: zero-divisor guard)\n");
                fixText.append("  • StringComparisonRepairStrategy (LOGIC_ERROR: String == / !=)\n");
                fixText.append("  • EmptyCatchRepairStrategy (UNHANDLED_EXCEPTION: contextual logging)\n");
                fixText.append("  • ResourceLeakRepairStrategy (RESOURCE_LEAK: safe local Closeable)\n");
                fixText.append("  (Magic numbers are CODE_QUALITY findings and are not auto-extracted.)\n");
            } else if ("FAILED".equals(issue.getRepairStatus())) {
                fixText.append("── Auto-Repair Failed (Rolled Back Safely) ──\n");
                fixText.append("Reason: ").append(issue.getVerificationReason() != null
                        ? issue.getVerificationReason()
                        : "Repair failed to apply safely").append("\n");
            }
        }

        txtSuggestedFix.setText(fixText.toString().trim());
        txtDescription .setCaretPosition(0);
        txtSuggestedFix.setCaretPosition(0);
    }

    private static String formatRepairPlan(RepairPlan plan, String verificationStatus) {
        StringBuilder sb = new StringBuilder();
        sb.append("Engine: ").append(plan.aiPowered() ? "AI-Powered LLM" : "Rule-Based Context-Aware AST")
                .append("  •  Strategy: ").append(plan.strategyName()).append("\n\n");
        sb.append("Detected Problem:\n").append(plan.detectedProblem()).append("\n\n");
        sb.append("Root Cause:\n").append(plan.rootCause()).append("\n\n");
        sb.append("Proposed Solution:\n").append(plan.proposedSolution()).append("\n\n");
        sb.append("Original Code:\n").append(plan.originalCode()).append("\n\n");
        sb.append("Repaired Code:\n").append(plan.repairedCode()).append("\n\n");
        sb.append("Repair Explanation:\n").append(plan.explanation()).append("\n");
        if (verificationStatus != null && !verificationStatus.isBlank()) {
            sb.append("\nVerification Status:\n").append(verificationStatus).append("\n");
        }
        return sb.toString();
    }

    private String getSelectedIssueId() {
        int viewRow = issueTable.getSelectedRow();
        if (viewRow < 0) return null;
        int modelRow = issueTable.convertRowIndexToModel(viewRow);
        BugIssue issue = tableModel.getIssueAt(modelRow);
        return issue != null ? issue.getId() : null;
    }

    private void restoreSelectedIssue(String issueId) {
        if (issueTable.getRowCount() == 0) return;
        if (issueId != null) {
            for (int viewRow = 0; viewRow < issueTable.getRowCount(); viewRow++) {
                int modelRow = issueTable.convertRowIndexToModel(viewRow);
                BugIssue issue = tableModel.getIssueAt(modelRow);
                if (issue != null && issueId.equals(issue.getId())) {
                    issueTable.setRowSelectionInterval(viewRow, viewRow);
                    return;
                }
            }
        }
        if (issueTable.getSelectedRow() < 0) {
            issueTable.setRowSelectionInterval(0, 0);
        }
    }

    private boolean suppressDialogsForTesting = false;

    public void setSuppressDialogsForTesting(boolean suppress) {
        this.suppressDialogsForTesting = suppress;
    }

    private void showInfoDialog(String message, String title) {
        if (!suppressDialogsForTesting && !GraphicsEnvironment.isHeadless()) {
            JOptionPane.showMessageDialog(this, message, title, JOptionPane.INFORMATION_MESSAGE);
        }
    }

    private void showWarningDialog(String message, String title) {
        if (!suppressDialogsForTesting && !GraphicsEnvironment.isHeadless()) {
            JOptionPane.showMessageDialog(this, message, title, JOptionPane.WARNING_MESSAGE);
        }
    }

    private void showErrorDialog(String message, String title) {
        if (!suppressDialogsForTesting && !GraphicsEnvironment.isHeadless()) {
            JOptionPane.showMessageDialog(this, message, title, JOptionPane.ERROR_MESSAGE);
        }
    }

    // ── Getters for Functional Verification ───────────────────────────────────

    public Path getSelectedProject() { return selectedProject; }
    public BugReport getLastReport() { return lastReport; }
    public IssueTableModel getTableModel() { return tableModel; }
    public JTable getIssueTable() { return issueTable; }
    public String getStatusText() { return lblStatus != null ? lblStatus.getText() : ""; }
    public String getVerificationResultText() { return lblVerificationResult != null ? lblVerificationResult.getText() : ""; }
    public String getRepairsSucceededText() { return lblRepairsSucceeded != null ? lblRepairsSucceeded.getText() : "0"; }
    public String getRepairsAttemptedText() { return lblRepairsAttempted != null ? lblRepairsAttempted.getText() : "0"; }
    public String getRepairsFailedText() { return lblRepairsFailed != null ? lblRepairsFailed.getText() : "0"; }
    public String getRepairsSkippedText() { return lblRepairsSkipped != null ? lblRepairsSkipped.getText() : "0"; }
    public String getRepairsUnverifiableText() { return lblRepairsUnverifiable != null ? lblRepairsUnverifiable.getText() : "0"; }
    public String getRepairedLocationText() { return lblRepairedLocation != null ? lblRepairedLocation.getText() : ""; }
    public JButton getBtnOpenRepaired() { return btnOpenRepaired; }
    public JRadioButton getRbDirectMode() { return rbDirectMode; }
    public JRadioButton getRbIsolatedMode() { return rbIsolatedMode; }
    public JRadioButton getRbRuleBasedRepair() { return rbRuleBasedRepair; }
    public JRadioButton getRbAiRepair() { return rbAiRepair; }
    public JButton getBtnPreviewPlans() { return btnPreviewPlans; }
    public String getCurrentSessionId() { return currentSessionId; }
    public String getRepairedCopyText() { return lblRepairedCopy != null ? lblRepairedCopy.getText() : ""; }

    private void updateRepairedLocationUI(Path isolatedRoot) {
        if (isolatedRoot != null) {
            String repPath = isolatedRoot.toAbsolutePath().toString();
            boolean isInPlace = lastReport != null
                    && lastReport.getProjectRoot() != null
                    && isolatedRoot.toAbsolutePath().normalize()
                            .equals(lastReport.getProjectRoot().toAbsolutePath().normalize());
            String backupNote = (isInPlace && lastReport.getBackupRoot() != null)
                    ? " (Backup: " + lastReport.getBackupRoot().getFileName() + ")"
                    : "";
            if (lblRepairedCopy != null) {
                lblRepairedCopy.setText((isInPlace ? "• Repaired In-Place: " : "• Repaired Copy: ")
                        + truncatePath(repPath, 38) + backupNote);
                lblRepairedCopy.setToolTipText(isInPlace
                        ? "Repaired original project: " + repPath
                                + (lastReport.getBackupRoot() != null ? " | Backup: " + lastReport.getBackupRoot() : "")
                        : "Isolated repaired project directory: " + repPath);
            }
            if (lblRepairedLocation != null) {
                lblRepairedLocation.setText((isInPlace ? "Repaired Original Project: " : "Repaired Project Copy: ")
                        + repPath + backupNote);
                lblRepairedLocation.setForeground(COL_LOW);
                lblRepairedLocation.setToolTipText(isInPlace && lastReport.getBackupRoot() != null
                        ? "Repaired: " + repPath + " | Backup: " + lastReport.getBackupRoot()
                        : repPath);
            }
            if (btnOpenRepaired != null) {
                btnOpenRepaired.setEnabled(Files.isDirectory(isolatedRoot));
            }
        } else {
            if (lblRepairedCopy != null) {
                lblRepairedCopy.setText("");
                lblRepairedCopy.setToolTipText(null);
            }
            if (lblRepairedLocation != null) {
                lblRepairedLocation.setText("Repaired Project: (run Auto-Repair to generate an isolated repaired copy)");
                lblRepairedLocation.setForeground(TEXT_SECONDARY);
                lblRepairedLocation.setToolTipText(null);
            }
            if (btnOpenRepaired != null) {
                btnOpenRepaired.setEnabled(false);
            }
        }
    }
    public String getTotalCountText() { return lblTotalCount != null ? lblTotalCount.getText() : "0"; }
    public String getDescriptionText() { return txtDescription != null ? txtDescription.getText() : ""; }
    public String getSuggestedFixText() { return txtSuggestedFix != null ? txtSuggestedFix.getText() : ""; }
    public JButton getBtnScan() { return btnScan; }
    public JButton getBtnRepair() { return btnRepair; }
    public JButton getBtnSaveDb() { return btnSaveDb; }
    public JButton getBtnExport() { return btnExport; }

    private void setStatus(String text) {
        lblStatus.setText(text);
    }

    private static String truncatePath(String path, int maxLen) {
        if (path.length() <= maxLen) return path;
        return "…" + path.substring(path.length() - (maxLen - 1));
    }

    private JButton styledButton(String text, Color accent) {
        JButton btn = new JButton(text);
        btn.setFont(FONT_BODY);
        btn.setForeground(Color.WHITE);
        btn.setBackground(accent.darker());
        btn.setBorder(new CompoundBorder(
                BorderFactory.createLineBorder(accent.darker().darker(), 1, true),
                new EmptyBorder(6, 12, 6, 12)
        ));
        btn.setFocusPainted(false);
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        btn.addMouseListener(new MouseAdapter() {
            @Override public void mouseEntered(MouseEvent e) { if (btn.isEnabled()) btn.setBackground(accent); }
            @Override public void mouseExited(MouseEvent e)  { if (btn.isEnabled()) btn.setBackground(accent.darker()); }
        });
        return btn;
    }

    private JButton styledSmallButton(String text, Color accent) {
        JButton btn = new JButton(text);
        btn.setFont(FONT_SMALL);
        btn.setForeground(Color.WHITE);
        btn.setBackground(accent.darker());
        btn.setBorder(new CompoundBorder(
                BorderFactory.createLineBorder(accent.darker().darker(), 1, true),
                new EmptyBorder(3, 6, 3, 6)
        ));
        btn.setFocusPainted(false);
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        btn.addMouseListener(new MouseAdapter() {
            @Override public void mouseEntered(MouseEvent e) { if (btn.isEnabled()) btn.setBackground(accent); }
            @Override public void mouseExited(MouseEvent e)  { if (btn.isEnabled()) btn.setBackground(accent.darker()); }
        });
        return btn;
    }

    // ── Inner record ─────────────────────────────────────────────────────────

    private record ScanProgress(String fileName, int processed, int total) {}

    // ── Table model ──────────────────────────────────────────────────────────

    public static final class IssueTableModel extends AbstractTableModel {

        private static final String[] COLUMNS =
                {"Severity", "Category", "Description", "File", "Line", "Repaired", "Verified"};

        private java.util.List<BugIssue> issues = new java.util.ArrayList<>();

        public void setIssues(java.util.List<BugIssue> list) {
            this.issues = new java.util.ArrayList<>(list);
            fireTableDataChanged();
        }

        public void clearIssues() {
            this.issues = new java.util.ArrayList<>();
            fireTableDataChanged();
        }

        public BugIssue getIssueAt(int row) {
            return (row >= 0 && row < issues.size()) ? issues.get(row) : null;
        }

        @Override public int getRowCount()    { return issues.size(); }
        @Override public int getColumnCount() { return COLUMNS.length; }
        @Override public String getColumnName(int col) { return COLUMNS[col]; }

        @Override
        public Object getValueAt(int row, int col) {
            BugIssue i = issues.get(row);
            return switch (col) {
                case 0 -> i.getSeverity().name();
                case 1 -> i.getCategory().name().replace('_', ' ');
                case 2 -> i.getDescription();
                case 3 -> shortenPath(i.getFilePath());
                case 4 -> i.getLineNumber();
                case 5 -> i.isRepaired() ? "✅ Yes" : "— No";
                case 6 -> {
                    if (i.isVerified()) yield "✅ Passed";
                    if (i.getVerificationStatus() == VerificationStatus.FAILED) yield "❌ Failed";
                    if (i.isRepaired()) yield "⚠ Unverifiable";
                    yield "— Untested";
                }
                default -> "";
            };
        }

        @Override
        public Class<?> getColumnClass(int col) {
            return col == 4 ? Integer.class : String.class;
        }

        private static String shortenPath(String path) {
            int idx = path.lastIndexOf('/');
            if (idx < 0) idx = path.lastIndexOf('\\');
            return idx >= 0 ? path.substring(idx + 1) : path;
        }
    }

    // ── Cell renderer ─────────────────────────────────────────────────────────

    public class SeverityCellRenderer extends DefaultTableCellRenderer {

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value,
                                                       boolean isSelected, boolean hasFocus, int row, int col) {

            Component c = super.getTableCellRendererComponent(
                    table, value, isSelected, hasFocus, row, col);

            if (!isSelected) {
                c.setBackground(row % 2 == 0 ? BG_CARD : new Color(0x16, 0x20, 0x2E));
            }

            if (col == 0 && value instanceof String sev) {
                setForeground(switch (sev) {
                    case "CRITICAL" -> COL_CRITICAL;
                    case "HIGH"     -> COL_HIGH;
                    case "MEDIUM"   -> COL_MEDIUM;
                    case "LOW"      -> COL_LOW;
                    default         -> COL_INFO;
                });
                setFont(FONT_BODY.deriveFont(Font.BOLD));
            } else {
                setForeground(isSelected ? TEXT_PRIMARY : TEXT_SECONDARY);
                setFont(FONT_BODY);
            }

            setBorder(new EmptyBorder(0, 8, 0, 8));
            return c;
        }
    }
}
