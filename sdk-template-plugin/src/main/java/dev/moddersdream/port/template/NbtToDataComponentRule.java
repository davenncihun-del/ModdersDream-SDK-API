package dev.moddersdream.port.template;

import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.visitor.VoidVisitorAdapter;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.VariableDeclarator;
import dev.moddersdream.port.api.MigrationContext;
import dev.moddersdream.port.api.PortRule;
import dev.moddersdream.port.api.PortingRule;

import java.util.Set;

@PortRule(from = "1.20.4", to = "1.20.5", id = "nbt-to-data-components",
    description = "Flags ItemStack NBT access for a type-aware Data Components migration")
public final class NbtToDataComponentRule implements PortingRule {
    private static final Set<String> NBT_METHODS = Set.of(
        "getTag", "getOrCreateTag", "hasTag", "setTag");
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
        String receiver = call.getScope().orElseThrow().toString();
        if (receiver.endsWith("ItemStack") || receiver.equals("stack")
                || receiver.equals("itemStack") || receiver.endsWith(".stack")
                || receiver.endsWith(".itemStack")) {
            return true;
        }
        String variableName = receiver.substring(receiver.lastIndexOf('.') + 1);
        return call.findCompilationUnit().map(unit ->
            unit.findAll(VariableDeclarator.class).stream()
                .anyMatch(variable -> variable.getNameAsString().equals(variableName)
                    && variable.getType().asString().endsWith("ItemStack"))
                || unit.findAll(Parameter.class).stream()
                .anyMatch(parameter -> parameter.getNameAsString().equals(variableName)
                    && parameter.getType().asString().endsWith("ItemStack")))
            .orElse(false);
    }
}
