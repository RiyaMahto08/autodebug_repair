package com.autodebug.repair.pipeline;

import com.autodebug.model.BugIssue;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.stmt.Statement;

import java.util.Comparator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Performs AST-based context analysis around a detected {@link BugIssue} to identify
 * the enclosing class/method, responsible variable or expression, and root cause
 * BEFORE any repair plan is generated.
 */
public final class RepairContextAnalyzer {

    private static final Pattern QUOTED_IDENT = Pattern.compile("'([^']+)'");

    private RepairContextAnalyzer() {
    }

    public static RepairContext analyze(CompilationUnit cu, String fullSource, BugIssue issue, String filePath) {
        int targetLine = issue.getLineNumber();
        Statement nearestStmt = findNearestStatement(cu, targetLine);

        String className = "Unknown";
        String methodName = "Unknown";
        String returnType = "void";
        String surroundingMethod = "";
        String originalCode = nearestStmt != null ? nearestStmt.toString() : "";

        Node anchor = nearestStmt != null ? nearestStmt : cu;
        var typeOpt = anchor.findAncestor(TypeDeclaration.class);
        if (typeOpt.isPresent()) {
            className = typeOpt.get().getNameAsString();
        }
        var methodOpt = anchor.findAncestor(MethodDeclaration.class);
        if (methodOpt.isPresent()) {
            MethodDeclaration md = methodOpt.get();
            methodName = md.getNameAsString();
            returnType = md.getTypeAsString();
            surroundingMethod = md.toString();
        } else {
            var ctorOpt = anchor.findAncestor(ConstructorDeclaration.class);
            if (ctorOpt.isPresent()) {
                ConstructorDeclaration cd = ctorOpt.get();
                methodName = cd.getNameAsString() + " (constructor)";
                returnType = className;
                surroundingMethod = cd.toString();
            } else {
                surroundingMethod = originalCode;
            }
        }

        String symbol = extractResponsibleSymbol(issue);
        String rootCause = diagnoseRootCause(issue, symbol, methodName);

        return new RepairContext(
                issue,
                filePath,
                className,
                methodName,
                returnType,
                symbol,
                originalCode,
                surroundingMethod,
                fullSource,
                rootCause
        );
    }

    private static Statement findNearestStatement(CompilationUnit cu, int targetLine) {
        if (cu == null || targetLine <= 0) {
            return null;
        }
        return cu.findAll(Statement.class).stream()
                .filter(s -> s.getRange().isPresent())
                .filter(s -> s.getRange().get().begin.line <= targetLine
                        && s.getRange().get().end.line >= targetLine)
                // Prefer the tightest (innermost) statement covering targetLine
                .min(Comparator.comparingInt(s -> {
                    var r = s.getRange().get();
                    return (r.end.line - r.begin.line) * 1000 + s.toString().length();
                }))
                .orElse(null);
    }

    private static String extractResponsibleSymbol(BugIssue issue) {
        String desc = issue.getDescription();
        if (desc == null || desc.isBlank()) {
            return "unknown";
        }
        Matcher m = QUOTED_IDENT.matcher(desc);
        if (m.find()) {
            return m.group(1).trim();
        }
        return issue.getCategory().name();
    }

    public static String diagnoseRootCause(BugIssue issue, String symbol, String methodName) {
        String desc = issue.getDescription() != null ? issue.getDescription() : "";
        if (issue.getCategory() == BugIssue.Category.NULL_POINTER) {
            if (desc.contains("null literal")) {
                return "A method is invoked directly on a literal null reference in '" + methodName
                        + "', which is guaranteed to throw NullPointerException at runtime.";
            }
            return "Variable '" + symbol + "' is initialized to null (or may hold null) without a null guard "
                    + "before dereferencing it in '" + methodName + "', causing a NullPointerException.";
        }
        if (desc.contains("Array index out of bounds")) {
            return "Array access '" + symbol + "' in '" + methodName
                    + "' can exceed the valid bounds [0, array.length - 1], causing an ArrayIndexOutOfBoundsException.";
        }
        if (desc.contains("Division by zero")) {
            return "Integer division/modulo '" + symbol + "' in '" + methodName
                    + "' uses a divisor that evaluates to 0, causing an ArithmeticException at runtime.";
        }
        if (desc.contains("String compared with")) {
            return "String reference equality ('==' or '!=') compares object memory addresses instead of character "
                    + "content, which fails for non-interned strings in '" + methodName + "'.";
        }
        if (desc.contains("Empty catch block")) {
            return "The catch block for '" + symbol + "' in '" + methodName
                    + "' swallows the exception silently, hiding runtime failures and impeding debugging.";
        }
        if (issue.getCategory() == BugIssue.Category.RESOURCE_LEAK) {
            return "Closeable resource '" + symbol + "' in '" + methodName
                    + "' is not managed by try-with-resources and may leak OS handles if an exception is thrown.";
        }
        if (issue.getCategory() == BugIssue.Category.STYLE) {
            return "Numeric literal '" + symbol + "' is a code-quality finding (readability/maintainability), "
                    + "not a runtime programming defect.";
        }
        if (issue.getCategory() == BugIssue.Category.COMPILATION_ERROR) {
            return "Java compiler reported a definite compilation error in '" + methodName + "'.";
        }
        return "Detected " + issue.getCategory() + " issue in '" + methodName + "'.";
    }
}
