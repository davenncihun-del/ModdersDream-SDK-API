package dev.moddersdream.port.builtin;

import com.github.javaparser.Range;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import dev.moddersdream.port.api.MigrationContext;
import dev.moddersdream.port.api.PortRule;
import dev.moddersdream.port.api.PortingRule;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;

@PortRule(
    from = "1.20.4",
    to = "1.20.5",
    id = "data-components-semantic-rewrite",
    priority = 150,
    description = "Rewrites unambiguous 1:1 ItemStack NBT helper methods to DataComponents API calls"
)
public final class DataComponentsSemanticRule implements PortingRule {
    private static final String DATA_COMPONENTS_IMPORT = "net.minecraft.core.component.DataComponents";
    private static final Set<String> ITEM_STACK_FACTORY_METHODS = Set.of(
        "getMainHandItem", "getOffhandItem", "getItemInHand", "getItemStack", "copy");

    @Override
    public void apply(MigrationContext context) throws Exception {
        for (Path file : context.javaFiles()) {
            CompilationUnit unit = context.compilationUnit(file);
            String source = context.proposedChanges().getOrDefault(file,
                Files.readString(file, StandardCharsets.UTF_8));
            boolean changedAny = false;

            for (MethodCallExpr call : unit.findAll(MethodCallExpr.class)) {
                if (!isItemStackReceiver(call)) {
                    continue;
                }
                String name = call.getNameAsString();
                Range range = call.getRange().orElse(null);
                Expression scope = call.getScope().orElse(null);
                if (range == null || scope == null) {
                    continue;
                }
                int start = sourceOffset(source, range.begin.line, range.begin.column);
                int end = sourceOffset(source, range.end.line, range.end.column + 1);
                if (start < 0 || end > source.length() || end < start) {
                    continue;
                }
                String expected = source.substring(start, end);
                String scopeText = sliceNode(source, scope);
                if (scopeText == null) {
                    continue;
                }
                String replacement = null;
                if (name.equals("hasCustomHoverName") && call.getArguments().isEmpty()) {
                    replacement = scopeText + ".has(DataComponents.CUSTOM_NAME)";
                } else if (name.equals("resetHoverName") && call.getArguments().isEmpty()) {
                    replacement = scopeText + ".remove(DataComponents.CUSTOM_NAME)";
                } else if (name.equals("setHoverName") && call.getArguments().size() == 1) {
                    String argText = sliceNode(source, call.getArgument(0));
                    if (argText != null) {
                        replacement = scopeText + ".set(DataComponents.CUSTOM_NAME, " + argText + ")";
                    }
                } else if (name.equals("removeTagKey") && call.getArguments().size() == 1
                        && call.getArgument(0) instanceof StringLiteralExpr literal
                        && literal.asString().equals("Unbreakable")) {
                    replacement = scopeText + ".remove(DataComponents.UNBREAKABLE)";
                }
                if (replacement != null && !replacement.equals(expected)) {
                    if (context.proposeSourceEdit(file, start, end, expected, replacement,
                            "data-components-semantic-rewrite", 150, 0.92)) {
                        changedAny = true;
                    }
                }
            }

            if (changedAny) {
                ensureImport(context, file, unit, source, DATA_COMPONENTS_IMPORT,
                    "data-components-semantic-rewrite", 150);
            }
        }
    }

    static boolean ensureImport(MigrationContext context, Path file, CompilationUnit unit,
                                String source, String qualifiedImport, String ruleId,
                                int priority) throws Exception {
        boolean alreadyImported = unit.getImports().stream()
            .anyMatch(imp -> !imp.isStatic() && imp.getNameAsString().equals(qualifiedImport));
        if (alreadyImported) {
            return false;
        }
        String separator = source.contains("\r\n") ? "\r\n" : "\n";
        String importLine = "import " + qualifiedImport + ";" + separator;
        if (!unit.getImports().isEmpty()) {
            var lastImport = unit.getImports().get(unit.getImports().size() - 1);
            Range range = lastImport.getRange().orElse(null);
            if (range != null) {
                int end = sourceOffset(source, range.end.line, range.end.column + 1);
                if (end >= 0 && end <= source.length()) {
                    int insertAt = skipLineBreak(source, end);
                    return context.proposeSourceEdit(file, insertAt, insertAt, "", importLine,
                        ruleId, priority, 0.95);
                }
            }
        }
        if (unit.getPackageDeclaration().isPresent()) {
            Range range = unit.getPackageDeclaration().get().getRange().orElse(null);
            if (range != null) {
                int end = sourceOffset(source, range.end.line, range.end.column + 1);
                if (end >= 0 && end <= source.length()) {
                    int insertAt = skipLineBreak(source, end);
                    return context.proposeSourceEdit(file, insertAt, insertAt, "",
                        separator + importLine, ruleId, priority, 0.95);
                }
            }
        }
        return context.proposeSourceEdit(file, 0, 0, "", importLine, ruleId, priority, 0.95);
    }

    private static int skipLineBreak(String source, int index) {
        if (index < source.length() && source.charAt(index) == '\r') {
            index++;
        }
        if (index < source.length() && source.charAt(index) == '\n') {
            index++;
        }
        return index;
    }

    static String sliceNode(String source, Node node) {
        Range range = node.getRange().orElse(null);
        if (range == null) {
            return null;
        }
        int start = sourceOffset(source, range.begin.line, range.begin.column);
        int end = sourceOffset(source, range.end.line, range.end.column + 1);
        if (start < 0 || end > source.length() || end < start) {
            return null;
        }
        return source.substring(start, end);
    }

    static int sourceOffset(String source, int line, int column) {
        int offset = 0;
        for (int currentLine = 1; currentLine < line && offset < source.length(); currentLine++) {
            int newline = source.indexOf('\n', offset);
            if (newline < 0) {
                return source.length();
            }
            offset = newline + 1;
        }
        return Math.min(source.length(), offset + column - 1);
    }

    private static boolean isItemStackReceiver(MethodCallExpr call) {
        if (call.getScope().isEmpty()) {
            return false;
        }
        Expression scope = call.getScope().orElseThrow();
        while (scope.isEnclosedExpr()) {
            scope = scope.asEnclosedExpr().getInner();
        }
        if (scope.isCastExpr()) {
            return stripTypeArgs(scope.asCastExpr().getType().asString()).endsWith("ItemStack");
        }
        if (scope instanceof MethodCallExpr chained) {
            return ITEM_STACK_FACTORY_METHODS.contains(chained.getNameAsString());
        }
        String receiver = scope.toString();
        String variableName = receiver.substring(receiver.lastIndexOf('.') + 1);
        Optional<String> declaredType = declaredVariableType(call, variableName);
        if (declaredType.isPresent()) {
            return stripTypeArgs(declaredType.get()).endsWith("ItemStack");
        }
        return receiver.endsWith("ItemStack") || receiver.equals("stack")
            || receiver.equals("itemStack") || receiver.endsWith(".stack")
            || receiver.endsWith(".itemStack");
    }

    private static Optional<String> declaredVariableType(MethodCallExpr call, String variableName) {
        Optional<MethodDeclaration> enclosingMethod = findAncestor(call, MethodDeclaration.class);
        if (enclosingMethod.isPresent()) {
            MethodDeclaration method = enclosingMethod.get();
            for (Parameter parameter : method.getParameters()) {
                if (parameter.getNameAsString().equals(variableName)) {
                    return Optional.of(parameter.getType().asString());
                }
            }
            for (VariableDeclarator variable : method.findAll(VariableDeclarator.class)) {
                if (variable.getNameAsString().equals(variableName)) {
                    String type = variable.getType().asString();
                    if (type.equals("var") && variable.getInitializer().isPresent()) {
                        Expression init = variable.getInitializer().get();
                        if (init.isObjectCreationExpr()) {
                            return Optional.of(init.asObjectCreationExpr().getType().asString());
                        }
                        if (init.isMethodCallExpr()
                                && ITEM_STACK_FACTORY_METHODS.contains(init.asMethodCallExpr().getNameAsString())) {
                            return Optional.of("ItemStack");
                        }
                    }
                    return Optional.of(type);
                }
            }
        }
        Optional<ClassOrInterfaceDeclaration> enclosingClass =
            findAncestor(call, ClassOrInterfaceDeclaration.class);
        if (enclosingClass.isPresent()) {
            ClassOrInterfaceDeclaration owner = enclosingClass.get();
            for (VariableDeclarator field : owner.findAll(VariableDeclarator.class)) {
                if (field.getNameAsString().equals(variableName)
                        && findAncestor(field, MethodDeclaration.class).isEmpty()) {
                    return Optional.of(field.getType().asString());
                }
            }
        }
        return Optional.empty();
    }

    private static <T extends Node> Optional<T> findAncestor(Node node, Class<T> type) {
        Optional<Node> current = node.getParentNode();
        while (current.isPresent()) {
            Node candidate = current.get();
            if (type.isInstance(candidate)) {
                return Optional.of(type.cast(candidate));
            }
            current = candidate.getParentNode();
        }
        return Optional.empty();
    }

    private static String stripTypeArgs(String type) {
        int generic = type.indexOf('<');
        return generic >= 0 ? type.substring(0, generic) : type;
    }
}
