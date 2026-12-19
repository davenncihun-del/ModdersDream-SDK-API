package dev.moddersdream.port.builtin;

import com.github.javaparser.Range;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.expr.MethodCallExpr;
import dev.moddersdream.port.api.MigrationContext;
import dev.moddersdream.port.api.PortRule;
import dev.moddersdream.port.api.PortingRule;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

@PortRule(
    from = "1.20.4",
    to = "1.20.5",
    id = "block-entity-holder-lookup",
    priority = 130,
    description = "Migrates BlockEntity saveAdditional/load overrides to the 1.20.5+ HolderLookup.Provider signature"
)
public final class BlockEntityHolderLookupRule implements PortingRule {
    private static final String HOLDER_LOOKUP_IMPORT = "net.minecraft.core.HolderLookup";

    @Override
    public void apply(MigrationContext context) throws Exception {
        for (Path file : context.javaFiles()) {
            CompilationUnit unit = context.compilationUnit(file);
            String source = context.proposedChanges().getOrDefault(file,
                Files.readString(file, StandardCharsets.UTF_8));
            boolean changedAny = false;

            for (ClassOrInterfaceDeclaration type : unit.findAll(ClassOrInterfaceDeclaration.class)) {
                if (!extendsBlockEntity(type)) {
                    continue;
                }
                for (MethodDeclaration method : type.getMethods()) {
                    if (method.getParameters().size() != 1) {
                        continue;
                    }
                    Parameter param = method.getParameter(0);
                    String paramType = param.getType().asString();
                    if (!paramType.equals("CompoundTag") && !paramType.endsWith(".CompoundTag")) {
                        continue;
                    }
                    String methodName = method.getNameAsString();
                    if (!methodName.equals("saveAdditional") && !methodName.equals("load")) {
                        continue;
                    }

                    // Append HolderLookup.Provider registries parameter
                    Range paramRange = param.getRange().orElse(null);
                    if (paramRange != null) {
                        int pStart = DataComponentsSemanticRule.sourceOffset(source,
                            paramRange.begin.line, paramRange.begin.column);
                        int pEnd = DataComponentsSemanticRule.sourceOffset(source,
                            paramRange.end.line, paramRange.end.column + 1);
                        if (pStart >= 0 && pEnd <= source.length() && pEnd >= pStart) {
                            String expectedParam = source.substring(pStart, pEnd);
                            String newParam = expectedParam + ", HolderLookup.Provider registries";
                            if (context.proposeSourceEdit(file, pStart, pEnd, expectedParam, newParam,
                                    "block-entity-holder-lookup", 130, 0.88)) {
                                changedAny = true;
                            }
                        }
                    }

                    if (methodName.equals("load")) {
                        Range nameRange = method.getName().getRange().orElse(null);
                        if (nameRange != null) {
                            int nStart = DataComponentsSemanticRule.sourceOffset(source,
                                nameRange.begin.line, nameRange.begin.column);
                            int nEnd = DataComponentsSemanticRule.sourceOffset(source,
                                nameRange.end.line, nameRange.end.column + 1);
                            if (nStart >= 0 && nEnd <= source.length() && nEnd >= nStart
                                    && source.substring(nStart, nEnd).equals("load")) {
                                if (context.proposeSourceEdit(file, nStart, nEnd, "load", "loadAdditional",
                                        "block-entity-holder-lookup", 130, 0.88)) {
                                    changedAny = true;
                                }
                            }
                        }
                    }

                    // Update matching super.saveAdditional(tag) / super.load(tag) calls inside the method
                    for (MethodCallExpr call : method.findAll(MethodCallExpr.class)) {
                        if (call.getScope().isEmpty() || !call.getScope().get().isSuperExpr()) {
                            continue;
                        }
                        if (!call.getNameAsString().equals(methodName) || call.getArguments().size() != 1) {
                            continue;
                        }
                        Range callRange = call.getRange().orElse(null);
                        String argText = DataComponentsSemanticRule.sliceNode(source, call.getArgument(0));
                        if (callRange == null || argText == null) {
                            continue;
                        }
                        int cStart = DataComponentsSemanticRule.sourceOffset(source,
                            callRange.begin.line, callRange.begin.column);
                        int cEnd = DataComponentsSemanticRule.sourceOffset(source,
                            callRange.end.line, callRange.end.column + 1);
                        if (cStart < 0 || cEnd > source.length() || cEnd < cStart) {
                            continue;
                        }
                        String expectedCall = source.substring(cStart, cEnd);
                        String targetMethod = methodName.equals("load") ? "loadAdditional" : "saveAdditional";
                        String replacementCall = "super." + targetMethod + "(" + argText + ", registries)";
                        if (context.proposeSourceEdit(file, cStart, cEnd, expectedCall, replacementCall,
                                "block-entity-holder-lookup", 130, 0.88)) {
                            changedAny = true;
                        }
                    }
                }
            }

            if (changedAny) {
                DataComponentsSemanticRule.ensureImport(context, file, unit, source,
                    HOLDER_LOOKUP_IMPORT, "block-entity-holder-lookup", 130);
            }
        }
    }

    private static boolean extendsBlockEntity(ClassOrInterfaceDeclaration type) {
        return type.getExtendedTypes().stream()
            .map(ext -> ext.getNameAsString())
            .anyMatch(name -> name.equals("BlockEntity") || name.equals("TileEntity")
                || name.endsWith("BlockEntity"));
    }
}
