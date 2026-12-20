package com.autodebug.detector;

import com.autodebug.model.BugIssue;
import com.autodebug.util.JavaParserFactory;
import com.github.javaparser.ParseResult;
import com.github.javaparser.Problem;
import com.github.javaparser.TokenRange;
import com.github.javaparser.ast.CompilationUnit;

import java.util.ArrayList;
import java.util.List;

/**
 * Detects Java syntax / parse errors.
 *
 * <p>Severity: CRITICAL.
 */
public class ParseErrorDetector extends AbstractBugDetector {

    public ParseErrorDetector() {
        super("ParseErrorDetector", BugIssue.Category.OTHER);
    }

    @Override
    protected List<BugIssue> doDetect(CompilationUnit cu, String filePath) {
        List<BugIssue> issues = new ArrayList<>();
        if (cu == null) return issues;

        ParseResult<CompilationUnit> parseResult = JavaParserFactory.createParser().parse(cu.toString());
        for (Problem problem : parseResult.getProblems()) {
            int line = problem.getLocation()
                    .flatMap(TokenRange::toRange)
                    .map(r -> r.begin.line)
                    .orElse(-1);

            String msg = problem.getMessage();
            log.debug("ParseError in {}: line={} msg={}", filePath, line, msg);

            issues.add(new BugIssue(
                    BugIssue.Severity.CRITICAL,
                    BugIssue.Category.OTHER,
                    filePath,
                    line,
                    "Syntax/parse error: " + msg,
                    "Fix the syntax error on this line. Check for missing semicolons, "
                    + "unmatched braces, or incorrect keyword usage."
            ));
        }
        return issues;
    }
}
