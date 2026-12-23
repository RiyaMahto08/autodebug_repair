package com.autodebug.repair.strategy;

import com.autodebug.model.BugIssue;
import com.autodebug.model.RepairChange;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.ArrayAccessExpr;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.IntegerLiteralExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.expr.UnaryExpr;
import com.github.javaparser.ast.expr.VariableDeclarationExpr;
import com.github.javaparser.ast.stmt.BlockStmt;
import com.github.javaparser.ast.stmt.ExpressionStmt;
import com.github.javaparser.ast.stmt.ForStmt;
import com.github.javaparser.ast.stmt.IfStmt;
import com.github.javaparser.ast.stmt.Statement;
import com.github.javaparser.ast.type.PrimitiveType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Context-aware strategy for provable {@code ArrayIndexOutOfBoundsException} defects:
 * <ul>
 *   <li>For out-of-bounds array accesses inside an {@link ExpressionStmt}
 *       (e.g. {@code System.out.println(marks[3]);}), introduces a local index variable
 *       and guards access with {@code if (index >= 0 && index < marks.length) { ... } else { ... }}
 *       instead of guessing a different index or inventing missing array elements.</li>
 *   <li>For off-by-one {@code for (...; i <= arr.length; ...)} loops accessing {@code arr[i]},
 *       corrects {@code <=} to {@code <}.</li>
 * </ul>
 */
public class ArrayIndexOutOfBoundsRepairStrategy implements RepairStrategy {

    private static final Logger log = LoggerFactory.getLogger(ArrayIndexOutOfBoundsRepairStrategy.class);

    @Override
    public String getName() {
        return "ArrayIndexOutOfBoundsRepairStrategy";
    }

    @Override
    public boolean canRepair(BugIssue issue) {
        return issue != null
                && issue.getCategory() == BugIssue.Category.LOGIC_ERROR
                && issue.getDescription() != null
                && issue.getDescription().contains("Array index out of bounds");
    }

    @Override
    public Optional<RepairChange> applyRepair(CompilationUnit cu, BugIssue issue, Path isolatedFile) {
        int targetLine = issue.getLineNumber();
        String desc = issue.getDescription();

        // Case 1: Off-by-one loop condition (i <= arr.length)
        if (desc.contains("loop condition")) {
            return repairOffByOneLoop(cu, issue, isolatedFile, targetLine);
        }

        // Case 2: Constant out-of-bounds array access inside an ExpressionStmt
        return repairOutOfBoundsAccess(cu, issue, isolatedFile, targetLine);
    }

    private Optional<RepairChange> repairOffByOneLoop(CompilationUnit cu, BugIssue issue, Path isolatedFile, int targetLine) {
        List<ForStmt> loops = cu.findAll(ForStmt.class).stream()
                .filter(fs -> fs.getCompare().map(c -> unwrap(c) instanceof BinaryExpr be
                        && be.getOperator() == BinaryExpr.Operator.LESS_EQUALS
                        && unwrap(be.getRight()) instanceof FieldAccessExpr fa
                        && "length".equals(fa.getNameAsString())).orElse(false))
                .filter(fs -> targetLine <= 0 || fs.getRange()
                        .map(r -> Math.abs(r.begin.line - targetLine) <= 2).orElse(false))
                .sorted(Comparator.comparingInt(fs -> targetLine <= 0 ? 0
                        : Math.abs(fs.getRange().map(r -> r.begin.line).orElse(Integer.MAX_VALUE) - targetLine)))
                .toList();

        if (loops.isEmpty()) {
            return Optional.empty();
        }
        ForStmt loop = loops.get(0);
        BinaryExpr be = (BinaryExpr) unwrap(loop.getCompare().get());
        String original = be.toString();
        be.setOperator(BinaryExpr.Operator.LESS);
        int line = loop.getRange().map(r -> r.begin.line).orElse(targetLine);
        log.info("Fixed off-by-one loop bound at line {}: {} -> {}", line, original, be);
        return Optional.of(new RepairChange(
                issue.getId(),
                isolatedFile.toString(),
                line,
                "Changed off-by-one loop bound '" + original + "' to '" + be + "'",
                original,
                be.toString(),
                getName()
        ));
    }

    private Optional<RepairChange> repairOutOfBoundsAccess(CompilationUnit cu, BugIssue issue, Path isolatedFile, int targetLine) {
        List<ArrayAccessExpr> accesses = cu.findAll(ArrayAccessExpr.class).stream()
                .filter(acc -> isConstInt(acc.getIndex()))
                .filter(acc -> targetLine <= 0 || acc.getRange()
                        .map(r -> Math.abs(r.begin.line - targetLine) <= 2).orElse(false))
                .sorted(Comparator.comparingInt(acc -> targetLine <= 0 ? 0
                        : Math.abs(acc.getRange().map(r -> r.begin.line).orElse(Integer.MAX_VALUE) - targetLine)))
                .toList();

        for (ArrayAccessExpr access : accesses) {
            Optional<ExpressionStmt> stmtOpt = access.findAncestor(ExpressionStmt.class);
            if (stmtOpt.isEmpty()) {
                continue;
            }
            ExpressionStmt targetStmt = stmtOpt.get();
            if (targetStmt.getParentNode().isEmpty() || !(targetStmt.getParentNode().get() instanceof BlockStmt block)) {
                continue;
            }
            int idxInBlock = block.getStatements().indexOf(targetStmt);
            if (idxInBlock < 0) {
                continue;
            }

            String originalSnippet = targetStmt.toString();
            String arrName = unwrap(access.getName()).toString();
            int line = access.getRange().map(r -> r.begin.line).orElse(targetLine);
            Expression origIndexExpr = access.getIndex().clone();

            // Choose a collision-free local index variable name
            String indexVarName = chooseUniqueName(block, "index");

            // Replace constant literal index with indexVarName inside the cloned statement
            access.setIndex(new NameExpr(indexVarName));

            VariableDeclarationExpr indexDecl = new VariableDeclarationExpr(
                    new VariableDeclarator(PrimitiveType.intType(), indexVarName, origIndexExpr));
            Statement indexDeclStmt = new ExpressionStmt(indexDecl);

            // Condition: index >= 0 && index < arr.length
            BinaryExpr cond = new BinaryExpr(
                    new BinaryExpr(new NameExpr(indexVarName), new IntegerLiteralExpr("0"), BinaryExpr.Operator.GREATER_EQUALS),
                    new BinaryExpr(new NameExpr(indexVarName), new FieldAccessExpr(new NameExpr(arrName), "length"), BinaryExpr.Operator.LESS),
                    BinaryExpr.Operator.AND
            );

            Statement elseStmt = new ExpressionStmt(new MethodCallExpr(
                    new FieldAccessExpr(new NameExpr("System"), "out"),
                    "println",
                    new NodeList<>(new BinaryExpr(
                            new BinaryExpr(
                                    new StringLiteralExpr("Invalid index "),
                                    new NameExpr(indexVarName),
                                    BinaryExpr.Operator.PLUS
                            ),
                            new StringLiteralExpr(" for array '" + arrName + "' (valid range: 0 to " + arrName + ".length - 1)."),
                            BinaryExpr.Operator.PLUS
                    ))
            ));

            BlockStmt thenBlock = new BlockStmt();
            thenBlock.addStatement(targetStmt.clone());
            BlockStmt elseBlock = new BlockStmt();
            elseBlock.addStatement(elseStmt);

            IfStmt guard = new IfStmt(cond, thenBlock, elseBlock);

            NodeList<Statement> newStmts = new NodeList<>();
            for (int i = 0; i < idxInBlock; i++) {
                newStmts.add(block.getStatement(i));
            }
            newStmts.add(indexDeclStmt);
            newStmts.add(guard);
            for (int i = idxInBlock + 1; i < block.getStatements().size(); i++) {
                newStmts.add(block.getStatement(i));
            }
            block.setStatements(newStmts);

            String repairedSnippet = indexDeclStmt + "\n" + guard;
            log.info("Added bounds check for '{}[{}]' at line {} using '{}'", arrName, origIndexExpr, line, indexVarName);
            return Optional.of(new RepairChange(
                    issue.getId(),
                    isolatedFile.toString(),
                    line,
                    "Added array bounds check (" + indexVarName + " >= 0 && " + indexVarName + " < " + arrName + ".length)",
                    originalSnippet,
                    repairedSnippet,
                    getName()
            ));
        }

        return Optional.empty();
    }

    private static String chooseUniqueName(BlockStmt block, String base) {
        Set<String> existing = new HashSet<>();
        block.findAll(VariableDeclarator.class).forEach(v -> existing.add(v.getNameAsString()));
        if (!existing.contains(base)) {
            return base;
        }
        int n = 2;
        while (existing.contains(base + n)) {
            n++;
        }
        return base + n;
    }

    private static boolean isConstInt(Expression expr) {
        Expression u = unwrap(expr);
        if (u instanceof IntegerLiteralExpr) return true;
        return u instanceof UnaryExpr ue && ue.getOperator() == UnaryExpr.Operator.MINUS
                && unwrap(ue.getExpression()) instanceof IntegerLiteralExpr;
    }

    private static Expression unwrap(Expression expr) {
        Expression cur = expr;
        while (cur instanceof EnclosedExpr e) {
            cur = e.getInner();
        }
        return cur;
    }
}
