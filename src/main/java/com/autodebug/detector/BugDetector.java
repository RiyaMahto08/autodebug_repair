package com.autodebug.detector;

import com.autodebug.model.BugIssue;
import com.github.javaparser.ast.CompilationUnit;

import java.util.List;

/**
 * Contract for a single-concern bug detector.
 *
 * <p>Each implementation focuses on one category of defect (e.g.
 * null-pointer risks, resource leaks, empty catch blocks).  Detectors are
 * registered with the scanner and called once per parsed file.
 */
public interface BugDetector {

    /**
     * Returns a human-readable name for this detector (e.g. "NullPointerDetector").
     */
    String getName();

    /**
     * Returns the category of issues this detector produces.
     */
    BugIssue.Category getCategory();

    /**
     * Analyses a parsed compilation unit and returns any detected issues.
     *
     * @param cu       the JavaParser AST for one {@code .java} file
     * @param filePath the source file path (for issue location metadata)
     * @return         a (possibly empty) list of detected issues
     */
    List<BugIssue> detect(CompilationUnit cu, String filePath);
}
