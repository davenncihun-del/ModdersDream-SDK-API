package dev.moddersdream.port.builtin;

import dev.moddersdream.port.engine.DefaultMigrationContext;
import dev.moddersdream.port.engine.MappingNamespace;
import dev.moddersdream.port.engine.RuleDiscovery;
import dev.moddersdream.port.engine.SymbolMappingTable;
import dev.moddersdream.port.rules.DeclarativeRuleLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BundledMappingTablesTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void mapsFlatteningSymbolsAndLegacySrgNamesBidirectionally() throws Exception {
        SymbolMappingTable flattening = load("mappings/1.12.2-to-1.13.2.yml");
        var oldWool = new SymbolMappingTable.FieldSymbol(
            "net/minecraft/init/Blocks", "WOOL", "Lnet/minecraft/block/Block;");
        var newWool = flattening.mapField(oldWool,
            MappingNamespace.MCP, MappingNamespace.YARN).orElseThrow();
        assertEquals("WHITE_WOOL", newWool.name());
        assertEquals(oldWool, flattening.mapField(newWool,
            MappingNamespace.YARN, MappingNamespace.MCP).orElseThrow());
        assertEquals("net/minecraft/block/BlockState", flattening.mapClass(
            "net/minecraft/block/state/IBlockState", MappingNamespace.MCP,
            MappingNamespace.YARN).orElseThrow());

        SymbolMappingTable srg = load("mappings/1.12.2-mcp-to-srg.yml");
        assertEquals("func_177958_n", srg.mapMethodByOwnerAndName(
            "net/minecraft/util/math/BlockPos", "getX", "()I",
            MappingNamespace.MCP, MappingNamespace.SRG).orElseThrow().name());
    }

    @Test
    void mapsPackageSplitComponentRandomAndResourceLocationMilestones() throws Exception {
        SymbolMappingTable split = load("mappings/1.16.5-to-1.17.1.yml");
        assertEquals("net/minecraft/world/level/block/Block",
            split.mapClass("net/minecraft/block/Block", MappingNamespace.MCP,
                MappingNamespace.MOJANG).orElseThrow());
        assertEquals("strength", split.mapMethodByOwnerAndName(
            "net/minecraft/block/AbstractBlock$Properties", "hardnessAndResistance",
            "(FF)Lnet/minecraft/block/AbstractBlock$Properties;",
            MappingNamespace.MCP, MappingNamespace.MOJANG).orElseThrow().name());

        SymbolMappingTable components = load("mappings/1.18.2-to-1.19.4.yml");
        assertEquals("net/minecraft/util/RandomSource", components.mapClass(
            "java/util/Random", MappingNamespace.YARN, MappingNamespace.MOJANG).orElseThrow());
        assertEquals("translatable", components.mapMethodByOwnerAndName(
            "net/minecraft/network/chat/TranslatableComponent", "<init>",
            "(Ljava/lang/String;[Ljava/lang/Object;)V",
            MappingNamespace.YARN, MappingNamespace.MOJANG).orElseThrow().name());

        SymbolMappingTable dataComponents = load("mappings/1.20.1-to-1.20.5.yml");
        assertEquals("fromNamespaceAndPath", dataComponents.mapMethodByOwnerAndName(
            "net/minecraft/resources/ResourceLocation", "<init>",
            "(Ljava/lang/String;Ljava/lang/String;)V",
            MappingNamespace.YARN, MappingNamespace.MOJANG).orElseThrow().name());
        assertEquals("CUSTOM_DATA", dataComponents.mapFieldByOwnerAndName(
            "net/minecraft/world/item/ItemStack", "customData",
            "Lnet/minecraft/world/item/component/CustomData;",
            MappingNamespace.YARN, MappingNamespace.MOJANG).orElseThrow().name());

        SymbolMappingTable latest = load("mappings/1.20.5-to-1.21.1.yml");
        assertEquals("fromNamespaceAndPath", latest.mapMethodByOwnerAndName(
            "net/minecraft/resources/ResourceLocation", "of",
            "(Ljava/lang/String;Ljava/lang/String;)Lnet/minecraft/resources/ResourceLocation;",
            MappingNamespace.YARN, MappingNamespace.MOJANG).orElseThrow().name());
    }

    @Test
    void appliesBundledPackFormatAndPluralPathRules() throws Exception {
        Path metadata = temporaryDirectory.resolve("pack.mcmeta");
        Files.writeString(metadata, "{\"pack\":{\"pack_format\":3}}\n");

        var document = new DeclarativeRuleLoader().loadResource(
            getClass().getClassLoader(), "1.12.2", "1.13.2");
        var context = new DefaultMigrationContext(temporaryDirectory, "1.12.2", "1.13.2", true);
        new DeclarativeRuleLoader().asPortingRule("flattening", document).apply(context);

        assertTrue(context.proposedChanges().get(metadata).contains("\"pack_format\" : 4"));

        var latest = new DeclarativeRuleLoader().loadResource(
            getClass().getClassLoader(), "1.20.5", "1.21.1");
        assertEquals("tags/item", latest.resourcePathMappings.get("tags/items"));
        assertEquals(48, latest.packFormatMappings.get(41));

        Path latestProject = temporaryDirectory.resolve("latest");
        Path latestMetadata = latestProject.resolve("pack.mcmeta");
        Path tag = latestProject.resolve("data/example/tags/items/ingots.json");
        Files.createDirectories(tag.getParent());
        Files.writeString(latestMetadata, "{\"pack\":{\"pack_format\":41}}\n");
        Files.writeString(tag, "{\"values\":[]}\n");
        var latestContext = new DefaultMigrationContext(latestProject, "1.20.5", "1.21.1", true);
        new DeclarativeRuleLoader().asPortingRule("latest", latest).apply(latestContext);
        assertTrue(latestContext.proposedChanges().get(latestMetadata)
            .contains("\"pack_format\" : 48"));
        assertTrue(latestContext.proposedAssets().containsKey(
            latestProject.resolve("data/example/tags/item/ingots.json")));

        var downgrade = new RuleDiscovery(getClass().getClassLoader())
            .discoverDeclarativeForHop("1.21.1", "1.20.5");
        assertNotNull(downgrade);
        Path downgradeProject = temporaryDirectory.resolve("downgrade");
        Path downgradeMetadata = downgradeProject.resolve("pack.mcmeta");
        Path singularTag = downgradeProject.resolve("data/example/tags/item/ingots.json");
        Files.createDirectories(singularTag.getParent());
        Files.writeString(downgradeMetadata, "{\"pack\":{\"pack_format\":48}}\n");
        Files.writeString(singularTag, "{\"values\":[]}\n");
        var downgradeContext = new DefaultMigrationContext(
            downgradeProject, "1.21.1", "1.20.5", true);
        downgrade.rule().apply(downgradeContext);
        assertTrue(downgradeContext.proposedChanges().get(downgradeMetadata)
            .contains("\"pack_format\" : 41"));
        assertTrue(downgradeContext.proposedAssets().containsKey(
            downgradeProject.resolve("data/example/tags/items/ingots.json")));
    }

    @Test
    void mapsModernYarnMojangAnd1214To1215PackFormatsBidirectionally() throws Exception {
        SymbolMappingTable modern = load("mappings/1.21.1-yarn-to-mojang.yml");
        assertEquals("net/minecraft/resources/ResourceLocation",
            modern.mapClass("net/minecraft/util/Identifier",
                MappingNamespace.YARN, MappingNamespace.MOJANG).orElseThrow());
        assertEquals("net/minecraft/world/World",
            modern.mapClass("net/minecraft/world/level/Level",
                MappingNamespace.MOJANG, MappingNamespace.YARN).orElseThrow());
        assertEquals("fromNamespaceAndPath",
            modern.mapMethodByOwnerAndArity("net/minecraft/util/Identifier", "of", 2,
                MappingNamespace.YARN, MappingNamespace.MOJANG).orElseThrow().name());
        assertEquals("parse",
            modern.mapMethodByOwnerAndArity("net/minecraft/util/Identifier", "of", 1,
                MappingNamespace.YARN, MappingNamespace.MOJANG).orElseThrow().name());
        assertEquals("of",
            modern.mapMethodByOwnerAndArity("net/minecraft/resources/ResourceLocation", "fromNamespaceAndPath", 2,
                MappingNamespace.MOJANG, MappingNamespace.YARN).orElseThrow().name());

        var loader = new DeclarativeRuleLoader();
        var to1214 = loader.loadResource(getClass().getClassLoader(), "1.21.1", "1.21.4");
        assertNotNull(to1214);
        assertEquals(61, to1214.packFormatMappings.get(48));
        assertEquals(46, to1214.packFormatMappings.get(34));

        var to1215 = loader.loadResource(getClass().getClassLoader(), "1.21.4", "1.21.5");
        assertNotNull(to1215);
        assertEquals(71, to1215.packFormatMappings.get(61));
        assertEquals(55, to1215.packFormatMappings.get(46));
    }

    private static SymbolMappingTable load(String resource) throws Exception {
        try (InputStream input = BundledMappingTablesTest.class.getClassLoader()
                .getResourceAsStream(resource)) {
            if (input == null) {
                throw new IllegalStateException("Missing bundled mapping resource: " + resource);
            }
            return SymbolMappingTable.load(input, resource);
        }
    }
}
