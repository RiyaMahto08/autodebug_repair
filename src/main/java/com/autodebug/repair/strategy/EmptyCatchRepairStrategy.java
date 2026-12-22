package com.autodebug.repair.strategy;

import com.autodebug.model.BugIssue;
import com.autodebug.model.RepairChange;
import com.autodebug.util.JavaParserFactory;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.stmt.CatchClause;
import com.github.javaparser.ast.stmt.EmptyStmt;
import com.github.javaparser.ast.stmt.Statement;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Strategy to repair empty {@code catch} blocks by injecting
 * {@code <param>.printStackTrace();} to avoid silent exception swallowing.
 */
public class EmptyCatchRepairStrategy implements RepairStrategy {

    private static final Logger log = LoggerFactory.getLogger(EmptyCatchRepairStrategy.class);

    @Override
    public String getName() {
        return "EmptyCatchRepairStrategy";
    }

    @Override
    public boolean canRepair(BugIssue issue) {
        return issue != null
                && issue.getCategory() == BugIssue.Category.UNHANDLED_EXCEPTION
                && issue.getDescription() != null
                && issue.getDescription().contains("Empty catch block");
    }

    @Override
    public Optional<RepairChange> applyRepair(CompilationUnit cu, BugIssue issue, Path isolatedFile) {
        int targetLine = issue.getLineNumber();
        List<CatchClause> candidates = cu.findAll(CatchClause.class).stream()
                .filter(cc -> {
                    boolean isEmpty = cc.getBody().isEmpty()
                            || cc.getBody().getStatements().isEmpty()
                            || (cc.getBody().getStatements().size() == 1
                            && cc.getBody().getStatements().get(0) instanceof EmptyStmt);
                    if (!isEmpty) {
                        return false;
                    }
                    if (targetLine <= 0) {
                        return true;
                    }
                    int line = cc.getRange().map(r -> r.begin.line).orElse(-1);
                    return line > 0 && Math.abs(line - targetLine) <= 2;
                })
                // Prefer exact line match first, then closest line distance
                .sorted(Comparator.comparingInt(cc -> {
                    if (targetLine <= 0) return 0;
                    int line = cc.getRange().map(r -> r.begin.line).orElse(Integer.MAX_VALUE);
                    return Math.abs(line - targetLine);
                }))
                .toList();

        if (candidates.isEmpty()) {
            return Optional.empty();
        }

        CatchClause cc = candidates.get(0);
        int line = cc.getRange().map(r -> r.begin.line).orElse(-1);
        String paramName = cc.getParameter().getNameAsString();
        if (paramName == null || paramName.isBlank() || "_".equals(paramName)) {
            log.warn("Skipping empty catch at line {} with unusable parameter name '{}'", line, paramName);
            return Optional.empty();
        }

        ParseResult<Statement> parsed = JavaParserFactory.createParser()
                .parseStatement(paramName + ".printStackTrace();");
        if (!parsed.isSuccessful() || parsed.getResult().isEmpty()) {
            log.warn("Could not parse printStackTrace statement for parameter '{}'", paramName);
            return Optional.empty();
        }

        String originalSnippet = cc.toString();
        Statement printStmt = parsed.getResult().get();
        cc.getBody().getStatements().clear();
        cc.getBody().addStatement(printStmt);

        RepairChange change = new RepairChange(
                issue.getId(),
                isolatedFile.toString(),
                line,
                "Added " + paramName + ".printStackTrace() to prevent swallowing exception",
                originalSnippet,
                cc.toString(),
                getName()
        );

        log.info("Repaired empty catch at line {}: added {}.printStackTrace()", line, paramName);
        return Optional.of(change);
    }
}
