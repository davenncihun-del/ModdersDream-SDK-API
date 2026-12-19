package dev.moddersdream.port.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PortCliEndToEndTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void migratesTheLegacyFixtureAcrossBuiltInHopsAndWritesReports() throws Exception {
        Path project = temporaryDirectory.resolve("legacy-mini-mod");
        copyFixture(project);
        Path output = temporaryDirectory.resolve("ported-output");

        int exitCode = new CommandLine(new PortCli()).execute(
            "--from", "1.12.2",
            "--to", "1.20.5",
            "--project", project.toString(),
            "--output", output.toString());

        assertEquals(0, exitCode);
        assertEquals("""
            package example;

            // TODO(ModdersDream): Review Minecraft package names and mappings for this version range.
            import net.minecraft.world.level.block.BlockState;

            public class LegacyBlock {
                private BlockState state;

                public BlockState state() {
                    return state;
                }
            }
            """, readNormalized(output.resolve("src/main/java/example/LegacyBlock.java")));
        assertEquals("""
            package example;

            public class LegacyItem {
                // TODO(ModdersDream): Map legacy metadata values to flattened block or item identifiers; verify every metadata value.
                public int getMetadata(int damage) {
                    return damage;
                }
            }
            """, readNormalized(output.resolve("src/main/java/example/LegacyItem.java")));
        assertEquals("""
            package example;

            class StackNbtUse {
                void update(ItemStack stack) {
                    // TODO(ModdersDream): Migrate ItemStack NBT calls to DataComponents.CUSTOM_DATA; replace tag reads with stack.get(DataComponents.CUSTOM_DATA) and migrate standard keys to DAMAGE, CUSTOM_NAME, LORE, UNBREAKABLE, or ENCHANTMENTS.
                    stack.getTag();
                    // TODO(ModdersDream): Migrate ItemStack NBT calls to DataComponents.CUSTOM_DATA; initialize or update CUSTOM_DATA explicitly, preserving default values and dynamic keys.
                    stack.getOrCreateTag();
                    // TODO(ModdersDream): Migrate ItemStack NBT calls to DataComponents.CUSTOM_DATA; check CUSTOM_DATA presence and migrate standard keys to their dedicated DataComponents.
                    stack.hasTag();
                    // TODO(ModdersDream): Migrate ItemStack NBT calls to DataComponents.CUSTOM_DATA; wrap the compound in CustomData and call stack.set(DataComponents.CUSTOM_DATA, value); preserve existing merge semantics.
                    stack.setTag(null);
                }
            }
            """, readNormalized(output.resolve("src/main/java/example/StackNbtUse.java")));
        assertEquals("""
            package example;

            // TODO(ModdersDream): Review custom TileEntity registration and migrate it to the modern BlockEntity API.
            class LegacyTileEntity extends BlockEntity {
                // TODO(ModdersDream): Review custom TileEntity NBT serialization and migrate it to the modern BlockEntity save/load API.
                void writeToNBT() {}
            }
            """, readNormalized(output.resolve("src/main/java/example/LegacyTileEntity.java")));

        assertTrue(Files.exists(output.resolve(
            "src/main/resources/assets/fixture/textures/block/stone.png")));
        assertTrue(Files.exists(output.resolve(
            "src/main/resources/assets/fixture/textures/item/apple.png")));
        assertTrue(Files.exists(output.resolve(
            "src/main/resources/assets/fixture/models/block/stone.json")));
        assertTrue(Files.exists(output.resolve(
            "src/main/resources/assets/fixture/models/item/apple.json")));
        assertEquals("""
            {
              "item.fixture.name" : "Fixture Item"
            }
            """, readNormalized(output.resolve(
                "src/main/resources/assets/fixture/lang/en_us.json")));
        assertFalse(Files.exists(output.resolve(
            "src/main/resources/assets/fixture/textures/blocks/stone.png")));
        assertFalse(Files.exists(output.resolve(
            "src/main/resources/assets/fixture/lang/en_us.lang")));

        String report = Files.readString(output.resolve("migration-report.html"));
        assertTrue(report.contains("Minecraft migration: 1.12.2"));
        assertTrue(report.matches("(?s).*\\d+ proposed file changes; "
            + "\\d+ manual review item\\(s\\)\\..*"));
        String todo = Files.readString(output.resolve("MIGRATION_TODO.md"));
        assertTrue(todo.contains("flattened block or item identifiers"));
        assertTrue(todo.contains("DataComponents.CUSTOM_DATA"));
        assertTrue(todo.contains("custom TileEntity NBT serialization"));
        String markdownReport = Files.readString(output.resolve("migration-report.md"));
        String jsonReport = Files.readString(output.resolve("migration-report.json"));
        assertTrue(markdownReport.contains("Version hops"));
        assertTrue(markdownReport.contains("TODO warnings"));
        assertTrue(jsonReport.contains("\"versionHops\""));
        assertTrue(jsonReport.contains("\"todos\""));
    }

    @Test
    void migratesFlatteningMcpAndSrgFrom1122To1132() throws Exception {
        Path mcpProject = temporaryDirectory.resolve("mcp-112");
        Path mcpJava = mcpProject.resolve("src/main/java/example/FlatteningMod.java");
        Files.createDirectories(mcpJava.getParent());
        Files.writeString(mcpJava, """
            package example;

            import net.minecraft.block.state.IBlockState;
            import net.minecraft.init.Blocks;

            public class FlatteningMod {
                private IBlockState state;

                public Object wool() {
                    return Blocks.WOOL;
                }
            }
            """);
        Files.writeString(mcpProject.resolve("pack.mcmeta"), "{\"pack\":{\"pack_format\":3}}\n");
        Path mcpOutput = temporaryDirectory.resolve("mcp-113-out");

        int mcpExit = new CommandLine(new PortCli()).execute(
            "--from", "1.12.2",
            "--to", "1.13.2",
            "--from-namespace", "MCP",
            "--to-namespace", "YARN",
            "--project", mcpProject.toString(),
            "--output", mcpOutput.toString());
        assertEquals(0, mcpExit);

        String portedMcp = readNormalized(mcpOutput.resolve("src/main/java/example/FlatteningMod.java"));
        assertTrue(portedMcp.contains("import net.minecraft.block.BlockState;"), portedMcp);
        assertTrue(portedMcp.contains("import net.minecraft.block.Blocks;"), portedMcp);
        assertTrue(portedMcp.contains("private BlockState state;"), portedMcp);
        assertTrue(portedMcp.contains("return Blocks.WHITE_WOOL;"), portedMcp);
        assertTrue(readNormalized(mcpOutput.resolve("pack.mcmeta")).contains("\"pack_format\" : 4"));

        Path srgProject = temporaryDirectory.resolve("srg-112");
        Path srgJava = srgProject.resolve("src/main/java/example/SrgMod.java");
        Files.createDirectories(srgJava.getParent());
        Files.writeString(srgJava, """
            package example;

            import net.minecraft.init.Blocks;
            import net.minecraft.util.math.BlockPos;

            public class SrgMod {
                public int readX(BlockPos pos) {
                    Object wool = Blocks.field_150325_L;
                    return pos.func_177958_n();
                }
            }
            """);
        Path srgOutput = temporaryDirectory.resolve("srg-113-out");

        int srgExit = new CommandLine(new PortCli()).execute(
            "--from", "1.12.2",
            "--to", "1.13.2",
            "--from-namespace", "SRG",
            "--to-namespace", "YARN",
            "--project", srgProject.toString(),
            "--output", srgOutput.toString());
        assertEquals(0, srgExit);

        String portedSrg = readNormalized(srgOutput.resolve("src/main/java/example/SrgMod.java"));
        assertTrue(portedSrg.contains("Blocks.WHITE_WOOL"), portedSrg);
        assertTrue(portedSrg.contains("pos.getX()"), portedSrg);
    }

    @Test
    void migratesMultiHopFrom1165McpTo1211Mojang() throws Exception {
        Path project = temporaryDirectory.resolve("mod-116");
        Path javaFile = project.resolve("src/main/java/example/MultiHopMod.java");
        Files.createDirectories(javaFile.getParent());
        Files.writeString(javaFile, """
            package example;

            import net.minecraft.block.Block;
            import net.minecraft.network.chat.TextComponent;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.util.math.BlockPos;

            public class MultiHopMod {
                private Block block;
                private BlockPos pos;

                public Object run(ItemStack stack) {
                    stack.getOrCreateTag();
                    Object text = new TextComponent("Hello");
                    ResourceLocation a = new ResourceLocation("mod", "item");
                    ResourceLocation b = new ResourceLocation("mod:item");
                    return text;
                }
            }
            """);
        Files.writeString(project.resolve("pack.mcmeta"), "{\"pack\":{\"pack_format\":6}}\n");
        Path tag = project.resolve("data/example/tags/items/ingots.json");
        Path recipe = project.resolve("data/example/recipes/sword.json");
        Files.createDirectories(tag.getParent());
        Files.createDirectories(recipe.getParent());
        Files.writeString(tag, "{\"values\":[]}\n");
        Files.writeString(recipe, "{\"type\":\"minecraft:crafting_shaped\"}\n");
        Path output = temporaryDirectory.resolve("mod-121-out");

        int exitCode = new CommandLine(new PortCli()).execute(
            "--from", "1.16.5",
            "--to", "1.21.1",
            "--from-namespace", "MCP",
            "--to-namespace", "MOJANG",
            "--project", project.toString(),
            "--output", output.toString());
        assertEquals(0, exitCode);

        String ported = readNormalized(output.resolve("src/main/java/example/MultiHopMod.java"));
        assertTrue(ported.contains("import net.minecraft.world.level.block.Block;"), ported);
        assertTrue(ported.contains("import net.minecraft.core.BlockPos;"), ported);
        assertTrue(ported.contains("Component.literal(\"Hello\")"), ported);
        assertTrue(ported.contains("// TODO(ModdersDream): Migrate ItemStack NBT calls to DataComponents.CUSTOM_DATA"), ported);
        assertTrue(ported.contains("ResourceLocation.fromNamespaceAndPath(\"mod\", \"item\")"), ported);
        assertTrue(ported.contains("ResourceLocation.parse(\"mod:item\")"), ported);

        assertTrue(readNormalized(output.resolve("pack.mcmeta")).contains("\"pack_format\" : 48"));
        assertTrue(Files.exists(output.resolve("data/example/tags/item/ingots.json")));
        assertTrue(Files.exists(output.resolve("data/example/recipe/sword.json")));
        assertFalse(Files.exists(output.resolve("data/example/tags/items/ingots.json")));
        assertFalse(Files.exists(output.resolve("data/example/recipes/sword.json")));

        String markdownReport = Files.readString(output.resolve("migration-report.md"));
        String jsonReport = Files.readString(output.resolve("migration-report.json"));
        assertTrue(markdownReport.contains("1.21.1"));
        assertTrue(jsonReport.contains("1.21.1"));
    }

    @Test
    void downgradesFrom1211To1205And1132To1122() throws Exception {
        Path latestProject = temporaryDirectory.resolve("mod-121");
        Path latestJava = latestProject.resolve("src/main/java/example/LatestMod.java");
        Files.createDirectories(latestJava.getParent());
        Files.writeString(latestJava, """
            package example;

            import net.minecraft.resources.ResourceLocation;

            public class LatestMod {
                public ResourceLocation id() {
                    return ResourceLocation.fromNamespaceAndPath("mod", "item");
                }
            }
            """);
        Files.writeString(latestProject.resolve("pack.mcmeta"), "{\"pack\":{\"pack_format\":48}}\n");
        Path singularTag = latestProject.resolve("data/example/tags/item/ingots.json");
        Path singularRecipe = latestProject.resolve("data/example/recipe/sword.json");
        Files.createDirectories(singularTag.getParent());
        Files.createDirectories(singularRecipe.getParent());
        Files.writeString(singularTag, "{\"values\":[]}\n");
        Files.writeString(singularRecipe, "{\"type\":\"minecraft:crafting_shaped\"}\n");
        Path downgrade1205Out = temporaryDirectory.resolve("mod-1205-out");

        int down1205Exit = new CommandLine(new PortCli()).execute(
            "--from", "1.21.1",
            "--to", "1.20.5",
            "--project", latestProject.toString(),
            "--output", downgrade1205Out.toString());
        assertEquals(0, down1205Exit);

        String down1205Java = readNormalized(downgrade1205Out.resolve("src/main/java/example/LatestMod.java"));
        assertTrue(down1205Java.contains("ResourceLocation.of(\"mod\", \"item\")"), down1205Java);
        assertTrue(readNormalized(downgrade1205Out.resolve("pack.mcmeta")).contains("\"pack_format\" : 41"));
        assertTrue(Files.exists(downgrade1205Out.resolve("data/example/tags/items/ingots.json")));
        assertTrue(Files.exists(downgrade1205Out.resolve("data/example/recipes/sword.json")));

        Path flattenedProject = temporaryDirectory.resolve("mod-113");
        Path flattenedJava = flattenedProject.resolve("src/main/java/example/FlattenedMod.java");
        Path stoneTexture = flattenedProject.resolve(
            "src/main/resources/assets/fixture/textures/block/stone.png");
        Files.createDirectories(flattenedJava.getParent());
        Files.createDirectories(stoneTexture.getParent());
        Files.writeString(flattenedJava, """
            package example;

            import net.minecraft.block.BlockState;
            import net.minecraft.block.Blocks;

            public class FlattenedMod {
                private BlockState state;

                public Object wool() {
                    return Blocks.WHITE_WOOL;
                }
            }
            """);
        Files.writeString(flattenedProject.resolve("pack.mcmeta"), "{\"pack\":{\"pack_format\":4}}\n");
        Files.write(stoneTexture, new byte[] {1, 2, 3});
        Path downgrade112Out = temporaryDirectory.resolve("mod-112-out");

        int down112Exit = new CommandLine(new PortCli()).execute(
            "--from", "1.13.2",
            "--to", "1.12.2",
            "--project", flattenedProject.toString(),
            "--output", downgrade112Out.toString());
        assertEquals(0, down112Exit);

        String down112Java = readNormalized(downgrade112Out.resolve("src/main/java/example/FlattenedMod.java"));
        assertTrue(down112Java.contains("import net.minecraft.block.state.IBlockState;"), down112Java);
        assertTrue(down112Java.contains("import net.minecraft.init.Blocks;"), down112Java);
        assertTrue(down112Java.contains("private IBlockState state;"), down112Java);
        assertTrue(down112Java.contains("return Blocks.WOOL;"), down112Java);
        assertTrue(readNormalized(downgrade112Out.resolve("pack.mcmeta")).contains("\"pack_format\" : 3"));
        assertTrue(Files.exists(downgrade112Out.resolve(
            "src/main/resources/assets/fixture/textures/blocks/stone.png")));
    }

    @Test
    void migrates1211YarnTo1215MojangAnd1204MojangTo1211YarnWithNamespaceHops() throws Exception {
        Path yarnProject = temporaryDirectory.resolve("mod-1211-yarn");
        Path yarnJava = yarnProject.resolve("src/main/java/example/ModernYarnMod.java");
        Files.createDirectories(yarnJava.getParent());
        Files.writeString(yarnJava, """
            package example;

            import net.minecraft.component.DataComponentTypes;
            import net.minecraft.item.Item;
            import net.minecraft.text.Text;
            import net.minecraft.util.Identifier;
            import net.minecraft.world.World;

            public class ModernYarnMod {
                private World world;

                public Object build(Item.Properties props, ArmorItem armor, CompoundTag tag) {
                    Identifier id = Identifier.of("mod", "sword");
                    Object comp = DataComponentTypes.class;
                    Text label = Text.translatable("item.mod.sword");
                    return id;
                }
            }
            """);
        Files.writeString(yarnProject.resolve("pack.mcmeta"), "{\"pack\":{\"pack_format\":48}}\n");
        Path mojangOut = temporaryDirectory.resolve("mod-1215-mojang-out");

        int exit1 = new CommandLine(new PortCli()).execute(
            "--from", "1.21.1",
            "--to", "1.21.5",
            "--from-namespace", "YARN",
            "--to-namespace", "MOJANG",
            "--project", yarnProject.toString(),
            "--output", mojangOut.toString());
        assertEquals(0, exit1);

        String portedMojang = readNormalized(mojangOut.resolve("src/main/java/example/ModernYarnMod.java"));
        assertTrue(portedMojang.contains("import net.minecraft.resources.ResourceLocation;"), portedMojang);
        assertTrue(portedMojang.contains("import net.minecraft.world.level.Level;"), portedMojang);
        assertTrue(portedMojang.contains("import net.minecraft.core.component.DataComponents;"), portedMojang);
        assertTrue(portedMojang.contains("ResourceLocation.fromNamespaceAndPath(\"mod\", \"sword\")"), portedMojang);
        assertTrue(portedMojang.contains("private Level world;"), portedMojang);
        assertTrue(portedMojang.contains("setId(ResourceKey<Item>)"), portedMojang);
        assertTrue(portedMojang.contains("1.21.5 removed ArmorItem"), portedMojang);
        assertTrue(portedMojang.contains("1.21.5 changed getInt/getString/getCompound/getList"), portedMojang);
        assertTrue(readNormalized(mojangOut.resolve("pack.mcmeta")).contains("\"pack_format\" : 71"));

        String mdReport = Files.readString(mojangOut.resolve("migration-report.md"));
        String jsonReport = Files.readString(mojangOut.resolve("migration-report.json"));
        assertTrue(mdReport.contains("Namespace hops"), mdReport);
        assertTrue(mdReport.contains("1.21.5 (YARN)"), mdReport);
        assertTrue(jsonReport.contains("\"namespaceHops\""), jsonReport);

        Path mojang1204 = temporaryDirectory.resolve("mod-1204-mojang");
        Path mojangJava = mojang1204.resolve("src/main/java/example/CrossNsMod.java");
        Files.createDirectories(mojangJava.getParent());
        Files.writeString(mojangJava, """
            package example;

            import net.minecraft.resources.ResourceLocation;

            public class CrossNsMod {
                public ResourceLocation key() {
                    return new ResourceLocation("mod", "gem");
                }
            }
            """);
        Path yarnOut = temporaryDirectory.resolve("mod-1211-yarn-out");

        int exit2 = new CommandLine(new PortCli()).execute(
            "--from", "1.20.4",
            "--to", "1.21.1",
            "--from-namespace", "MOJANG",
            "--to-namespace", "YARN",
            "--project", mojang1204.toString(),
            "--output", yarnOut.toString());
        assertEquals(0, exit2);

        String portedYarn = readNormalized(yarnOut.resolve("src/main/java/example/CrossNsMod.java"));
        assertTrue(portedYarn.contains("import net.minecraft.util.Identifier;"), portedYarn);
        assertTrue(portedYarn.contains("Identifier.of(\"mod\", \"gem\")"), portedYarn);

        // Verify downgrade 1.21.5 -> 1.21.1 reverses pack format cleanly
        Path downProject = temporaryDirectory.resolve("mod-1215-down");
        Files.createDirectories(downProject);
        Files.writeString(downProject.resolve("pack.mcmeta"), "{\"pack\":{\"pack_format\":71}}\n");
        Path downOut = temporaryDirectory.resolve("mod-1211-down-out");
        int exit3 = new CommandLine(new PortCli()).execute(
            "--from", "1.21.5",
            "--to", "1.21.1",
            "--project", downProject.toString(),
            "--output", downOut.toString());
        assertEquals(0, exit3);
        assertTrue(readNormalized(downOut.resolve("pack.mcmeta")).contains("\"pack_format\" : 48"));
    }

    private static void copyFixture(Path destination) throws Exception {
        Path fixture = fixtureDirectory();
        try (var paths = Files.walk(fixture)) {
            for (Path source : paths.toList()) {
                Path target = destination.resolve(fixture.relativize(source));
                if (Files.isDirectory(source)) {
                    Files.createDirectories(target);
                } else {
                    Files.createDirectories(target.getParent());
                    Files.copy(source, target);
                }
            }
        }
    }

    private static Path fixtureDirectory() throws URISyntaxException {
        return Path.of(PortCliEndToEndTest.class.getClassLoader()
            .getResource("fixtures/legacy-mini-mod").toURI());
    }

    private static String readNormalized(Path file) throws Exception {
        return Files.readString(file).replace("\r\n", "\n");
    }
}
