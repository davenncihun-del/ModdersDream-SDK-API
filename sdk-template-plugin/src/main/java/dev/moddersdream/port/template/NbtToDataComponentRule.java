package dev.moddersdream.port.template;

import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.visitor.VoidVisitorAdapter;
import dev.moddersdream.port.api.MigrationContext;
import dev.moddersdream.port.api.PortRule;
import dev.moddersdream.port.api.PortingRule;

import java.util.Optional;
import java.util.Set;

@PortRule(from = "1.20.4", to = "1.20.5", id = "nbt-to-data-components",
    description = "Flags ItemStack NBT access for a type-aware Data Components migration")
public final class NbtToDataComponentRule implements PortingRule {
    private static final Set<String> NBT_METHODS = Set.of(
        "getTag", "getOrCreateTag", "hasTag", "setTag");
    private static final Set<String> ITEM_STACK_FACTORY_METHODS = Set.of(
        "getMainHandItem", "getOffhandItem", "getItemInHand", "getItemStack");
    private static final String TODO_PREFIX =
        "Migrate ItemStack NBT calls to DataComponents.CUSTOM_DATA; ";

    @Override
    public void apply(MigrationContext context) throws Exception {
        for (var file : context.javaFiles()) {
            context.compilationUnit(file).accept(new VoidVisitorAdapter<Void>() {
                @Override
                public void visit(MethodCallExpr call, Void unused) {
                    super.visit(call, unused);
                    String name = call.getNameAsString();
                    if (NBT_METHODS.contains(name) && isItemStackReceiver(call)) {
                        int line = call.getBegin().map(position -> position.line).orElse(1);
                        context.flag(file, line, guidance(name), 0.4);
                    }
                }
            }, null);
        }
    }

    private static String guidance(String method) {
        String details = switch (method) {
            case "getTag" -> "replace tag reads with stack.get(DataComponents.CUSTOM_DATA) and migrate standard keys to DAMAGE, CUSTOM_NAME, LORE, UNBREAKABLE, or ENCHANTMENTS.";
            case "getOrCreateTag" -> "initialize or update CUSTOM_DATA explicitly, preserving default values and dynamic keys.";
            case "hasTag" -> "check CUSTOM_DATA presence and migrate standard keys to their dedicated DataComponents.";
            case "setTag" -> "wrap the compound in CustomData and call stack.set(DataComponents.CUSTOM_DATA, value); preserve existing merge semantics.";
            default -> throw new IllegalArgumentException("Unsupported ItemStack NBT method: " + method);
        };
        return TODO_PREFIX + details;
    }

    private static boolean isItemStackReceiver(MethodCallExpr call) {
        if (call.getScope().isEmpty()) {
            return false;
        }
        Expression scope = call.getScope().orElseThrow();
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
                    return Optional.of(variable.getType().asString());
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
