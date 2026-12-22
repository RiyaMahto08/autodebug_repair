package com.autodebug.database;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Objects;
import java.util.Properties;

/**
 * Section C Part 1: JDBC Connectivity and Transaction Management.
 *
 * <p>Demonstrates:
 * <ul>
 *   <li>{@link java.sql.DriverManager} and {@link java.sql.Connection}</li>
 *   <li>{@link java.sql.Statement} schema execution (DDL)</li>
 *   <li>{@link java.sql.SQLException} handling</li>
 *   <li>ACID Transaction management: {@code setAutoCommit(false)}, {@code commit()}, and {@code rollback()}</li>
 *   <li>Dynamic configuration for MySQL or embedded H2 database</li>
 * </ul>
 */
public class DatabaseManager {

    private static final Logger log = LoggerFactory.getLogger(DatabaseManager.class);

    public static final String DEFAULT_H2_URL = "jdbc:h2:./data/autodebug;MODE=MySQL;DATABASE_TO_UPPER=false;DB_CLOSE_DELAY=-1";
    public static final String DEFAULT_USER = "sa";
    public static final String DEFAULT_PASS = "";

    public record DatabaseStatus(
            boolean connected,
            String databaseProductName,
            String databaseProductVersion,
            String jdbcUrl,
            String username,
            String errorMessage
    ) {}

    private static volatile DatabaseManager instance;
    private final String jdbcUrl;
    private final String username;
    private final String password;

    public DatabaseManager() {
        this(resolveUrl(), resolveUser(), resolvePassword());
    }

    public DatabaseManager(String jdbcUrl, String username, String password) {
        this.jdbcUrl = Objects.requireNonNull(jdbcUrl, "jdbcUrl cannot be null");
        this.username = username != null ? username : "";
        this.password = password != null ? password : "";
        initSchema();
    }

    public static DatabaseManager getInstance() {
        String targetUrl = resolveUrl();
        if (instance == null || !Objects.equals(instance.jdbcUrl, targetUrl)) {
            synchronized (DatabaseManager.class) {
                if (instance == null || !Objects.equals(instance.jdbcUrl, targetUrl)) {
                    instance = new DatabaseManager();
                }
            }
        }
        return instance;
    }

    public static synchronized void resetInstance() {
        instance = null;
    }

    private static Properties loadProperties() {
        Properties props = new Properties();

        // 1. Check external config/database.properties
        File extFile = new File("config/database.properties");
        if (extFile.exists()) {
            try (InputStream in = new FileInputStream(extFile)) {
                props.load(in);
                return props;
            } catch (Exception ignored) {}
        }

        // 2. Check classpath database.properties
        try (InputStream in = DatabaseManager.class.getResourceAsStream("/database.properties")) {
            if (in != null) {
                props.load(in);
                return props;
            }
        } catch (Exception ignored) {}

        return props;
    }

    private static String resolveUrl() {
        String env = System.getenv("AUTODEBUG_DB_URL");
        if (env != null && !env.isBlank()) return env.trim();
        String prop = System.getProperty("autodebug.db.url");
        if (prop != null && !prop.isBlank()) return prop.trim();
        Properties p = loadProperties();
        return p.getProperty("db.url", DEFAULT_H2_URL);
    }

    private static String resolveUser() {
        String env = System.getenv("AUTODEBUG_DB_USER");
        if (env != null && !env.isBlank()) return env.trim();
        String prop = System.getProperty("autodebug.db.user");
        if (prop != null && !prop.isBlank()) return prop.trim();
        Properties p = loadProperties();
        return p.getProperty("db.user", DEFAULT_USER);
    }

    private static String resolvePassword() {
        String env = System.getenv("AUTODEBUG_DB_PASS");
        if (env != null) return env;
        String prop = System.getProperty("autodebug.db.password");
        if (prop != null) return prop;
        Properties p = loadProperties();
        return p.getProperty("db.password", DEFAULT_PASS);
    }

    /**
     * Obtains a new standard JDBC Connection.
     */
    public Connection getConnection() throws SQLException {
        return DriverManager.getConnection(jdbcUrl, username, password);
    }

    /**
     * Checks database connection health and returns metadata details.
     */
    public DatabaseStatus checkStatus() {
        try (Connection conn = getConnection()) {
            DatabaseMetaData meta = conn.getMetaData();
            return new DatabaseStatus(
                    true,
                    meta.getDatabaseProductName(),
                    meta.getDatabaseProductVersion(),
                    jdbcUrl,
                    username,
                    null
            );
        } catch (SQLException e) {
            return new DatabaseStatus(
                    false,
                    "Unknown",
                    "Unknown",
                    jdbcUrl,
                    username,
                    e.getMessage()
            );
        }
    }

    /**
     * Initializes database tables using standard SQL DDL via {@link Statement}.
     */
    public synchronized void initSchema() {
        try (Connection conn = getConnection();
             Statement stmt = conn.createStatement()) {

            stmt.executeUpdate("""
                CREATE TABLE IF NOT EXISTS projects (
                    id VARCHAR(64) PRIMARY KEY,
                    name VARCHAR(255) NOT NULL,
                    root_path VARCHAR(1024) NOT NULL,
                    created_at TIMESTAMP NOT NULL
                )
            """);

            stmt.executeUpdate("""
                CREATE TABLE IF NOT EXISTS scan_sessions (
                    id VARCHAR(64) PRIMARY KEY,
                    project_id VARCHAR(64),
                    scanned_at TIMESTAMP NOT NULL,
                    files_scanned INT NOT NULL,
                    scan_duration_ms BIGINT NOT NULL,
                    total_issues INT NOT NULL,
                    repaired_root VARCHAR(1024),
                    FOREIGN KEY (project_id) REFERENCES projects(id) ON DELETE CASCADE
                )
            """);

            stmt.executeUpdate("""
                CREATE TABLE IF NOT EXISTS bug_issues (
                    id VARCHAR(64) PRIMARY KEY,
                    session_id VARCHAR(64) NOT NULL,
                    severity VARCHAR(32) NOT NULL,
                    category VARCHAR(64) NOT NULL,
                    source_type VARCHAR(32) NOT NULL,
                    file_path VARCHAR(1024) NOT NULL,
                    line_number INT NOT NULL,
                    description TEXT NOT NULL,
                    suggested_fix TEXT,
                    detected_at TIMESTAMP NOT NULL,
                    repaired BOOLEAN NOT NULL,
                    verified BOOLEAN NOT NULL,
                    FOREIGN KEY (session_id) REFERENCES scan_sessions(id) ON DELETE CASCADE
                )
            """);

            stmt.executeUpdate("""
                CREATE TABLE IF NOT EXISTS repair_records (
                    id VARCHAR(64) PRIMARY KEY,
                    session_id VARCHAR(64) NOT NULL,
                    issue_id VARCHAR(64),
                    file_path VARCHAR(1024) NOT NULL,
                    line_number INT NOT NULL,
                    description TEXT NOT NULL,
                    original_snippet TEXT,
                    repaired_snippet TEXT,
                    strategy VARCHAR(128),
                    applied_at TIMESTAMP NOT NULL,
                    FOREIGN KEY (session_id) REFERENCES scan_sessions(id) ON DELETE CASCADE
                )
            """);

            // Safely migrate pre-existing repair_records tables lacking the strategy column
            try {
                stmt.executeUpdate("ALTER TABLE repair_records ADD COLUMN IF NOT EXISTS strategy VARCHAR(128)");
            } catch (SQLException ignoreOlderDialect) {
                try {
                    stmt.executeUpdate("ALTER TABLE repair_records ADD COLUMN strategy VARCHAR(128)");
                } catch (SQLException ignoredAlreadyExists) {
                    // Column already exists
                }
            }

            stmt.executeUpdate("""
                CREATE TABLE IF NOT EXISTS verification_records (
                    id VARCHAR(64) PRIMARY KEY,
                    session_id VARCHAR(64) NOT NULL,
                    compilation_passed BOOLEAN NOT NULL,
                    tests_passed BOOLEAN NOT NULL,
                    test_total INT NOT NULL,
                    test_failed INT NOT NULL,
                    details TEXT,
                    verified_at TIMESTAMP NOT NULL,
                    FOREIGN KEY (session_id) REFERENCES scan_sessions(id) ON DELETE CASCADE
                )
            """);

            stmt.executeUpdate("""
                CREATE TABLE IF NOT EXISTS issue_verification_records (
                    id VARCHAR(64) PRIMARY KEY,
                    session_id VARCHAR(64) NOT NULL,
                    issue_id VARCHAR(64) NOT NULL,
                    file_path VARCHAR(1024) NOT NULL,
                    line_number INT NOT NULL,
                    repair_strategy VARCHAR(128),
                    repair_status VARCHAR(32) NOT NULL,
                    verification_status VARCHAR(32) NOT NULL,
                    reason TEXT,
                    targeted_tests_run INT NOT NULL,
                    targeted_tests_failed INT NOT NULL,
                    verified_at TIMESTAMP NOT NULL,
                    FOREIGN KEY (session_id) REFERENCES scan_sessions(id) ON DELETE CASCADE
                )
            """);

            log.info("Database schema initialized successfully on: {}", jdbcUrl);

        } catch (SQLException e) {
            log.warn("Database schema initialization warning (might already exist or read-only): {}", e.getMessage());
        }
    }

    /**
     * Functional interface for transactional database operations.
     */
    @FunctionalInterface
    public interface TransactionCallback<T> {
        T execute(Connection conn) throws SQLException;
    }

    /**
     * Executes a series of operations in a single atomic transaction.
     * Demonstrates {@code setAutoCommit(false)}, {@code commit()}, and {@code rollback()}.
     */
    public <T> T executeInTransaction(TransactionCallback<T> callback) throws SQLException {
        try (Connection conn = getConnection()) {
            boolean originalAutoCommit = conn.getAutoCommit();
            try {
                conn.setAutoCommit(false);
                T result = callback.execute(conn);
                conn.commit();
                return result;
            } catch (SQLException | RuntimeException ex) {
                try {
                    conn.rollback();
                } catch (SQLException rollbackEx) {
                    ex.addSuppressed(rollbackEx);
                }
                if (ex instanceof SQLException sqlEx) {
                    throw sqlEx;
                }
                throw (RuntimeException) ex;
            } finally {
                try {
                    conn.setAutoCommit(originalAutoCommit);
                } catch (SQLException ignored) {}
            }
        }
    }

    public String getJdbcUrl() {
        return jdbcUrl;
    }

    public String getUsername() {
        return username;
    }
}
