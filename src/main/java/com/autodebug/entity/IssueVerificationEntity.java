package com.autodebug.entity;

import com.autodebug.model.VerificationStatus;
import jakarta.persistence.*;
import java.time.Instant;

/**
 * Hibernate/JPA Entity representing an individual per-issue verification outcome.
 */
@Entity
@Table(name = "issue_verification_records")
public class IssueVerificationEntity {

    @Id
    @Column(name = "id", length = 64, nullable = false)
    private String id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "session_id", nullable = false)
    private ScanSessionEntity session;

    @Column(name = "issue_id", length = 64, nullable = false)
    private String issueId;

    @Column(name = "file_path", length = 1024, nullable = false)
    private String filePath;

    @Column(name = "line_number", nullable = false)
    private int lineNumber;

    @Column(name = "repair_strategy", length = 128)
    private String repairStrategy;

    @Column(name = "repair_status", length = 32, nullable = false)
    private String repairStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "verification_status", length = 32, nullable = false)
    private VerificationStatus verificationStatus;

    @Column(name = "reason", columnDefinition = "TEXT")
    private String reason;

    @Column(name = "targeted_tests_run", nullable = false)
    private int targetedTestsRun;

    @Column(name = "targeted_tests_failed", nullable = false)
    private int targetedTestsFailed;

    @Column(name = "verified_at", nullable = false)
    private Instant verifiedAt;

    public IssueVerificationEntity() {}

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }

    public ScanSessionEntity getSession() { return session; }
    public void setSession(ScanSessionEntity session) { this.session = session; }

    public String getIssueId() { return issueId; }
    public void setIssueId(String issueId) { this.issueId = issueId; }

    public String getFilePath() { return filePath; }
    public void setFilePath(String filePath) { this.filePath = filePath; }

    public int getLineNumber() { return lineNumber; }
    public void setLineNumber(int lineNumber) { this.lineNumber = lineNumber; }

    public String getRepairStrategy() { return repairStrategy; }
    public void setRepairStrategy(String repairStrategy) { this.repairStrategy = repairStrategy; }

    public String getRepairStatus() { return repairStatus; }
    public void setRepairStatus(String repairStatus) { this.repairStatus = repairStatus; }

    public VerificationStatus getVerificationStatus() { return verificationStatus; }
    public void setVerificationStatus(VerificationStatus verificationStatus) { this.verificationStatus = verificationStatus; }

    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }

    public int getTargetedTestsRun() { return targetedTestsRun; }
    public void setTargetedTestsRun(int targetedTestsRun) { this.targetedTestsRun = targetedTestsRun; }

    public int getTargetedTestsFailed() { return targetedTestsFailed; }
    public void setTargetedTestsFailed(int targetedTestsFailed) { this.targetedTestsFailed = targetedTestsFailed; }

    public Instant getVerifiedAt() { return verifiedAt; }
    public void setVerifiedAt(Instant verifiedAt) { this.verifiedAt = verifiedAt; }
}
