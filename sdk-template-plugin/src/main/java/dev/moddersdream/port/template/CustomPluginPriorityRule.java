package dev.moddersdream.port.template;

import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.visitor.VoidVisitorAdapter;
import dev.moddersdream.port.api.MigrationContext;
import dev.moddersdream.port.api.PortRule;
import dev.moddersdream.port.api.PortingRule;

@PortRule(
    from = "1.16.5",
    to = "1.17.1",
    id = "template-custom-priority",
    priority = 200,
    sourceNamespace = "MCP",
    targetNamespace = "MOJANG",
    description = "Example custom plugin rule with priority and namespace metadata"
)
public final class CustomPluginPriorityRule implements PortingRule {
    @Override
    public void apply(MigrationContext context) throws Exception {
        for (var file : context.javaFiles()) {
            context.compilationUnit(file).accept(new VoidVisitorAdapter<Void>() {
                @Override
                public void visit(MethodCallExpr call, Void unused) {
                    super.visit(call, unused);
                    if (call.getNameAsString().equals("legacyEntrypoint")
                            && call.getScope().map(scope -> scope.toString().equals("CustomTemplateApi"))
                                .orElse(false)) {
                        int line = call.getBegin().map(position -> position.line).orElse(1);
                        context.flag(file, line,
                            "Replace CustomTemplateApi.legacyEntrypoint() with ModernTemplateApi.entrypoint().",
                            0.5);
                    }
                }
            }, null);
        }
    }
}
