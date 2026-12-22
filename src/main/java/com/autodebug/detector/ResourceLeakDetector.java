package com.autodebug.detector;

import com.autodebug.model.BugIssue;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.VariableDeclarationExpr;
import com.github.javaparser.ast.stmt.TryStmt;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Detects potential resource leaks.
 *
 * <p>Severity: HIGH.
 */
public class ResourceLeakDetector extends AbstractBugDetector {

    private static final Set<String> CLOSEABLE_TYPES = Set.of(
            "FileInputStream", "FileOutputStream",
            "FileReader", "FileWriter",
            "BufferedReader", "BufferedWriter",
            "InputStreamReader", "OutputStreamWriter",
            "PrintWriter", "PrintStream",
            "ObjectInputStream", "ObjectOutputStream",
            "ZipInputStream", "ZipOutputStream",
            "GZIPInputStream", "GZIPOutputStream",
            "Connection", "Statement", "PreparedStatement", "ResultSet",
            "Socket", "ServerSocket",
            "RandomAccessFile",
            "Scanner"
    );

    public ResourceLeakDetector() {
        super("ResourceLeakDetector", BugIssue.Category.RESOURCE_LEAK);
    }

    @Override
    protected List<BugIssue> doDetect(CompilationUnit cu, String filePath) {
        List<BugIssue> issues = new ArrayList<>();

        cu.findAll(MethodDeclaration.class).forEach(method -> {
            method.findAll(ObjectCreationExpr.class).forEach(creation -> {
                String type = creation.getTypeAsString();
                if (!CLOSEABLE_TYPES.contains(type)) return;

                boolean insideTWR = creation.findAncestor(TryStmt.class)
                        .map(t -> !t.getResources().isEmpty()
                                && t.getResources().stream()
                                        .anyMatch(r -> {
                                            if (r instanceof VariableDeclarationExpr vde) {
                                                return vde.getVariables().stream()
                                                        .anyMatch(v -> v.getInitializer()
                                                                .map(init -> init == creation || init.toString().contains(creation.toString()))
                                                                .orElse(false));
                                            }
                                            return r == creation || r.toString().contains(creation.toString());
                                        }))
                        .orElse(false);

                if (!insideTWR) {
                    int line = creation.getRange().map(r -> r.begin.line).orElse(-1);
                    log.debug("ResourceLeak(possible) in {} at line {}: new {}", filePath, line, type);

                    issues.add(new BugIssue(
                            BugIssue.Severity.HIGH,
                            BugIssue.Category.RESOURCE_LEAK,
                            filePath,
                            line,
                            "Possible resource leak: '" + type + "' is created but may not be closed "
                            + "in all execution paths (especially on exceptions).",
                            "Wrap in try-with-resources:\n"
                            + "  try (" + type + " resource = new " + type + "(...)) {\n"
                            + "      // use resource\n"
                            + "  }  // automatically closed here\n"
                            + "This ensures the resource is closed even if an exception is thrown."
                    ));
                }
            });
        });

        return issues;
    }
}
