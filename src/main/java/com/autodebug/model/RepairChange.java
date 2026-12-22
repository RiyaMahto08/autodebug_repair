package com.autodebug.model;

/**
 * Details of an individual code change applied by the repair engine.
 *
 * @param issueId         UUID of the corresponding {@link BugIssue}
 * @param filePath        path of the repaired file in the isolated working directory
 * @param lineNumber      original line number of the issue
 * @param description     description of what was repaired
 * @param originalSnippet original code snippet before repair
 * @param repairedSnippet repaired code snippet
 * @param strategy        name of the repair strategy that applied this change
 */
public record RepairChange(
        String issueId,
        String filePath,
        int lineNumber,
        String description,
        String originalSnippet,
        String repairedSnippet,
        String strategy
) {
    /**
     * Backward-compatible 6-argument constructor for callers that omit strategy name.
     */
    public RepairChange(String issueId,
                        String filePath,
                        int lineNumber,
                        String description,
                        String originalSnippet,
                        String repairedSnippet) {
        this(issueId, filePath, lineNumber, description, originalSnippet, repairedSnippet, "UNKNOWN");
    }
}
