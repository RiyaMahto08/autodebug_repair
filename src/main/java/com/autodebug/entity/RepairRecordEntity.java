package com.autodebug.entity;

import jakarta.persistence.*;
import java.time.Instant;

/**
 * Section D Part 5: Hibernate/JPA Entity representing an applied code repair.
 */
@Entity
@Table(name = "repair_records")
public class RepairRecordEntity {

    @Id
    @Column(name = "id", length = 64, nullable = false)
    private String id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "session_id", nullable = false)
    private ScanSessionEntity session;

    @Column(name = "issue_id", length = 64)
    private String issueId;

    @Column(name = "file_path", length = 1024, nullable = false)
    private String filePath;

    @Column(name = "line_number", nullable = false)
    private int lineNumber;

    @Column(name = "description", columnDefinition = "TEXT", nullable = false)
    private String description;

    @Column(name = "original_snippet", columnDefinition = "TEXT")
    private String originalSnippet;

    @Column(name = "repaired_snippet", columnDefinition = "TEXT")
    private String repairedSnippet;

    @Column(name = "strategy", length = 128)
    private String strategy;

    @Column(name = "applied_at", nullable = false)
    private Instant appliedAt;

    public RepairRecordEntity() {}

    public RepairRecordEntity(String id, ScanSessionEntity session, String issueId, String filePath,
                              int lineNumber, String description, String originalSnippet,
                              String repairedSnippet, Instant appliedAt) {
        this.id = id;
        this.session = session;
        this.issueId = issueId;
        this.filePath = filePath;
        this.lineNumber = lineNumber;
        this.description = description;
        this.originalSnippet = originalSnippet;
        this.repairedSnippet = repairedSnippet;
        this.appliedAt = appliedAt != null ? appliedAt : Instant.now();
    }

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

    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }

    public String getOriginalSnippet() { return originalSnippet; }
    public void setOriginalSnippet(String originalSnippet) { this.originalSnippet = originalSnippet; }

    public String getRepairedSnippet() { return repairedSnippet; }
    public void setRepairedSnippet(String repairedSnippet) { this.repairedSnippet = repairedSnippet; }

    public String getStrategy() { return strategy; }
    public void setStrategy(String strategy) { this.strategy = strategy; }

    public Instant getAppliedAt() { return appliedAt; }
    public void setAppliedAt(Instant appliedAt) { this.appliedAt = appliedAt; }
}

