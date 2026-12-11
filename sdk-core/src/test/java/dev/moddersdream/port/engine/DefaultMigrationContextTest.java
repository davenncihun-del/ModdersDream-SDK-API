package dev.moddersdream.port.engine;

import dev.moddersdream.port.report.MigrationReportWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DefaultMigrationContextTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void mapsJavaSymbolsAndMixinTargetsWithoutChangingCommentsOrStrings() throws Exception {
        Path sourceFile = temporaryDirectory.resolve("Example.java");
        Files.writeString(sourceFile, """
            import net.minecraft.block.Block;
            import net.minecraft.block.BlockPos;
            import net.minecraft.block.BlockState;
            import net.minecraft.block.Blocks;

            @Mixin(Block.class)
            abstract class Example {
                Block block;
                BlockPos position;
                BlockState state;
                String text = "Block";
                // Block is mentioned in this comment.
                @Inject(method = "getDefaultState", at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/block/Block;getDefaultState()Lnet/minecraft/block/BlockState;"))
                void inject() {
                    Blocks.WOOL.defaultBlockState();
                }
            }
            """);
        var context = new DefaultMigrationContext(temporaryDirectory, "1.16.5", "1.17.1", true);
        var table = SymbolMappingTable.builder(MappingNamespace.MCP, MappingNamespace.MOJANG)
            .addClassMapping("net/minecraft/block/Block", "net/minecraft/world/level/block/SolidBlock")
            .addClassMapping("net/minecraft/block/BlockPos", "net/minecraft/core/BlockPos")
            .addClassMapping("net/minecraft/block/Blocks", "net/minecraft/world/level/block/Blocks")
            .addMethodMapping(
                new SymbolMappingTable.MethodSymbol("net/minecraft/block/Block",
                    "getDefaultState", "()Lnet/minecraft/block/BlockState;"),
                new SymbolMappingTable.MethodSymbol("net/minecraft/world/level/block/SolidBlock",
                    "defaultBlockState", "()Lnet/minecraft/world/level/block/BlockState;"))
            .addFieldMapping(
                new SymbolMappingTable.FieldSymbol("net/minecraft/block/Blocks",
                    "WOOL", "Lnet/minecraft/block/Block;"),
                new SymbolMappingTable.FieldSymbol("net/minecraft/world/level/block/Blocks",
                    "WHITE_WOOL", "Lnet/minecraft/world/level/block/Block;"))
            .build();

        assertTrue(context.applySymbolMappings(table, MappingNamespace.MCP, MappingNamespace.MOJANG) > 0);
        String result = context.proposedChanges().get(sourceFile);
        assertTrue(result.contains("import net.minecraft.world.level.block.SolidBlock;"), result);
        assertTrue(result.contains("import net.minecraft.core.BlockPos;"), result);
        assertTrue(result.contains("BlockPos position;"), result);
        assertTrue(result.contains("BlockState state;"), result);
        assertTrue(result.contains("String text = \"Block\";"), result);
        assertTrue(result.contains("// Block is mentioned in this comment."), result);
        assertTrue(result.contains("@Mixin(SolidBlock.class)"), result);
        assertTrue(result.contains("method = \"defaultBlockState\""), result);
        assertTrue(result.contains("Lnet/minecraft/world/level/block/SolidBlock;defaultBlockState()"
            + "Lnet/minecraft/world/level/block/BlockState;"), result);
        assertTrue(result.contains("Blocks.WHITE_WOOL.defaultBlockState()"), result);
    }

    @Test
    void resolvesOverlappingEditsByPriorityAndReportsTheRejectedEdit() throws Exception {
        Path source = temporaryDirectory.resolve("Conflict.java");
        Files.writeString(source, "class Example { Block block; }\n");
        var context = new DefaultMigrationContext(temporaryDirectory, "old", "new", true);
        String original = Files.readString(source);
        int start = original.indexOf("Block");

        assertTrue(context.proposeSourceEdit(source, start, start + 5, "Block",
            "StoneBlock", "low-priority", 10, 0.7));
        assertTrue(context.proposeSourceEdit(source, start, start + 5, "Block",
            "NewBlock", "high-priority", 20, 0.95));
        assertFalse(context.proposeSourceEdit(source, start, start + 5, "Block",
            "OtherBlock", "same-priority", 20, 0.8));

        assertTrue(context.proposedChanges().get(source).contains("NewBlock block;"));
        assertEquals(2, context.conflicts().size());
        assertEquals("high-priority", context.conflicts().get(0).winningRule());
        assertEquals("NewBlock", context.conflicts().get(1).retainedEdit());
    }

    @Test
    void remapsStructuredJsonPathsAndWritesMarkdownAndJsonReports() throws Exception {
        Path project = temporaryDirectory.resolve("mod");
        Files.createDirectories(project.resolve("data/example/tags/items"));
        Files.createDirectories(project.resolve("assets/example"));
        Path metadata = project.resolve("pack.mcmeta");
        Files.writeString(metadata, "{\"pack\":{\"pack_format\":3,\"description\":\"demo\"}}\n");
        Path tag = project.resolve("data/example/tags/items/ingots.json");
        Files.writeString(tag, "{\"old_key\":[\"example:ingot\"]}\n");

        var context = new DefaultMigrationContext(project, "1.12.2", "1.13.2", true);
        context.setVersionHops(List.of(new MigrationGraph.Hop("1.12.2", "1.13.2")));
        context.remapJsonFiles(Map.of("old_key", "new_key"),
            Map.of("tags/items", "tags/item"), Map.of(3, 4));

        assertTrue(context.proposedChanges().get(metadata).contains("\"pack_format\" : 4"));
        assertTrue(context.proposedAssets().containsKey(
            project.resolve("data/example/tags/item/ingots.json")));
        assertTrue(context.deletions().contains(tag));
        assertTrue(new String(context.proposedAssets().get(
            project.resolve("data/example/tags/item/ingots.json")), StandardCharsets.UTF_8)
            .contains("new_key"));

        Path report = temporaryDirectory.resolve("report");
        new MigrationReportWriter().write(context, report);
        String markdown = Files.readString(report.resolve("migration-report.md"));
        String json = Files.readString(report.resolve("migration-report.json"));
        assertTrue(markdown.contains("1.12.2` → `1.13.2"));
        assertTrue(markdown.contains("old_key` → `new_key"));
        assertTrue(json.contains("\"versionHops\""));
        assertTrue(json.contains("\"translations\""));
        assertTrue(json.contains("\"conflicts\""));
    }
}
