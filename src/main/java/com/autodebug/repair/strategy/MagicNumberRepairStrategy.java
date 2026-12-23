package com.autodebug.repair.strategy;

import com.autodebug.model.BugIssue;
import com.autodebug.model.RepairChange;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Modifier;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.EnumConstantDeclaration;
import com.github.javaparser.ast.body.EnumDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.RecordDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.IntegerLiteralExpr;
import com.github.javaparser.ast.expr.LiteralExpr;
import com.github.javaparser.ast.expr.LongLiteralExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.UnaryExpr;
import com.github.javaparser.ast.type.PrimitiveType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * AST-based strategy to repair {@code STYLE} magic-number issues by extracting
 * {@link IntegerLiteralExpr} and {@link LongLiteralExpr} literals into deterministic
 * {@code private static final} constants inside the enclosing type declaration.
 *
 * <p>Safety guarantees:
 * <ul>
 *   <li>Uses JavaParser AST transformations only (never string replacement).</li>
 *   <li>Skips literals already inside field declarations or enum constant arguments.</li>
 *   <li>Reuses an existing matching constant if one already exists with the same type and value.</li>
 *   <li>Disambiguates conflicting constant names with numeric suffixes ({@code _2}, {@code _3}, ...).</li>
 *   <li>Skips safely when no valid non-interface enclosing class/enum/record can hold the constant.</li>
 * </ul>
 */
public class MagicNumberRepairStrategy implements RepairStrategy {

    private static final Logger log = LoggerFactory.getLogger(MagicNumberRepairStrategy.class);

    private static final String CONSTANT_PREFIX = "AUTO_DEBUG_MAGIC_NUMBER_";
    private static final Pattern MAGIC_VALUE_PATTERN = Pattern.compile("(?i)magic number '([^']+)'");

    @Override
    public String getName() {
        return "MagicNumberRepairStrategy";
    }

    @Override
    public boolean canRepair(BugIssue issue) {
        return issue != null
                && issue.getCategory() == BugIssue.Category.STYLE
                && issue.getDescription() != null
                && issue.getDescription().toLowerCase(Locale.ROOT).contains("magic number");
    }

    @Override
    public Optional<RepairChange> applyRepair(CompilationUnit cu, BugIssue issue, Path isolatedFile) {
        String reportedValue = extractReportedValue(issue.getDescription());
        if (reportedValue == null || reportedValue.isBlank()) {
            log.debug("MagicNumberRepairStrategy: could not parse literal value from '{}'", issue.getDescription());
            return Optional.empty();
        }

        boolean isLong = reportedValue.endsWith("L") || reportedValue.endsWith("l");
        int targetLine = issue.getLineNumber();

        List<? extends LiteralExpr> candidates = isLong
                ? findLongCandidates(cu, reportedValue, targetLine)
                : findIntCandidates(cu, reportedValue, targetLine);

        if (candidates.isEmpty()) {
            log.debug("MagicNumberRepairStrategy: no matching AST literal '{}' near line {} in {}",
                    reportedValue, targetLine, isolatedFile);
            return Optional.empty();
        }

        LiteralExpr literal = candidates.get(0);
        int actualLine = literal.getRange().map(r -> r.begin.line).orElse(targetLine);

        Optional<TypeDeclaration<?>> enclosingTypeOpt = findValidEnclosingType(literal);
        if (enclosingTypeOpt.isEmpty()) {
            log.debug("MagicNumberRepairStrategy: no valid enclosing type to declare constant for '{}' at line {}",
                    reportedValue, actualLine);
            return Optional.empty();
        }

        TypeDeclaration<?> enclosingType = enclosingTypeOpt.get();
        PrimitiveType.Primitive primType = isLong ? PrimitiveType.Primitive.LONG : PrimitiveType.Primitive.INT;
        String typeName = isLong ? "long" : "int";
        String literalSource = literal.toString();

        // Reuse an existing identical constant if present; otherwise create a new deterministic one
        String existingConst = findExistingConstantName(enclosingType, typeName, literalSource);
        String constName;
        boolean addedNewField = false;

        if (existingConst != null) {
            constName = existingConst;
        } else {
            constName = chooseUniqueConstantName(enclosingType, reportedValue);
            LiteralExpr initExpr = isLong
                    ? new LongLiteralExpr(reportedValue)
                    : new IntegerLiteralExpr(reportedValue);
            VariableDeclarator declarator = new VariableDeclarator(new PrimitiveType(primType), constName, initExpr);
            FieldDeclaration field = new FieldDeclaration();
            field.addModifier(Modifier.Keyword.PRIVATE, Modifier.Keyword.STATIC, Modifier.Keyword.FINAL);
            field.addVariable(declarator);
            enclosingType.getMembers().addFirst(field);
            addedNewField = true;
        }

        // Preserve original snippet context before AST replacement
        String originalSnippet = literal.getParentNode()
                .map(Object::toString)
                .orElse(literalSource);

        NameExpr constRef = new NameExpr(constName);
        if (!literal.replace(constRef)) {
            if (addedNewField) {
                // Roll back the field we just added if replacement failed
                enclosingType.getMembers().removeIf(m -> m instanceof FieldDeclaration fd
                        && fd.getVariables().stream().anyMatch(v -> v.getNameAsString().equals(constName)));
            }
            return Optional.empty();
        }

        String repairedContext = constRef.getParentNode()
                .map(Object::toString)
                .orElse(constName);

        String description = addedNewField
                ? "Extracted magic number '" + reportedValue + "' into constant " + constName
                : "Replaced magic number '" + reportedValue + "' with existing constant " + constName;
        String repairedSnippet = addedNewField
                ? "private static final " + typeName + " " + constName + " = " + reportedValue + ";\n" + repairedContext
                : repairedContext;

        log.info("Repaired magic number '{}' at line {}: replaced with {}", reportedValue, actualLine, constName);
        return Optional.of(new RepairChange(
                issue.getId(),
                isolatedFile.toString(),
                actualLine,
                description,
                originalSnippet,
                repairedSnippet,
                getName()
        ));
    }

    private static List<IntegerLiteralExpr> findIntCandidates(CompilationUnit cu, String value, int targetLine) {
        return cu.findAll(IntegerLiteralExpr.class).stream()
                .filter(lit -> lit.getValue().equals(value))
                .filter(MagicNumberRepairStrategy::isSafeToReplace)
                .filter(lit -> matchesLineWindow(lit, targetLine))
                .sorted(lineDistanceComparator(targetLine))
                .toList();
    }

    private static List<LongLiteralExpr> findLongCandidates(CompilationUnit cu, String value, int targetLine) {
        String normalizedTarget = normalizeLong(value);
        return cu.findAll(LongLiteralExpr.class).stream()
                .filter(lit -> normalizeLong(lit.getValue()).equals(normalizedTarget))
                .filter(MagicNumberRepairStrategy::isSafeToReplace)
                .filter(lit -> matchesLineWindow(lit, targetLine))
                .sorted(lineDistanceComparator(targetLine))
                .toList();
    }

    private static boolean isSafeToReplace(LiteralExpr lit) {
        // Never replace literals already inside field/constant declarations
        if (lit.findAncestor(FieldDeclaration.class).isPresent()) {
            return false;
        }
        // Enum constant constructor arguments cannot reference static final fields declared in the same enum
        if (lit.findAncestor(EnumConstantDeclaration.class).isPresent()) {
            return false;
        }
        return true;
    }

    private static boolean matchesLineWindow(LiteralExpr lit, int targetLine) {
        if (targetLine <= 0) {
            return true;
        }
        int line = lit.getRange().map(r -> r.begin.line).orElse(-1);
        return line > 0 && Math.abs(line - targetLine) <= 2;
    }

    private static Comparator<LiteralExpr> lineDistanceComparator(int targetLine) {
        return Comparator.comparingInt(lit -> {
            if (targetLine <= 0) return 0;
            int line = lit.getRange().map(r -> r.begin.line).orElse(Integer.MAX_VALUE);
            return Math.abs(line - targetLine);
        });
    }

    /**
     * Walks up from the literal to the nearest enclosing non-interface type that can
     * validly declare a {@code private static final} constant field.
     */
    private static Optional<TypeDeclaration<?>> findValidEnclosingType(LiteralExpr lit) {
        Optional<TypeDeclaration> opt = lit.findAncestor(TypeDeclaration.class);
        while (opt.isPresent()) {
            TypeDeclaration<?> td = opt.get();
            if (td instanceof ClassOrInterfaceDeclaration cid) {
                if (!cid.isInterface()) {
                    return Optional.of(cid);
                }
            } else if (td instanceof EnumDeclaration || td instanceof RecordDeclaration) {
                return Optional.of(td);
            }
            opt = td.findAncestor(TypeDeclaration.class);
        }
        return Optional.empty();
    }

    private static String findExistingConstantName(TypeDeclaration<?> type, String typeName, String literalSource) {
        for (FieldDeclaration fd : type.getFields()) {
            if (!fd.isStatic() || !fd.isFinal()) {
                continue;
            }
            for (VariableDeclarator vd : fd.getVariables()) {
                if (!vd.getTypeAsString().equals(typeName)) {
                    continue;
                }
                if (vd.getInitializer().isPresent()) {
                    String init = vd.getInitializer().get().toString().trim();
                    if (init.equals(literalSource.trim())) {
                        return vd.getNameAsString();
                    }
                    // Also handle normalized negative or long suffix match
                    if (vd.getInitializer().get() instanceof UnaryExpr ue
                            && ue.getOperator() == UnaryExpr.Operator.MINUS
                            && ue.getExpression().toString().equals(literalSource.trim())) {
                        continue;
                    }
                }
            }
        }
        return null;
    }

    private static String chooseUniqueConstantName(TypeDeclaration<?> type, String reportedValue) {
        String sanitized = reportedValue.replaceAll("[^A-Za-z0-9_]", "_");
        if (sanitized.startsWith("_")) {
            sanitized = "NEG" + sanitized;
        }
        String baseName = CONSTANT_PREFIX + sanitized;
        if (!fieldNameExists(type, baseName)) {
            return baseName;
        }
        int suffix = 2;
        while (fieldNameExists(type, baseName + "_" + suffix)) {
            suffix++;
        }
        return baseName + "_" + suffix;
    }

    private static boolean fieldNameExists(TypeDeclaration<?> type, String name) {
        for (FieldDeclaration fd : type.getFields()) {
            for (VariableDeclarator vd : fd.getVariables()) {
                if (vd.getNameAsString().equals(name)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String extractReportedValue(String description) {
        if (description == null) {
            return null;
        }
        Matcher m = MAGIC_VALUE_PATTERN.matcher(description);
        return m.find() ? m.group(1).trim() : null;
    }

    private static String normalizeLong(String val) {
        if (val == null) return "";
        String trimmed = val.trim();
        if (trimmed.endsWith("l") || trimmed.endsWith("L")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed.toUpperCase(Locale.ROOT);
    }
}
