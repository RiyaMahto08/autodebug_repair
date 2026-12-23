package com.autodebug.repair.pipeline;

import com.autodebug.model.BugIssue;

/**
 * Rich semantic context assembled before generating a repair plan for a detected issue.
 *
 * @param issue             the detected {@link BugIssue}
 * @param filePath          path of the Java source file
 * @param className         enclosing class name (if available)
 * @param methodName        enclosing method/constructor name (if available)
 * @param methodReturnType  return type of the enclosing method (if available)
 * @param responsibleSymbol variable, array, divisor, or expression causing the defect
 * @param originalCode      targeted original statement/snippet
 * @param surroundingMethod source of the enclosing method for context-aware reasoning
 * @param fullClassSource   full source file text (used by AI providers and validation)
 * @param rootCause         identified root cause explaining why the defect happens
 */
public record RepairContext(
        BugIssue issue,
        String filePath,
        String className,
        String methodName,
        String methodReturnType,
        String responsibleSymbol,
        String originalCode,
        String surroundingMethod,
        String fullClassSource,
        String rootCause
) {}
