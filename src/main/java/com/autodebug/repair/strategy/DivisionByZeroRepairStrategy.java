package com.autodebug.repair.strategy;

import com.autodebug.model.BugIssue;
import com.autodebug.model.RepairChange;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.IntegerLiteralExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.expr.VariableDeclarationExpr;
import com.github.javaparser.ast.stmt.BlockStmt;
import com.github.javaparser.ast.stmt.ExpressionStmt;
import com.github.javaparser.ast.stmt.IfStmt;
import com.github.javaparser.ast.stmt.ReturnStmt;
import com.github.javaparser.ast.stmt.Statement;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Context-aware strategy for provable integer/long division-by-zero defects.
 *
 * <p>Wraps the dividing statement — plus any immediately dependent local-variable
 * usage statements in the same block — inside {@code if (divisor != 0) { ... } else { ... }}
 * with a meaningful diagnostic message instead of inventing a fake divisor or result.
 */
public class DivisionByZeroRepairStrategy implements RepairStrategy {

    private static final Logger log = LoggerFactory.getLogger(DivisionByZeroRepairStrategy.class);

    @Override
    public String getName() {
        return "DivisionByZeroRepairStrategy";
    }

    @Override
    public boolean canRepair(BugIssue issue) {
        return issue != null
                && issue.getCategory() == BugIssue.Category.LOGIC_ERROR
                && issue.getDescription() != null
                && issue.getDescription().contains("Division by zero");
    }

    @Override
    public Optional<RepairChange> applyRepair(CompilationUnit cu, BugIssue issue, Path isolatedFile) {
        int targetLine = issue.getLineNumber();

        List<BinaryExpr> divisions = cu.findAll(BinaryExpr.class).stream()
                .filter(expr -> expr.getOperator() == BinaryExpr.Operator.DIVIDE
                        || expr.getOperator() == BinaryExpr.Operator.REMAINDER)
                .filter(expr -> targetLine <= 0 || expr.getRange()
                        .map(r -> Math.abs(r.begin.line - targetLine) <= 2).orElse(false))
                .sorted(Comparator.comparingInt(expr -> targetLine <= 0 ? 0
                        : Math.abs(expr.getRange().map(r -> r.begin.line).orElse(Integer.MAX_VALUE) - targetLine)))
                .toList();

        for (BinaryExpr divExpr : divisions) {
            Optional<ExpressionStmt> stmtOpt = divExpr.findAncestor(ExpressionStmt.class);
            if (stmtOpt.isEmpty()) {
                // Skip return/field expressions that cannot be safely wrapped without inventing a return value
                continue;
            }
            ExpressionStmt targetStmt = stmtOpt.get();
            if (targetStmt.getParentNode().isEmpty() || !(targetStmt.getParentNode().get() instanceof BlockStmt block)) {
                continue;
            }
            int idx = block.getStatements().indexOf(targetStmt);
            if (idx < 0) {
                continue;
            }

            Expression divisor = unwrap(divExpr.getRight()).clone();
            int line = divExpr.getRange().map(r -> r.begin.line).orElse(targetLine);
            String resultVarName = null;

            // Collect dependent statements if this is a local variable declaration (e.g. int average = total / students;)
            List<Statement> dependentStmts = new ArrayList<>();
            if (targetStmt.getExpression() instanceof VariableDeclarationExpr vde
                    && vde.getVariables().size() == 1) {
                VariableDeclarator vd = vde.getVariable(0);
                resultVarName = vd.getNameAsString();

                boolean canWrapAllUses = true;
                for (int i = idx + 1; i < block.getStatements().size(); i++) {
                    Statement next = block.getStatement(i);
                    String var = resultVarName;
                    boolean usesVar = next.findAll(NameExpr.class).stream()
                            .anyMatch(ne -> ne.getNameAsString().equals(var));
                    if (usesVar) {
                        if (next instanceof ReturnStmt) {
                            // Cannot omit a required return value without inventing business logic
                            canWrapAllUses = false;
                            break;
                        }
                        dependentStmts.add(next);
                    } else if (!dependentStmts.isEmpty()) {
                        // Stop after contiguous dependent block unless used again later
                        boolean usedLater = false;
                        for (int j = i + 1; j < block.getStatements().size(); j++) {
                            if (block.getStatement(j).findAll(NameExpr.class).stream()
                                    .anyMatch(ne -> ne.getNameAsString().equals(var))) {
                                usedLater = true;
                                break;
                            }
                        }
                        if (!usedLater) {
                            break;
                        }
                        dependentStmts.add(next);
                    }
                }
                if (!canWrapAllUses) {
                    continue;
                }
            }

            // Build original snippet
            StringBuilder originalBuilder = new StringBuilder(targetStmt.toString());
            for (Statement dep : dependentStmts) {
                originalBuilder.append("\n").append(dep);
            }

            // Condition: divisor != 0
            BinaryExpr cond = new BinaryExpr(divisor, new IntegerLiteralExpr("0"), BinaryExpr.Operator.NOT_EQUALS);

            BlockStmt thenBlock = new BlockStmt();
            thenBlock.addStatement(targetStmt.clone());
            for (Statement dep : dependentStmts) {
                thenBlock.addStatement(dep.clone());
            }

            String elseMessage = (resultVarName != null)
                    ? capitalize(resultVarName) + " cannot be calculated because divisor '" + divisor + "' is 0."
                    : "Division skipped because divisor '" + divisor + "' is 0.";

            BlockStmt elseBlock = new BlockStmt();
            elseBlock.addStatement(new ExpressionStmt(new MethodCallExpr(
                    new FieldAccessExpr(new NameExpr("System"), "out"),
                    "println",
                    new NodeList<>(new StringLiteralExpr(elseMessage))
            )));

            IfStmt guard = new IfStmt(cond, thenBlock, elseBlock);

            NodeList<Statement> newStmts = new NodeList<>();
            for (int i = 0; i < idx; i++) {
                newStmts.add(block.getStatement(i));
            }
            newStmts.add(guard);
            for (int i = idx + 1 + dependentStmts.size(); i < block.getStatements().size(); i++) {
                newStmts.add(block.getStatement(i));
            }
            block.setStatements(newStmts);

            log.info("Added division-by-zero guard for '{}' at line {}", divExpr, line);
            return Optional.of(new RepairChange(
                    issue.getId(),
                    isolatedFile.toString(),
                    line,
                    "Guarded division '" + divExpr + "' against zero divisor '" + divisor + "'",
                    originalBuilder.toString(),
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
        if (s == null || s.isEmpty()) return "Result";
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
