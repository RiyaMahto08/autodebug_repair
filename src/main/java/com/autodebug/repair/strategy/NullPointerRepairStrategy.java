package com.autodebug.repair.strategy;

import com.autodebug.model.BugIssue;
import com.autodebug.model.RepairChange;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.NullLiteralExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.stmt.BlockStmt;
import com.github.javaparser.ast.stmt.ExpressionStmt;
import com.github.javaparser.ast.stmt.IfStmt;
import com.github.javaparser.ast.stmt.Statement;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Context-aware strategy that guards nullable variable dereferences with an explicit
 * {@code if (var != null) { ... } else { ... }} check instead of blindly replacing
 * {@code null} with an empty string.
 */
public class NullPointerRepairStrategy implements RepairStrategy {

    private static final Logger log = LoggerFactory.getLogger(NullPointerRepairStrategy.class);
    private static final Pattern VAR_PATTERN = Pattern.compile("variable '([^']+)'");

    @Override
    public String getName() {
        return "NullPointerRepairStrategy";
    }

    @Override
    public boolean canRepair(BugIssue issue) {
        return issue != null
                && issue.getCategory() == BugIssue.Category.NULL_POINTER
                && issue.getDescription() != null
                && issue.getDescription().contains("variable '");
    }

    @Override
    public Optional<RepairChange> applyRepair(CompilationUnit cu, BugIssue issue, Path isolatedFile) {
        Matcher m = VAR_PATTERN.matcher(issue.getDescription());
        if (!m.find()) {
            return Optional.empty();
        }
        String varName = m.group(1).trim();
        int targetLine = issue.getLineNumber();

        List<MethodCallExpr> calls = cu.findAll(MethodCallExpr.class).stream()
                .filter(call -> call.getScope()
                        .map(s -> unwrap(s) instanceof NameExpr ne && ne.getNameAsString().equals(varName))
                        .orElse(false))
                .filter(call -> targetLine <= 0 || call.getRange()
                        .map(r -> Math.abs(r.begin.line - targetLine) <= 2).orElse(false))
                .sorted(Comparator.comparingInt(call -> targetLine <= 0 ? 0
                        : Math.abs(call.getRange().map(r -> r.begin.line).orElse(Integer.MAX_VALUE) - targetLine)))
                .toList();

        for (MethodCallExpr call : calls) {
            Optional<ExpressionStmt> stmtOpt = call.findAncestor(ExpressionStmt.class);
            if (stmtOpt.isEmpty()) {
                continue;
            }
            ExpressionStmt targetStmt = stmtOpt.get();
            if (targetStmt.getParentNode().isEmpty() || !(targetStmt.getParentNode().get() instanceof BlockStmt block)) {
                continue;
            }
            // Skip if already inside an identical null guard
            if (targetStmt.findAncestor(IfStmt.class).map(ifStmt ->
                    ifStmt.getCondition().toString().contains(varName + " != null")
                            && targetStmt.isDescendantOf(ifStmt.getThenStmt())).orElse(false)) {
                continue;
            }

            String originalSnippet = targetStmt.toString();
            int line = call.getRange().map(r -> r.begin.line).orElse(targetLine);
            String label = capitalize(varName);

            Statement elseStmt = new ExpressionStmt(new MethodCallExpr(
                    new FieldAccessExpr(new NameExpr("System"), "out"),
                    "println",
                    new NodeList<>(new StringLiteralExpr(label + " is not available."))
            ));

            BlockStmt thenBlock = new BlockStmt();
            thenBlock.addStatement(targetStmt.clone());
            BlockStmt elseBlock = new BlockStmt();
            elseBlock.addStatement(elseStmt);

            IfStmt guard = new IfStmt(
                    new BinaryExpr(new NameExpr(varName), new NullLiteralExpr(), BinaryExpr.Operator.NOT_EQUALS),
                    thenBlock,
                    elseBlock
            );

            if (!targetStmt.replace(guard)) {
                return Optional.empty();
            }

            log.info("Guarded nullable dereference of '{}' at line {} with null check", varName, line);
            return Optional.of(new RepairChange(
                    issue.getId(),
                    isolatedFile.toString(),
                    line,
                    "Added null guard for '" + varName + "' before dereferencing '" + varName + "."
                            + call.getNameAsString() + "()'",
                    originalSnippet,
                    guard.toString(),
                    getName()
            ));
        }

        return Optional.empty();
    }

    private static Expression unwrap(Expression expr) {
        Expression cur = expr;
        while (cur instanceof EnclosedExpr e) {
            cur = e.getInner();
        }
        return cur;
    }

    private static String capitalize(String s) {
        if (s == null || s.isEmpty()) return "Value";
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
