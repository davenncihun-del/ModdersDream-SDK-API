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
