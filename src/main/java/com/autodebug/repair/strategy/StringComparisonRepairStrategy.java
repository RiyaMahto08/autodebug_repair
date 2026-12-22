package com.autodebug.repair.strategy;

import com.autodebug.model.BugIssue;
import com.autodebug.model.RepairChange;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NullLiteralExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.expr.UnaryExpr;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Strategy to repair string reference equality comparisons ({@code ==} or {@code !=})
 * with null-safe {@code .equals()} method invocations.
 */
public class StringComparisonRepairStrategy implements RepairStrategy {

    private static final Logger log = LoggerFactory.getLogger(StringComparisonRepairStrategy.class);

    @Override
    public String getName() {
        return "StringComparisonRepairStrategy";
    }

    @Override
    public boolean canRepair(BugIssue issue) {
        return issue != null
                && issue.getCategory() == BugIssue.Category.LOGIC_ERROR
                && issue.getDescription() != null
                && issue.getDescription().contains("String compared with");
    }

    @Override
    public Optional<RepairChange> applyRepair(CompilationUnit cu, BugIssue issue, Path isolatedFile) {
        int targetLine = issue.getLineNumber();
        List<BinaryExpr> candidates = cu.findAll(BinaryExpr.class).stream()
                .filter(expr -> {
                    BinaryExpr.Operator op = expr.getOperator();
                    if (op != BinaryExpr.Operator.EQUALS && op != BinaryExpr.Operator.NOT_EQUALS) {
                        return false;
                    }
                    Expression left = unwrap(expr.getLeft());
                    Expression right = unwrap(expr.getRight());
                    boolean leftIsLit = left instanceof StringLiteralExpr;
                    boolean rightIsLit = right instanceof StringLiteralExpr;
                    if (!leftIsLit && !rightIsLit) {
                        return false;
                    }
                    if ((leftIsLit && right instanceof NullLiteralExpr)
                            || (rightIsLit && left instanceof NullLiteralExpr)) {
                        return false;
                    }
                    if (targetLine <= 0) {
                        return true;
                    }
                    int line = expr.getRange().map(r -> r.begin.line).orElse(-1);
                    return line > 0 && Math.abs(line - targetLine) <= 2;
                })
                // Prefer exact line match first, then closest line distance
                .sorted(Comparator.comparingInt(expr -> {
                    if (targetLine <= 0) return 0;
                    int line = expr.getRange().map(r -> r.begin.line).orElse(Integer.MAX_VALUE);
                    return Math.abs(line - targetLine);
                }))
                .toList();

        if (candidates.isEmpty()) {
            return Optional.empty();
        }

        BinaryExpr expr = candidates.get(0);
        int line = expr.getRange().map(r -> r.begin.line).orElse(-1);
        BinaryExpr.Operator op = expr.getOperator();
        Expression left = unwrap(expr.getLeft());
        Expression right = unwrap(expr.getRight());

        boolean leftIsLit = left instanceof StringLiteralExpr;
        Expression literal = leftIsLit ? left : right;
        Expression other = leftIsLit ? right : left;

        String originalSnippet = expr.toString();

        // Replace with null-safe literal.equals(other)
        MethodCallExpr equalsCall = new MethodCallExpr(
                literal.clone(),
                "equals",
                new NodeList<>(other.clone())
        );

        Expression replacement = (op == BinaryExpr.Operator.EQUALS)
                ? equalsCall
                : new UnaryExpr(equalsCall, UnaryExpr.Operator.LOGICAL_COMPLEMENT);

        if (!expr.replace(replacement)) {
            return Optional.empty();
        }

        RepairChange change = new RepairChange(
                issue.getId(),
                isolatedFile.toString(),
                line,
                "Replaced reference equality ('" + op + "') with null-safe " + replacement,
                originalSnippet,
                replacement.toString(),
                getName()
        );

        log.info("Repaired string comparison at line {}: {} -> {}", line, originalSnippet, replacement);
        return Optional.of(change);
    }

    private static Expression unwrap(Expression expr) {
        Expression cur = expr;
        while (cur instanceof EnclosedExpr enclosed) {
            cur = enclosed.getInner();
        }
        return cur;
    }
}
