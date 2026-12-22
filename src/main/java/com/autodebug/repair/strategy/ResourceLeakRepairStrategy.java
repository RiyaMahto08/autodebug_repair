package com.autodebug.repair.strategy;

import com.autodebug.model.BugIssue;
import com.autodebug.model.RepairChange;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.AssignExpr;
import com.github.javaparser.ast.expr.ConditionalExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.VariableDeclarationExpr;
import com.github.javaparser.ast.stmt.BlockStmt;
import com.github.javaparser.ast.stmt.ExpressionStmt;
import com.github.javaparser.ast.stmt.ReturnStmt;
import com.github.javaparser.ast.stmt.Statement;
import com.github.javaparser.ast.stmt.TryStmt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Conservative strategy to repair safe local {@code RESOURCE_LEAK} issues by wrapping
 * a closeable local variable declaration and the remaining statements in its enclosing
 * block inside a {@code try-with-resources} statement.
 *
 * <p>To guarantee safety and avoid introducing new compilation or runtime bugs, this
 * strategy only repairs when ALL of the following hold:
 * <ul>
 *   <li>The closeable creation initializes a single local variable declared directly
 *       in a {@link BlockStmt}.</li>
 *   <li>The variable is NOT returned or assigned to another variable/field (no escape).</li>
 *   <li>The variable is NOT reassigned later in the block (implicitly final requirement).</li>
 *   <li>The enclosing method/constructor declares a compatible {@code throws} clause, OR
 *       an enclosing {@code try} catches {@code Exception}/{@code Throwable}/{@code IOException}/{@code SQLException},
 *       OR the resource type is {@code Scanner} (whose {@code close()} throws no checked exception).</li>
 * </ul>
 */
public class ResourceLeakRepairStrategy implements RepairStrategy {

    private static final Logger log = LoggerFactory.getLogger(ResourceLeakRepairStrategy.class);

    private static final Set<String> SAFE_NO_CHECKED_CLOSE = Set.of("Scanner");

    private static final Set<String> SQL_TYPES = Set.of(
            "Connection", "Statement", "PreparedStatement", "ResultSet"
    );

    @Override
    public String getName() {
        return "ResourceLeakRepairStrategy";
    }

    @Override
    public boolean canRepair(BugIssue issue) {
        return issue != null
                && issue.getCategory() == BugIssue.Category.RESOURCE_LEAK
                && issue.getDescription() != null
                && issue.getDescription().contains("Possible resource leak");
    }

    @Override
    public Optional<RepairChange> applyRepair(CompilationUnit cu, BugIssue issue, Path isolatedFile) {
        int targetLine = issue.getLineNumber();
        List<ObjectCreationExpr> candidates = cu.findAll(ObjectCreationExpr.class).stream()
                .filter(oce -> {
                    if (targetLine <= 0) return true;
                    int line = oce.getRange().map(r -> r.begin.line).orElse(-1);
                    return line > 0 && Math.abs(line - targetLine) <= 2;
                })
                .sorted(Comparator.comparingInt(oce -> {
                    if (targetLine <= 0) return 0;
                    int line = oce.getRange().map(r -> r.begin.line).orElse(Integer.MAX_VALUE);
                    return Math.abs(line - targetLine);
                }))
                .toList();

        for (ObjectCreationExpr creation : candidates) {
            Optional<RepairChange> result = tryWrapInTryWithResources(creation, issue, isolatedFile);
            if (result.isPresent()) {
                return result;
            }
        }
        return Optional.empty();
    }

    private Optional<RepairChange> tryWrapInTryWithResources(ObjectCreationExpr creation,
                                                             BugIssue issue,
                                                             Path isolatedFile) {
        // Must be the direct initializer of a single-variable VariableDeclarationExpr
        Optional<Node> parent1 = creation.getParentNode();
        if (parent1.isEmpty() || !(parent1.get() instanceof VariableDeclarator declarator)) {
            return Optional.empty();
        }
        Optional<Node> parent2 = declarator.getParentNode();
        if (parent2.isEmpty() || !(parent2.get() instanceof VariableDeclarationExpr vde)) {
            return Optional.empty();
        }
        if (vde.getVariables().size() != 1) {
            return Optional.empty();
        }
        Optional<Node> parent3 = vde.getParentNode();
        if (parent3.isEmpty() || !(parent3.get() instanceof ExpressionStmt declStmt)) {
            return Optional.empty();
        }
        Optional<Node> parent4 = declStmt.getParentNode();
        if (parent4.isEmpty() || !(parent4.get() instanceof BlockStmt block)) {
            return Optional.empty();
        }

        // Skip if already inside try-with-resources resources list
        if (creation.findAncestor(TryStmt.class)
                .map(t -> !t.getResources().isEmpty() && t.getResources().stream().anyMatch(r -> r == vde))
                .orElse(false)) {
            return Optional.empty();
        }

        String varName = declarator.getNameAsString();
        String typeName = creation.getTypeAsString();
        int idx = block.getStatements().indexOf(declStmt);
        if (idx < 0) {
            return Optional.empty();
        }

        // Ensure checked close() exception won't cause a compilation error
        if (!isCloseExceptionHandled(declStmt, typeName)) {
            log.debug("Skipping ResourceLeakRepairStrategy for '{}' ({}): close() checked exception not declared/caught",
                    varName, typeName);
            return Optional.empty();
        }

        List<Statement> following = new ArrayList<>();
        for (int i = idx + 1; i < block.getStatements().size(); i++) {
            following.add(block.getStatement(i));
        }

        // Reject if variable is reassigned, returned, or escapes into a wrapper/field/call argument
        for (Statement stmt : following) {
            // Reassignment breaks try-with-resources effectively-final requirement
            boolean reassigned = stmt.findAll(AssignExpr.class).stream()
                    .anyMatch(a -> a.getTarget() instanceof NameExpr ne && ne.getNameAsString().equals(varName));
            if (reassigned) {
                return Optional.empty();
            }

            // Returning the resource variable itself would return a closed resource!
            // (Calling a method like `return fis.read();` is safe because try-with-resources
            // evaluates the method before closing the resource.)
            boolean returned = stmt.findAll(ReturnStmt.class).stream()
                    .anyMatch(r -> r.getExpression().map(expr -> returnsVarDirectly(expr, varName)).orElse(false));
            if (returned) {
                return Optional.empty();
            }

            // Assigning the resource itself to a field or another variable risks escaping scope
            boolean escapedAssign = stmt.findAll(AssignExpr.class).stream()
                    .anyMatch(a -> returnsVarDirectly(a.getValue(), varName));
            if (escapedAssign) {
                return Optional.empty();
            }

            // Passing resource to a constructor or method argument might return/store it
            boolean wrappedEscape = stmt.findAll(ObjectCreationExpr.class).stream()
                    .anyMatch(oce -> oce.getArguments().stream().anyMatch(arg -> referencesVar(arg, varName)));
            if (wrappedEscape) {
                return Optional.empty();
            }

            // Also avoid wrapping when passed directly as an argument to another method
            boolean passedAsArg = stmt.findAll(MethodCallExpr.class).stream()
                    .anyMatch(call -> call.getArguments().stream().anyMatch(arg -> referencesVar(arg, varName)));
            if (passedAsArg) {
                return Optional.empty();
            }
        }

        // Check no outer statement uses it (if inside a lambda/anonymous class it's confined to block)
        String originalSnippet = declStmt.toString();
        int line = creation.getRange().map(r -> r.begin.line).orElse(-1);

        BlockStmt tryBody = new BlockStmt();
        for (Statement stmt : following) {
            // Skip redundant standalone var.close(); lines? No — close() is idempotent and keeping avoids altering flow
            tryBody.addStatement(stmt.clone());
        }

        TryStmt tryWithResources = new TryStmt(
                new NodeList<>(vde.clone()),
                tryBody,
                new NodeList<>(),
                null
        );

        // Replace declStmt and following statements inside the block
        NodeList<Statement> newStatements = new NodeList<>();
        for (int i = 0; i < idx; i++) {
            newStatements.add(block.getStatement(i));
        }
        newStatements.add(tryWithResources);
        block.setStatements(newStatements);

        RepairChange change = new RepairChange(
                issue.getId(),
                isolatedFile.toString(),
                line,
                "Wrapped '" + typeName + " " + varName + "' in try-with-resources to guarantee automatic close()",
                originalSnippet,
                tryWithResources.toString(),
                getName()
        );

        log.info("Repaired resource leak at line {}: wrapped {} {} in try-with-resources", line, typeName, varName);
        return Optional.of(change);
    }

    private static boolean returnsVarDirectly(Expression expr, String varName) {
        Expression cur = expr;
        while (cur instanceof EnclosedExpr enclosed) {
            cur = enclosed.getInner();
        }
        if (cur instanceof NameExpr ne) {
            return ne.getNameAsString().equals(varName);
        }
        if (cur instanceof ConditionalExpr cond) {
            return returnsVarDirectly(cond.getThenExpr(), varName)
                    || returnsVarDirectly(cond.getElseExpr(), varName);
        }
        return false;
    }

    private static boolean referencesVar(Expression expr, String varName) {
        return expr.findAll(NameExpr.class).stream()
                .anyMatch(ne -> ne.getNameAsString().equals(varName));
    }

    private static boolean isCloseExceptionHandled(Statement stmt, String typeName) {
        if (SAFE_NO_CHECKED_CLOSE.contains(typeName)) {
            return true;
        }
        boolean isSql = SQL_TYPES.contains(typeName);
        Set<String> accepted = isSql
                ? Set.of("SQLException", "Exception", "Throwable")
                : Set.of("IOException", "Exception", "Throwable");

        // Check enclosing try-catch handlers
        Node cur = stmt.getParentNode().orElse(null);
        while (cur != null) {
            if (cur instanceof TryStmt ts) {
                boolean caught = ts.getCatchClauses().stream().anyMatch(cc -> {
                    String t = cc.getParameter().getTypeAsString();
                    for (String a : accepted) {
                        if (t.contains(a)) return true;
                    }
                    return false;
                });
                if (caught) {
                    return true;
                }
            }
            if (cur instanceof MethodDeclaration md) {
                return md.getThrownExceptions().stream().anyMatch(ex -> {
                    String t = ex.asString();
                    for (String a : accepted) {
                        if (t.equals(a) || t.endsWith("." + a)) return true;
                    }
                    return false;
                });
            }
            if (cur instanceof ConstructorDeclaration cd) {
                return cd.getThrownExceptions().stream().anyMatch(ex -> {
                    String t = ex.asString();
                    for (String a : accepted) {
                        if (t.equals(a) || t.endsWith("." + a)) return true;
                    }
                    return false;
                });
            }
            cur = cur.getParentNode().orElse(null);
        }
        return false;
    }
}
