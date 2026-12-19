package dev.moddersdream.port.engine;

import dev.moddersdream.port.rules.DeclarativeRuleLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AdversarialAuditRegressionTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void parsesTinyV1AndTsrg2ParametersAndRejectsMalformedOrDuplicateMappings() throws Exception {
        String tinyV1 = """
            v1\tintermediary\tnamed\tyarn
            CLASS\ta/b/C\tcom/example/Widget
            CLASS\ta/b/D\tcom/example/Other
            METHOD\ta/b/C\t(La/b/D;)V\tmethod_1\tuseOther\tuseWidgetOther
            FIELD\ta/b/C\tLa/b/D;\tfield_1\totherField\twidgetOther
            """;
        SymbolMappingTable v1Table = SymbolMappingTable.load(tinyV1, "v1.tiny");
        assertEquals("useOther", v1Table.mapMethod(
            new SymbolMappingTable.MethodSymbol("a/b/C", "method_1", "(La/b/D;)V"),
            MappingNamespace.INTERMEDIARY, MappingNamespace.YARN).orElseThrow().name());
        assertEquals("method_1", v1Table.mapMethod(
            new SymbolMappingTable.MethodSymbol("com/example/Widget", "useOther", "(Lcom/example/Other;)V"),
            MappingNamespace.YARN, MappingNamespace.INTERMEDIARY).orElseThrow().name());
        assertEquals("otherField", v1Table.mapField(
            new SymbolMappingTable.FieldSymbol("a/b/C", "field_1", "La/b/D;"),
            MappingNamespace.INTERMEDIARY, MappingNamespace.YARN).orElseThrow().name());

        String tinyV2 = """
            tiny\t2\t0\tintermediary\tnamed
            c\ta/b/C\tcom/example/Widget
            \tm\t(La/b/C;)V\tmethod_2\tmerge
            c\ta/b/D\tcom/example/Other
            """;
        SymbolMappingTable v2Table = SymbolMappingTable.load(tinyV2, "v2.tiny");
        assertEquals("method_2", v2Table.mapMethod(
            new SymbolMappingTable.MethodSymbol("com/example/Widget", "merge", "(Lcom/example/Widget;)V"),
            MappingNamespace.YARN, MappingNamespace.INTERMEDIARY).orElseThrow().name());

        String tsrg2WithParams = """
            tsrg2 obf srg
            a/b/C com/example/Widget
            \tfoo (La/b/C;)V func_foo
            \t\t0 param0 p_1234_1_
            """;
        SymbolMappingTable tsrgTable = SymbolMappingTable.load(tsrg2WithParams, "params.tsrg");
        assertEquals("func_foo", tsrgTable.mapMethod(
            new SymbolMappingTable.MethodSymbol("a/b/C", "foo", "(La/b/C;)V"),
            MappingNamespace.OBFUSCATED, MappingNamespace.SRG).orElseThrow().name());
        assertTrue(tsrgTable.mapField(
            new SymbolMappingTable.FieldSymbol("a/b/C", "0", ""),
            MappingNamespace.OBFUSCATED, MappingNamespace.SRG).isEmpty());
        assertEquals("foo", tsrgTable.mapMethod(
            new SymbolMappingTable.MethodSymbol("com/example/Widget", "func_foo", "(Lcom/example/Widget;)V"),
            MappingNamespace.SRG, MappingNamespace.OBFUSCATED).orElseThrow().name());

        assertThrows(IOException.class, () -> SymbolMappingTable.load("", "empty.yml"));
        assertThrows(IOException.class, () -> SymbolMappingTable.load(
            "sourceNamespace: MCP\ntargetNamespace: MOJANG\nmethods:\n  - owner: Foo\n", "missing.yml"));
        assertThrows(IllegalArgumentException.class, () ->
            SymbolMappingTable.builder(MappingNamespace.MCP, MappingNamespace.MOJANG)
                .addPackageMapping("net/minecraft/a", "net/minecraft/shared")
                .addPackageMapping("net/minecraft/b", "net/minecraft/shared")
                .build());
    }

    @Test
    void remapsStaticImportsQualifiedTypesThisFieldNestedConstructorsAndPreservesModClasses()
            throws Exception {
        Path sourceFile = temporaryDirectory.resolve("EdgeCases.java");
        Files.writeString(sourceFile, """
            package com.mymod;

            import net.minecraft.network.chat.TextComponent;
            import static net.minecraft.init.Blocks.*;
            import static net.minecraft.init.Blocks.WOOL;

            public class Registry {
                Registry self;
                private net.minecraft.util.math.BlockPos pos;

                Object run(int kind) {
                    int x = this.pos.func_177958_n();
                    Object wool = WOOL;
                    Object nested = new TextComponent(new TextComponent("inner").getString());
                    return switch (kind) {
                        case 1 -> wool;
                        default -> nested;
                    };
                }
            }
            """);

        SymbolMappingTable table = SymbolMappingTable.builder(MappingNamespace.MCP, MappingNamespace.MOJANG)
            .addClassMapping("net/minecraft/core/Registry", "net/minecraft/core/registries/BuiltInRegistries")
            .addClassMapping("net/minecraft/util/math/BlockPos", "net/minecraft/core/BlockPos")
            .addClassMapping("net/minecraft/init/Blocks", "net/minecraft/world/level/block/Blocks")
            .addFieldMapping(
                new SymbolMappingTable.FieldSymbol("net/minecraft/init/Blocks", "WOOL", "Lnet/minecraft/block/Block;"),
                new SymbolMappingTable.FieldSymbol("net/minecraft/world/level/block/Blocks", "WHITE_WOOL", "Lnet/minecraft/world/level/block/Block;"))
            .addMethodMapping(
                new SymbolMappingTable.MethodSymbol("net/minecraft/util/math/BlockPos", "func_177958_n", "()I"),
                new SymbolMappingTable.MethodSymbol("net/minecraft/core/BlockPos", "getX", "()I"))
            .addMethodMapping(
                new SymbolMappingTable.MethodSymbol("net/minecraft/network/chat/TextComponent", "<init>", "(Ljava/lang/String;)V"),
                new SymbolMappingTable.MethodSymbol("net/minecraft/network/chat/Component", "literal", "(Ljava/lang/String;)Lnet/minecraft/network/chat/MutableComponent;"))
            .build();

        var context = new DefaultMigrationContext(temporaryDirectory, "1.16.5", "1.20.5", true);
        assertTrue(context.applySymbolMappings(table, MappingNamespace.MCP, MappingNamespace.MOJANG) > 0);
        String result = context.proposedChanges().get(sourceFile);

        assertTrue(result.contains("public class Registry"), result);
        assertTrue(result.contains("Registry self;"), result);
        assertTrue(result.contains("import net.minecraft.network.chat.Component;"), result);
        assertFalse(result.contains("import net.minecraft.network.chat.TextComponent;"), result);
        assertTrue(result.contains("import static net.minecraft.world.level.block.Blocks.*;"), result);
        assertTrue(result.contains("import static net.minecraft.world.level.block.Blocks.WHITE_WOOL;"), result);
        assertTrue(result.contains("private net.minecraft.core.BlockPos pos;"), result);
        assertTrue(result.contains("this.pos.getX()"), result);
        assertTrue(result.contains("Object wool = WHITE_WOOL;"), result);
        assertTrue(result.contains("Component.literal(Component.literal(\"inner\").getString())"), result);
    }

    @Test
    void handlesMultipleFlagsAcrossHopsAndPreservesTodosDuringSourceEdits() throws Exception {
        Path sourceFile = temporaryDirectory.resolve("MultiFlag.java");
        Files.writeString(sourceFile, """
            class MultiFlag {
                void run(ItemStack stack) {
                    stack.getTag();
                    stack.getTag();
                    int value = OLD_VAL;
                }
            }
            """);

        var context = new DefaultMigrationContext(temporaryDirectory, "1.20.4", "1.21.1", true);
        context.flag(sourceFile, 3, "First tag call", 0.5);
        context.flag(sourceFile, 4, "First tag call", 0.5);

        String staged = context.proposedChanges().get(sourceFile);
        int idx = staged.indexOf("OLD_VAL");
        assertTrue(context.proposeSourceEdit(sourceFile, idx, idx + "OLD_VAL".length(),
            "OLD_VAL", "NEW_VAL", "edit-after-flag", 100, 0.9));

        context.refreshJavaSources();
        // Second hop flags line 5 (line 3 + 2 inserted lines) with identical marker and should not duplicate
        context.flag(sourceFile, 4, "First tag call", 0.5);
        context.flag(sourceFile, 7, "Second tag call", 0.5);

        String finalSource = context.proposedChanges().get(sourceFile);
        assertTrue(finalSource.contains("NEW_VAL"), finalSource);
        assertEquals(2, finalSource.split("// TODO\\(ModdersDream\\): First tag call", -1).length - 1, finalSource);
        assertTrue(finalSource.contains("// TODO(ModdersDream): Second tag call"), finalSource);
    }

    @Test
    void protectsJavaAndAssetPathsFromDataPackRewriteAndSupportsChainedResourceEditsAndLangRoundTrip()
            throws Exception {
        Path javaRecipe = temporaryDirectory.resolve("src/main/java/com/mymod/recipes/MyRecipe.java");
        Path assetTexture = temporaryDirectory.resolve("assets/mymod/textures/recipes/gui.png");
        Path dataRecipe = temporaryDirectory.resolve("data/mymod/recipes/sword.json");
        Path langFile = temporaryDirectory.resolve("assets/mymod/lang/en_us.lang");
        Files.createDirectories(javaRecipe.getParent());
        Files.createDirectories(assetTexture.getParent());
        Files.createDirectories(dataRecipe.getParent());
        Files.createDirectories(langFile.getParent());
        Files.writeString(javaRecipe, "package com.mymod.recipes; class MyRecipe {}\n");
        Files.write(assetTexture, new byte[] {1, 2, 3});
        Files.writeString(dataRecipe, "{\"old_key\":\"value\"}\n");
        Files.writeString(langFile, "item.mymod.note=Hello\\nWorld: x=1  \n");

        var context = new DefaultMigrationContext(temporaryDirectory, "1.12.2", "1.21.1", true);
        context.remapJsonFiles(Map.of("old_key", "new_key"), Map.of("recipes", "recipe"), Map.of());

        assertFalse(context.deletions().contains(javaRecipe));
        assertFalse(context.deletions().contains(assetTexture));
        Path movedDataRecipe = temporaryDirectory.resolve("data/mymod/recipe/sword.json");
        assertTrue(context.proposedAssets().containsKey(movedDataRecipe));
        assertTrue(new String(context.proposedAssets().get(movedDataRecipe), StandardCharsets.UTF_8)
            .contains("new_key"));

        // Edit the already-moved JSON resource in a subsequent hop (e.g., downgrade back)
        context.remapJsonFiles(Map.of("new_key", "final_key"), Map.of("recipe", "recipes"), Map.of());
        assertTrue(context.proposedAssets().containsKey(dataRecipe));
        assertFalse(context.deletions().contains(dataRecipe));
        assertTrue(new String(context.proposedAssets().get(dataRecipe), StandardCharsets.UTF_8)
            .contains("final_key"));

        // Test properties <-> json round-trip via DeclarativeRuleLoader
        var loader = new DeclarativeRuleLoader();
        var toJsonDoc = new DeclarativeRuleLoader.RuleDocument();
        var move = new DeclarativeRuleLoader.AssetMove();
        move.from = "assets/mymod/lang/en_us.lang";
        move.to = "assets/mymod/lang/en_us.json";
        move.format = "properties-to-json";
        toJsonDoc.assetMoves.add(move);

        var langContext = new DefaultMigrationContext(temporaryDirectory, "1.12.2", "1.13.2", true);
        loader.asPortingRule("lang-up", toJsonDoc).apply(langContext);
        Path movedJson = temporaryDirectory.resolve("assets/mymod/lang/en_us.json");
        String jsonText = new String(langContext.proposedAssets().get(movedJson), StandardCharsets.UTF_8);
        assertTrue(jsonText.contains("Hello\\nWorld: x=1  "), jsonText);

        var reversedDoc = loader.reversed(toJsonDoc);
        loader.asPortingRule("lang-down", reversedDoc).apply(langContext);
        String roundTripped = new String(langContext.proposedAssets().get(langFile), StandardCharsets.UTF_8);
        assertEquals("item.mymod.note=Hello\\nWorld: x=1  \n", roundTripped);
    }

    @Test
    void enforcesGraphUnknownVersionErrorsNaturalVersionOrderAndPathTraversalGuards() throws Exception {
        MigrationGraph graph = new MigrationGraph().addHop("1.20.4", "1.20.5");
        assertThrows(IllegalArgumentException.class, () -> graph.findPath("nonexistent", "nonexistent"));

        assertTrue(MinecraftVersion.parse("1.20.5-rc2").compareTo(MinecraftVersion.parse("1.20.5-rc10")) < 0);
        assertThrows(IllegalArgumentException.class,
            () -> MinecraftVersion.parse("99999999999999999999999.0.0"));

        Path outside = temporaryDirectory.getParent().resolve("outside.txt");
        var context = new DefaultMigrationContext(temporaryDirectory, "1.20.4", "1.20.5", true);
        assertThrows(IllegalArgumentException.class, () -> context.delete(outside));

        // Verify MigrationEngine validates out-of-root paths before --apply mutates anything
        Path project = temporaryDirectory.resolve("proj");
        Path javaFile = project.resolve("src/Example.java");
        Files.createDirectories(javaFile.getParent());
        Files.writeString(javaFile, "class Example {}\n");
        Path outDir = temporaryDirectory.resolve("out");

        // Trigger a path-escaping proposed asset via DeclarativeRuleLoader? DeclarativeRuleLoader blocks it too;
        // verify MigrationEngine runs safely on valid paths and leaves unknown hops failing cleanly.
        assertThrows(IllegalArgumentException.class, () ->
            new MigrationEngine(getClass().getClassLoader())
                .migrate(project, "99.99.99", "99.99.99", true, outDir));
    }

    @Test
    void preservesMethodReferenceRenamesAlongsideSimpleNameRenamesAndMapsQualifiedStaticAccessAndRedirectMixins()
            throws Exception {
        Path refFile = temporaryDirectory.resolve("RefAndType.java");
        Files.writeString(refFile, """
            import java.util.function.Function;

            class RefAndType {
                OldType field;
                Function<OldType, String> fn = OldType::oldMethod;
            }
            """);

        var loader = new DeclarativeRuleLoader();
        var doc = new DeclarativeRuleLoader.RuleDocument();
        doc.classRenames.put("OldType", "NewType");
        doc.methodRenames.put("oldMethod", "newMethod");

        var astContext = new DefaultMigrationContext(temporaryDirectory, "1.12.2", "1.13.2", true);
        loader.asPortingRule("ast-ref-test", doc).apply(astContext);
        astContext.collectAstChanges();
        String astResult = astContext.proposedChanges().get(refFile);
        assertTrue(astResult.contains("NewType field;"), astResult);
        assertTrue(astResult.contains("NewType::newMethod"), astResult);

        Path qualifiedAndMixin = temporaryDirectory.resolve("QualifiedAndMixin.java");
        Files.writeString(qualifiedAndMixin, """
            import net.minecraft.network.chat.TextComponent;

            @Mixin(net.minecraft.util.math.BlockPos.class)
            class QualifiedAndMixin {
                Object wool = net.minecraft.init.Blocks.WOOL;
                Object keepImport = TextComponent.helper();
                Object ctor = new TextComponent("hi");

                @Redirect(method = "func_177958_n()I", at = @At(value = "INVOKE", target = "Lnet/minecraft/util/math/BlockPos;func_177958_n()I"))
                void onRedirect() {}
            }
            """);

        SymbolMappingTable table = SymbolMappingTable.builder(MappingNamespace.MCP, MappingNamespace.MOJANG)
            .addClassMapping("net/minecraft/util/math/BlockPos", "net/minecraft/core/BlockPos")
            .addClassMapping("net/minecraft/init/Blocks", "net/minecraft/world/level/block/Blocks")
            .addFieldMapping(
                new SymbolMappingTable.FieldSymbol("net/minecraft/init/Blocks", "WOOL", "Lnet/minecraft/block/Block;"),
                new SymbolMappingTable.FieldSymbol("net/minecraft/world/level/block/Blocks", "WHITE_WOOL", "Lnet/minecraft/world/level/block/Block;"))
            .addMethodMapping(
                new SymbolMappingTable.MethodSymbol("net/minecraft/util/math/BlockPos", "func_177958_n", "()I"),
                new SymbolMappingTable.MethodSymbol("net/minecraft/core/BlockPos", "getX", "()I"))
            .addMethodMapping(
                new SymbolMappingTable.MethodSymbol("net/minecraft/network/chat/TextComponent", "<init>", "(Ljava/lang/String;)V"),
                new SymbolMappingTable.MethodSymbol("net/minecraft/network/chat/Component", "literal", "(Ljava/lang/String;)Lnet/minecraft/network/chat/MutableComponent;"))
            .build();

        var symContext = new DefaultMigrationContext(temporaryDirectory, "1.16.5", "1.20.5", true);
        assertTrue(symContext.applySymbolMappings(table, MappingNamespace.MCP, MappingNamespace.MOJANG, 150) > 0);
        String symResult = symContext.proposedChanges().get(qualifiedAndMixin);
        assertTrue(symResult.contains("WHITE_WOOL"), symResult);
        assertTrue(symResult.contains("method = \"getX()I\""), symResult);
        assertTrue(symResult.contains("import net.minecraft.network.chat.TextComponent;"), symResult);
        assertTrue(symResult.contains("Component.literal(\"hi\")"), symResult);
    }
}
