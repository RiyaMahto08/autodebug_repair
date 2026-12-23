package com.autodebug.detector;

import com.autodebug.model.BugIssue;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.AssignExpr;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.NullLiteralExpr;
import com.github.javaparser.ast.stmt.IfStmt;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Detects high-risk null-pointer patterns:
 * <ol>
 *   <li>Direct method call on a {@code null} literal ({@code null.toString()}).</li>
 *   <li>Method call on a local variable initialized to {@code null} and not guarded by
 *       an enclosing {@code if (var != null)} check or reassigned a non-null expression.</li>
 * </ol>
 *
 * <p>Severity: CRITICAL. Classification: {@link BugIssue.IssueType#DEFECT}.
 */
public class NullDereferenceDetector extends AbstractBugDetector {

    public NullDereferenceDetector() {
        super("NullDereferenceDetector", BugIssue.Category.NULL_POINTER);
    }

    @Override
    protected List<BugIssue> doDetect(CompilationUnit cu, String filePath) {
        List<BugIssue> issues = new ArrayList<>();

        // ── Pattern 1: null.method() — definite NPE ───────────────────────────
        cu.findAll(MethodCallExpr.class).forEach(call -> {
            call.getScope().ifPresent(scope -> {
                if (unwrap(scope) instanceof NullLiteralExpr) {
                    int line = call.getRange().map(r -> r.begin.line).orElse(-1);
                    log.debug("NullDeref (definite) in {} at line {}: {}", filePath, line, call);

                    issues.add(new BugIssue(
                            BugIssue.Severity.CRITICAL,
                            BugIssue.Category.NULL_POINTER,
                            filePath,
                            line,
                            "NullPointerException: method '" + call.getNameAsString()
                                    + "()' is called directly on a null literal.",
                            "Remove the null literal. Ensure the object is properly initialised "
                                    + "before calling '" + call.getNameAsString() + "()'."
                    ));
                }
            });
        });

        // ── Pattern 2: local var = null; ... var.method() without null guard ──
        cu.findAll(MethodDeclaration.class).forEach(method -> {
            Set<String> nullVars = new HashSet<>();
            method.findAll(VariableDeclarator.class).forEach(vd -> {
                vd.getInitializer().ifPresent(init -> {
                    if (unwrap(init) instanceof NullLiteralExpr) {
                        nullVars.add(vd.getNameAsString());
                    }
                });
            });
            // Exclude variables that get reassigned to a non-null expression somewhere in the method
            method.findAll(AssignExpr.class).forEach(assign -> {
                if (assign.getTarget() instanceof NameExpr ne && !(unwrap(assign.getValue()) instanceof NullLiteralExpr)) {
                    nullVars.remove(ne.getNameAsString());
                }
            });

            if (nullVars.isEmpty()) {
                return;
            }

            method.findAll(MethodCallExpr.class).forEach(call -> {
                call.getScope().ifPresent(scope -> {
                    Expression u = unwrap(scope);
                    if (!(u instanceof NameExpr ne)) {
                        return;
                    }
                    String varName = ne.getNameAsString();
                    if (!nullVars.contains(varName)) {
                        return;
                    }
                    if (isGuardedByNullCheck(call, varName)) {
                        return;
                    }
                    int line = call.getRange().map(r -> r.begin.line).orElse(-1);
                    issues.add(new BugIssue(
                            BugIssue.Severity.CRITICAL,
                            BugIssue.Category.NULL_POINTER,
                            filePath,
                            line,
                            "NullPointerException: variable '" + varName
                                    + "' may be null when calling '" + varName + "." + call.getNameAsString() + "()'.",
                            "Guard with a null check:\n"
                                    + "  if (" + varName + " != null) {\n"
                                    + "      // use " + varName + "." + call.getNameAsString() + "()\n"
                                    + "  } else {\n"
                                    + "      // handle missing value\n"
                                    + "  }"
                    ));
                });
            });
        });

        return issues;
    }

    private static boolean isGuardedByNullCheck(MethodCallExpr call, String varName) {
        return call.findAncestor(IfStmt.class).map(ifStmt -> {
            Expression cond = unwrap(ifStmt.getCondition());
            boolean checksNotNull = containsNullComparison(cond, varName, BinaryExpr.Operator.NOT_EQUALS);
            boolean checksNull = containsNullComparison(cond, varName, BinaryExpr.Operator.EQUALS);
            if (checksNotNull && call.isDescendantOf(ifStmt.getThenStmt())) {
                return true;
            }
            return checksNull && ifStmt.getElseStmt().map(call::isDescendantOf).orElse(false);
        }).orElse(false);
    }

    private static boolean containsNullComparison(Expression cond, String varName, BinaryExpr.Operator op) {
        return cond.findAll(BinaryExpr.class).stream().anyMatch(be -> {
            if (be.getOperator() != op) return false;
            Expression l = unwrap(be.getLeft());
            Expression r = unwrap(be.getRight());
            return (l instanceof NameExpr ne1 && ne1.getNameAsString().equals(varName) && r instanceof NullLiteralExpr)
                    || (r instanceof NameExpr ne2 && ne2.getNameAsString().equals(varName) && l instanceof NullLiteralExpr);
        });
    }

    private static Expression unwrap(Expression expr) {
        Expression cur = expr;
        while (cur instanceof EnclosedExpr e) {
            cur = e.getInner();
        }
        return cur;
    }
}
