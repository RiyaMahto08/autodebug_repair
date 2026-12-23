package com.autodebug.detector;

import com.autodebug.model.BugIssue;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.IntegerLiteralExpr;
import com.github.javaparser.ast.expr.LongLiteralExpr;
import com.github.javaparser.ast.expr.NameExpr;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Detects provable integer/long division or modulo by zero ({@code ArithmeticException}).
 *
 * <p>Classification: {@link BugIssue.IssueType#DEFECT} ({@link BugIssue.Severity#CRITICAL}).
 * Does NOT trigger speculative auto-repair because the intended divisor cannot be guessed.
 */
public class DivisionByZeroDetector extends AbstractBugDetector {

    public DivisionByZeroDetector() {
        super("DivisionByZeroDetector", BugIssue.Category.LOGIC_ERROR);
    }

    @Override
    protected List<BugIssue> doDetect(CompilationUnit cu, String filePath) {
        List<BugIssue> issues = new ArrayList<>();

        cu.findAll(MethodDeclaration.class).forEach(method -> {
            // Track final/simple local int/long variables assigned literal 0
            Map<String, Boolean> zeroVars = new HashMap<>();
            method.findAll(VariableDeclarator.class).forEach(vd -> {
                vd.getInitializer().ifPresent(init -> {
                    String type = vd.getTypeAsString();
                    if ((type.equals("int") || type.equals("long") || type.equals("short") || type.equals("byte"))
                            && isZeroIntegerLiteral(init)) {
                        zeroVars.put(vd.getNameAsString(), Boolean.TRUE);
                    } else {
                        zeroVars.remove(vd.getNameAsString());
                    }
                });
            });

            method.findAll(BinaryExpr.class).forEach(expr -> {
                BinaryExpr.Operator op = expr.getOperator();
                if (op != BinaryExpr.Operator.DIVIDE && op != BinaryExpr.Operator.REMAINDER) {
                    return;
                }
                Expression divisor = unwrap(expr.getRight());
                boolean isProvableZero = isZeroIntegerLiteral(divisor)
                        || (divisor instanceof NameExpr ne && Boolean.TRUE.equals(zeroVars.get(ne.getNameAsString())));

                if (isProvableZero) {
                    int line = expr.getRange().map(r -> r.begin.line).orElse(-1);
                    String opStr = op == BinaryExpr.Operator.DIVIDE ? "/" : "%";
                    issues.add(new BugIssue(
                            BugIssue.Severity.CRITICAL,
                            BugIssue.Category.LOGIC_ERROR,
                            filePath,
                            line,
                            "Division by zero defect: expression '" + expr
                                    + "' uses '" + opStr + "' with a zero divisor and will throw ArithmeticException.",
                            "Guard against zero before dividing (e.g. if (divisor == 0) throw new IllegalArgumentException(...)) "
                                    + "or replace the zero divisor with the intended non-zero value."
                    ));
                }
            });
        });

        return issues;
    }

    private static Expression unwrap(Expression expr) {
        Expression cur = expr;
        while (cur instanceof EnclosedExpr e) {
            cur = e.getInner();
        }
        return cur;
    }

    private static boolean isZeroIntegerLiteral(Expression expr) {
        Expression u = unwrap(expr);
        if (u instanceof IntegerLiteralExpr ile) {
            try {
                return ile.asNumber().intValue() == 0;
            } catch (Exception e) {
                return "0".equals(ile.getValue());
            }
        }
        if (u instanceof LongLiteralExpr lle) {
            try {
                return lle.asNumber().longValue() == 0L;
            } catch (Exception e) {
                return "0L".equalsIgnoreCase(lle.getValue()) || "0".equals(lle.getValue());
            }
        }
        return false;
    }
}
