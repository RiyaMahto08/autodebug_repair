package com.autodebug.model;

import java.time.Instant;
import java.util.UUID;

/**
 * Represents a single detected bug / code issue.
 *
 * <p>Instances are produced by {@code BugDetector} implementations and by
 * the {@code CompilationErrorDetector}.  The UI consumes them through
 * {@code BugReport}.
 */
public final class BugIssue {

    /** Severity level of the detected issue. */
    public enum Severity { CRITICAL, HIGH, MEDIUM, LOW, INFO }

    /** Broad category of the detected issue. */
    public enum Category {
        NULL_POINTER,
        RESOURCE_LEAK,
        DEAD_CODE,
        LOGIC_ERROR,
        STYLE,
        SECURITY,
        PERFORMANCE,
        UNHANDLED_EXCEPTION,
        COMPILATION_ERROR,
        OTHER
    }

    /**
     * The source of the issue — distinguishes actual compiler errors from
     * heuristic (AST-based) findings so the user can see which are definite.
     */
    public enum SourceType {
        /** Found by running the Java compiler (definite error). */
        COMPILATION,
        /** Found by static AST analysis (heuristic / potential issue). */
        STATIC_ANALYSIS
    }

    private final String     id;
    private final Severity   severity;
    private final Category   category;
    private final SourceType sourceType;
    private final String     filePath;
    private final int        lineNumber;
    private final String     description;
    private final String     suggestedFix;
    private final Instant    detectedAt;

    /** Whether an automated repair has been applied for this issue. */
    private boolean repaired;

    /** Whether the repair has been verified by compilation and tests. */
    private boolean verified;

    /**
     * Full constructor preserving an existing identity and timestamp (used when
     * hydrating persisted issues from the database).
     */
    public BugIssue(String id,
                    Severity severity,
                    Category category,
                    SourceType sourceType,
                    String filePath,
                    int lineNumber,
                    String description,
                    String suggestedFix,
                    Instant detectedAt) {
        this.id           = (id != null && !id.isBlank()) ? id : UUID.randomUUID().toString();
        this.severity     = severity;
        this.category     = category;
        this.sourceType   = sourceType;
        this.filePath     = filePath;
        this.lineNumber   = lineNumber;
        this.description  = description;
        this.suggestedFix = suggestedFix;
        this.detectedAt   = detectedAt != null ? detectedAt : Instant.now();
        this.repaired     = false;
        this.verified     = false;
    }

    /**
     * Full constructor (used internally and by detectors that set the source type).
     */
    public BugIssue(Severity severity,
                    Category category,
                    SourceType sourceType,
                    String filePath,
                    int lineNumber,
                    String description,
                    String suggestedFix) {
        this(UUID.randomUUID().toString(), severity, category, sourceType,
                filePath, lineNumber, description, suggestedFix, Instant.now());
    }

    /**
     * Convenience constructor — defaults source type to
     * {@link SourceType#STATIC_ANALYSIS} (backward-compatible).
     */
    public BugIssue(Severity severity,
                    Category category,
                    String filePath,
                    int lineNumber,
                    String description,
                    String suggestedFix) {
        this(severity, category, SourceType.STATIC_ANALYSIS,
                filePath, lineNumber, description, suggestedFix);
    }

    // ── Getters ─────────────────────────────────────────────────────────────

    public String     getId()           { return id; }
    public Severity   getSeverity()     { return severity; }
    public Category   getCategory()     { return category; }
    public SourceType getSourceType()   { return sourceType; }
    public String     getFilePath()     { return filePath; }
    public int        getLineNumber()   { return lineNumber; }
    public String     getDescription()  { return description; }
    public String     getSuggestedFix() { return suggestedFix; }
    public Instant    getDetectedAt()   { return detectedAt; }
    public boolean    isRepaired()      { return repaired; }
    public void       setRepaired(boolean repaired) { this.repaired = repaired; }
    public boolean    isVerified()      { return verified; }
    public void       setVerified(boolean verified) { this.verified = verified; }

    @Override
    public String toString() {
        return String.format("[%s][%s][%s] %s @ %s:%d",
                severity, category, sourceType, description, filePath, lineNumber);
    }
}
