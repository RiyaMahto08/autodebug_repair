package com.autodebug.detector;

import com.autodebug.model.BugIssue;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.NullLiteralExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;

import java.util.ArrayList;
import java.util.List;

/**
 * Detects string comparison bugs ({@code ==} or {@code !=}).
 *
 * <p>Severity: HIGH.
 */
public class StringComparisonDetector extends AbstractBugDetector {

    public StringComparisonDetector() {
        super("StringComparisonDetector", BugIssue.Category.LOGIC_ERROR);
    }

    @Override
    protected List<BugIssue> doDetect(CompilationUnit cu, String filePath) {
        List<BugIssue> issues = new ArrayList<>();

        cu.findAll(BinaryExpr.class).forEach(expr -> {
            BinaryExpr.Operator op = expr.getOperator();
            if (op != BinaryExpr.Operator.EQUALS && op != BinaryExpr.Operator.NOT_EQUALS) return;

            boolean leftIsString  = expr.getLeft()  instanceof StringLiteralExpr;
            boolean rightIsString = expr.getRight() instanceof StringLiteralExpr;

            if (!leftIsString && !rightIsString) return;

            boolean otherIsNull = (leftIsString  && expr.getRight() instanceof NullLiteralExpr)
                               || (rightIsString && expr.getLeft()  instanceof NullLiteralExpr);
            if (otherIsNull) return;

            int line = expr.getRange().map(r -> r.begin.line).orElse(-1);
            String opStr = op == BinaryExpr.Operator.EQUALS ? "==" : "!=";
            log.debug("StringComparison(==) in {} at line {}: {}", filePath, line, expr);

            issues.add(new BugIssue(
                    BugIssue.Severity.HIGH,
                    BugIssue.Category.LOGIC_ERROR,
                    filePath,
                    line,
                    "String compared with '" + opStr + "' (" + expr + ") instead of .equals() — "
                    + "this compares object references, not string content, "
                    + "and will produce incorrect results when the string is not interned.",
                    "Replace  '" + expr + "'  with:\n"
                    + "  " + expr.getLeft() + ".equals(" + expr.getRight() + ")\n"
                    + "Or, to be null-safe:\n"
                    + "  Objects.equals(" + expr.getLeft() + ", " + expr.getRight() + ")"
            ));
        });

        return issues;
    }
}
