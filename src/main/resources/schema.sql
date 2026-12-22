-- =============================================================================
-- AutoDebug Autonomous Debugging & Repair Engine — Database Schema (MySQL & H2)
-- =============================================================================

CREATE TABLE IF NOT EXISTS projects (
    id VARCHAR(64) PRIMARY KEY,
    name VARCHAR(255) NOT NULL,
    root_path VARCHAR(1024) NOT NULL,
    created_at TIMESTAMP NOT NULL
);

CREATE TABLE IF NOT EXISTS scan_sessions (
    id VARCHAR(64) PRIMARY KEY,
    project_id VARCHAR(64),
    scanned_at TIMESTAMP NOT NULL,
    files_scanned INT NOT NULL,
    scan_duration_ms BIGINT NOT NULL,
    total_issues INT NOT NULL,
    repaired_root VARCHAR(1024),
    FOREIGN KEY (project_id) REFERENCES projects(id) ON DELETE CASCADE
);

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
);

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
);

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
);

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
);

