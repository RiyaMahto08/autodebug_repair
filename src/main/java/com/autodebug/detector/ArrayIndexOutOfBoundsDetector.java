package com.autodebug.detector;

import com.autodebug.model.BugIssue;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.ArrayAccessExpr;
import com.github.javaparser.ast.expr.ArrayCreationExpr;
import com.github.javaparser.ast.expr.ArrayInitializerExpr;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.IntegerLiteralExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.UnaryExpr;
import com.github.javaparser.ast.stmt.ForStmt;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Detects provable {@code ArrayIndexOutOfBoundsException} defects:
 * <ul>
 *   <li>Negative constant array index (e.g. {@code arr[-1]}).</li>
 *   <li>Constant index &gt;= statically known array allocation/initializer size in the same method.</li>
 *   <li>Classic off-by-one loop condition ({@code i <= arr.length}) accessing {@code arr[i]}.</li>
 * </ul>
 *
 * <p>Classification: {@link BugIssue.IssueType#DEFECT} ({@link BugIssue.Severity#CRITICAL}).
 * Does NOT trigger speculative auto-repair because intended bounds logic cannot be assumed safely.
 */
public class ArrayIndexOutOfBoundsDetector extends AbstractBugDetector {

    public ArrayIndexOutOfBoundsDetector() {
        super("ArrayIndexOutOfBoundsDetector", BugIssue.Category.LOGIC_ERROR);
    }

    @Override
    protected List<BugIssue> doDetect(CompilationUnit cu, String filePath) {
        List<BugIssue> issues = new ArrayList<>();

        cu.findAll(MethodDeclaration.class).forEach(method -> {
            // Map local array variable names to statically known lengths
            Map<String, Integer> arrayLengths = new HashMap<>();
            method.findAll(VariableDeclarator.class).forEach(vd -> {
                vd.getInitializer().ifPresent(init -> {
                    Expression u = unwrap(init);
                    if (u instanceof ArrayCreationExpr ace) {
                        if (ace.getInitializer().isPresent()) {
                            arrayLengths.put(vd.getNameAsString(), ace.getInitializer().get().getValues().size());
                        } else if (ace.getLevels().size() == 1) {
                            ace.getLevels().get(0).getDimension().flatMap(ArrayIndexOutOfBoundsDetector::parseConstInt)
                                    .ifPresent(len -> arrayLengths.put(vd.getNameAsString(), len));
                        }
                    } else if (u instanceof ArrayInitializerExpr aie) {
                        arrayLengths.put(vd.getNameAsString(), aie.getValues().size());
                    }
                });
            });

            // 1. Constant negative or >= known length array accesses
            method.findAll(ArrayAccessExpr.class).forEach(access -> {
                Optional<Integer> idxOpt = parseConstInt(access.getIndex());
                if (idxOpt.isEmpty()) {
                    return;
                }
                int idx = idxOpt.get();
                int line = access.getRange().map(r -> r.begin.line).orElse(-1);
                String arrName = unwrap(access.getName()).toString();

                if (idx < 0) {
                    issues.add(new BugIssue(
                            BugIssue.Severity.CRITICAL,
                            BugIssue.Category.LOGIC_ERROR,
                            filePath,
                            line,
                            "Array index out of bounds defect: '" + access + "' uses negative index " + idx + ".",
                            "Use a non-negative index within 0 .. " + arrName + ".length - 1."
                    ));
                    return;
                }

                Integer knownLen = arrayLengths.get(arrName);
                if (knownLen != null && idx >= knownLen) {
                    issues.add(new BugIssue(
                            BugIssue.Severity.CRITICAL,
                            BugIssue.Category.LOGIC_ERROR,
                            filePath,
                            line,
                            "Array index out of bounds defect: '" + access + "' accesses index " + idx
                                    + " on array '" + arrName + "' of length " + knownLen + ".",
                            "Valid indices for '" + arrName + "' are 0 .. " + (knownLen - 1)
                                    + ". Correct the index or increase the array size."
                    ));
                }
            });

            // 2. Off-by-one loop condition: for (...; i <= arr.length; ...) { ... arr[i] ... }
            method.findAll(ForStmt.class).forEach(forStmt -> {
                forStmt.getCompare().ifPresent(compare -> {
                    Expression u = unwrap(compare);
                    if (!(u instanceof BinaryExpr be) || be.getOperator() != BinaryExpr.Operator.LESS_EQUALS) {
                        return;
                    }
                    Expression left = unwrap(be.getLeft());
                    Expression right = unwrap(be.getRight());
                    if (!(left instanceof NameExpr idxVar) || !(right instanceof FieldAccessExpr fa)) {
                        return;
                    }
                    if (!"length".equals(fa.getNameAsString())) {
                        return;
                    }
                    String arrName = fa.getScope().toString();
                    String idxName = idxVar.getNameAsString();

                    boolean accessedInLoop = forStmt.getBody().findAll(ArrayAccessExpr.class).stream()
                            .anyMatch(acc -> unwrap(acc.getName()).toString().equals(arrName)
                                    && unwrap(acc.getIndex()).toString().equals(idxName));
                    if (accessedInLoop) {
                        int line = forStmt.getRange().map(r -> r.begin.line).orElse(-1);
                        issues.add(new BugIssue(
                                BugIssue.Severity.CRITICAL,
                                BugIssue.Category.LOGIC_ERROR,
                                filePath,
                                line,
                                "Array index out of bounds defect: loop condition '" + be
                                        + "' reaches index " + arrName + ".length when accessing '"
                                        + arrName + "[" + idxName + "]'.",
                                "Change loop condition from '<=' to '<': " + idxName + " < " + arrName + ".length"
                        ));
                    }
                });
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

    private static Optional<Integer> parseConstInt(Expression expr) {
        Expression u = unwrap(expr);
        if (u instanceof IntegerLiteralExpr ile) {
            try {
                return Optional.of(ile.asNumber().intValue());
            } catch (Exception e) {
                return Optional.empty();
            }
        }
        if (u instanceof UnaryExpr ue && ue.getOperator() == UnaryExpr.Operator.MINUS) {
            Expression inner = unwrap(ue.getExpression());
            if (inner instanceof IntegerLiteralExpr ile) {
                try {
                    return Optional.of(-ile.asNumber().intValue());
                } catch (Exception e) {
                    return Optional.empty();
                }
            }
        }
        return Optional.empty();
    }
}
