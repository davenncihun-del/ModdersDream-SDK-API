package dev.moddersdream.port.engine;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

class SemanticResolutionTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void resolvesVarCastsConstructorsChainedMethodsAndInheritedOverrides() throws Exception {
        Path sourceFile = temporaryDirectory.resolve("SemanticCases.java");
        Files.writeString(sourceFile, """
            package com.mymod;

            import net.minecraft.util.math.BlockPos;

            public class SemanticCases extends BlockPos {
                BlockPos getPos() {
                    return this;
                }

                @Override
                public int func_177958_n() {
                    var inferred = new BlockPos(0, 0, 0);
                    int a = inferred.func_177958_n();
                    int b = new BlockPos(1, 2, 3).func_177958_n();
                    int c = ((BlockPos) (Object) this).func_177958_n();
                    int d = getPos().func_177958_n();
                    return a + b + c + d + super.func_177958_n();
                }
            }
            """);

        SymbolMappingTable table = SymbolMappingTable.builder(MappingNamespace.SRG, MappingNamespace.MCP)
            .addMethodMapping(
                new SymbolMappingTable.MethodSymbol("net/minecraft/util/math/BlockPos", "func_177958_n", "()I"),
                new SymbolMappingTable.MethodSymbol("net/minecraft/util/math/BlockPos", "getX", "()I"))
            .build();

        var context = new DefaultMigrationContext(temporaryDirectory, "1.12.2", "1.12.2", true);
        assertTrue(context.applySymbolMappings(table, MappingNamespace.SRG, MappingNamespace.MCP) >= 6);
        String result = context.proposedChanges().get(sourceFile);

        assertTrue(result.contains("public int getX()"), result);
        assertTrue(result.contains("int a = inferred.getX();"), result);
        assertTrue(result.contains("int b = new BlockPos(1, 2, 3).getX();"), result);
        assertTrue(result.contains("int c = ((BlockPos) (Object) this).getX();"), result);
        assertTrue(result.contains("int d = getPos().getX();"), result);
        assertTrue(result.contains("super.getX();"), result);
    }
}
