package dev.moddersdream.port.engine;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModMetadataMigratorTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void migratesFabricModJsonGradlePropertiesAndBuildGradleAcrossJava21Boundary() throws Exception {
        Path fabricJson = temporaryDirectory.resolve("src/main/resources/fabric.mod.json");
        Path gradleProps = temporaryDirectory.resolve("gradle.properties");
        Path buildGradle = temporaryDirectory.resolve("build.gradle.kts");
        Path packMeta = temporaryDirectory.resolve("pack.mcmeta");
        Files.createDirectories(fabricJson.getParent());
        Files.writeString(fabricJson, """
            {
              "schemaVersion": 1,
              "id": "example",
              "depends": {
                "fabricloader": ">=0.15.0",
                "minecraft": "~1.20.4",
                "java": ">=17",
                "fabric-api": "*"
              }
            }
            """);
        Files.writeString(gradleProps, """
            minecraft_version=1.20.4
            yarn_mappings=1.20.4+build.3
            fabric_version=0.96.0+1.20.4
            """);
        Files.writeString(buildGradle, """
            java {
                toolchain.languageVersion.set(JavaLanguageVersion.of(17))
                sourceCompatibility = JavaVersion.VERSION_17
            }
            tasks.withType<JavaCompile> {
                options.release.set(17)
            }
            """);
        Files.writeString(packMeta, """
            {
              "pack": {
                "pack_format": 22,
                "supported_formats": {"min_inclusive": 15, "max_inclusive": 22}
              }
            }
            """);

        var context = new DefaultMigrationContext(temporaryDirectory, "1.20.4", "1.21.4", true);
        context.remapJsonFiles(Map.of(), Map.of(), Map.of(22, 61));
        new ModMetadataMigrator().migrate(context);

        String updatedFabric = context.proposedChanges().get(fabricJson);
        assertTrue(updatedFabric.contains("\"minecraft\" : \"~1.21.4\""), updatedFabric);
        assertTrue(updatedFabric.contains("\"java\" : \">=21\""), updatedFabric);
        assertFalse(updatedFabric.contains("// TODO"), "JSON must not receive inline comments");
        assertTrue(context.todos().stream().anyMatch(t -> t.file().endsWith("fabric.mod.json")));

        String updatedProps = context.proposedChanges().get(gradleProps);
        assertTrue(updatedProps.contains("minecraft_version=1.21.4"), updatedProps);
        assertTrue(updatedProps.contains("# TODO(ModdersDream): Update yarn_mappings"), updatedProps);
        assertFalse(updatedProps.contains("// TODO(ModdersDream):"), updatedProps);

        String updatedBuild = context.proposedChanges().get(buildGradle);
        assertTrue(updatedBuild.contains("JavaLanguageVersion.of(21)"), updatedBuild);
        assertTrue(updatedBuild.contains("JavaVersion.VERSION_21"), updatedBuild);
        assertTrue(updatedBuild.contains("options.release.set(21)"), updatedBuild);

        String updatedPack = context.proposedChanges().get(packMeta);
        assertTrue(updatedPack.contains("\"pack_format\" : 61"), updatedPack);
        assertTrue(updatedPack.contains("\"max_inclusive\" : 61"), updatedPack);
    }

    @Test
    void migratesNeoForgeModsTomlForwardAndBackwardAcross1205() throws Exception {
        Path legacyToml = temporaryDirectory.resolve("src/main/resources/META-INF/mods.toml");
        Files.createDirectories(legacyToml.getParent());
        Files.writeString(legacyToml, """
            modLoader="javafml"
            [[dependencies.example]]
                modId="neoforge"
                mandatory=true
                versionRange="[20.4,)"
            [[dependencies.example]]
                modId="minecraft"
                mandatory=true
                versionRange="[1.20.4,1.21)"
            [[dependencies.example]]
                modId="jei"
                mandatory=false
                versionRange="[15,)"
            """);

        var upContext = new DefaultMigrationContext(temporaryDirectory, "1.20.4", "1.21.4", true);
        new ModMetadataMigrator().migrate(upContext);

        Path modernToml = temporaryDirectory.resolve("src/main/resources/META-INF/neoforge.mods.toml");
        assertTrue(upContext.proposedAssets().containsKey(modernToml));
        assertTrue(upContext.deletions().contains(legacyToml));
        String modernContent = new String(upContext.proposedAssets().get(modernToml), StandardCharsets.UTF_8);
        assertTrue(modernContent.contains("type=\"required\""), modernContent);
        assertTrue(modernContent.contains("type=\"optional\""), modernContent);
        assertTrue(modernContent.contains("versionRange=\"[1.21.4,1.21)\""), modernContent);

        // Downgrade back from 1.21.4 to 1.20.4
        Path downDir = temporaryDirectory.resolve("down");
        Path downModern = downDir.resolve("src/main/resources/META-INF/neoforge.mods.toml");
        Files.createDirectories(downModern.getParent());
        Files.writeString(downModern, modernContent);
        var downContext = new DefaultMigrationContext(downDir, "1.21.4", "1.20.4", true);
        new ModMetadataMigrator().migrate(downContext);

        Path downLegacy = downDir.resolve("src/main/resources/META-INF/mods.toml");
        assertTrue(downContext.proposedAssets().containsKey(downLegacy));
        assertTrue(downContext.deletions().contains(downModern));
        String restored = new String(downContext.proposedAssets().get(downLegacy), StandardCharsets.UTF_8);
        assertTrue(restored.contains("mandatory=true"), restored);
        assertTrue(restored.contains("mandatory=false"), restored);
        assertTrue(restored.contains("versionRange=\"[1.20.4,1.21)\""), restored);
    }

    @Test
    void computesExpectedJavaVersionsForMinecraftMilestones() {
        assertEquals(8, ModMetadataMigrator.requiredJavaVersion(MinecraftVersion.parse("1.12.2")));
        assertEquals(8, ModMetadataMigrator.requiredJavaVersion(MinecraftVersion.parse("1.16.5")));
        assertEquals(16, ModMetadataMigrator.requiredJavaVersion(MinecraftVersion.parse("1.17.1")));
        assertEquals(17, ModMetadataMigrator.requiredJavaVersion(MinecraftVersion.parse("1.18.2")));
        assertEquals(17, ModMetadataMigrator.requiredJavaVersion(MinecraftVersion.parse("1.20.4")));
        assertEquals(21, ModMetadataMigrator.requiredJavaVersion(MinecraftVersion.parse("1.20.5")));
        assertEquals(21, ModMetadataMigrator.requiredJavaVersion(MinecraftVersion.parse("1.21.5")));
    }
}
