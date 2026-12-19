package dev.moddersdream.port.cli;

import dev.moddersdream.port.engine.DefaultMigrationContext;
import dev.moddersdream.port.engine.MappingNamespace;
import dev.moddersdream.port.engine.RuleDiscovery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnnotatedRuleDiscoveryTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void discoversAndRunsTheBundledDataComponentRule() throws Exception {
        var rules = new RuleDiscovery(Thread.currentThread().getContextClassLoader()).discover();
        var rule = rules.stream()
            .filter(candidate -> candidate.id().equals("nbt-to-data-components"))
            .findFirst()
            .orElseThrow(() -> new AssertionError("Annotated template rule was not discovered"));
        assertTrue(new RuleDiscovery(Thread.currentThread().getContextClassLoader())
            .discoverDeclarativeRules().stream()
            .anyMatch(candidate -> candidate.from().equals("1.12.2")
                && candidate.to().equals("1.13.2")));
        assertTrue(rules.stream().anyMatch(candidate -> candidate.id()
            .equals("nbt-to-data-components-1.20.1")
            && candidate.from().equals("1.20.1") && candidate.to().equals("1.20.5")));
        assertTrue(new RuleDiscovery(Thread.currentThread().getContextClassLoader())
            .discoverMappingTables().stream()
            .anyMatch(mapping -> mapping.from().equals("1.12.2")
                && mapping.to().equals("1.13.2")));

        Path sourceFile = temporaryDirectory.resolve("Example.java");
        Files.writeString(sourceFile,
            "class Example { void update(ItemStack stack) { stack.getOrCreateTag(); } }\n");
        var context = new DefaultMigrationContext(temporaryDirectory, "1.20.4", "1.20.5", true);
        rule.rule().apply(context);
        context.collectAstChanges();

        assertTrue(context.proposedChanges().get(sourceFile)
            .contains("// TODO(ModdersDream): Migrate ItemStack NBT calls to DataComponents.CUSTOM_DATA"));
        assertTrue(context.todos().get(0).summary().contains("initialize or update CUSTOM_DATA"));
    }

    @Test
    void flagsEachCommonItemStackNbtMethodWithComponentGuidance() throws Exception {
        var rule = new RuleDiscovery(Thread.currentThread().getContextClassLoader()).discover().stream()
            .filter(candidate -> candidate.id().equals("nbt-to-data-components"))
            .findFirst().orElseThrow().rule();
        Path sourceFile = temporaryDirectory.resolve("AllNbtCalls.java");
        Files.writeString(sourceFile,
            "class Example { void update(ItemStack stack) { stack.getTag(); "
                + "stack.getOrCreateTag(); stack.hasTag(); stack.setTag(null); } }\n");
        var context = new DefaultMigrationContext(temporaryDirectory, "1.20.4", "1.20.5", true);
        rule.apply(context);

        assertTrue(context.todos().stream().anyMatch(todo -> todo.summary().contains("tag reads")));
        assertTrue(context.todos().stream().anyMatch(todo -> todo.summary().contains("initialize or update")));
        assertTrue(context.todos().stream().anyMatch(todo -> todo.summary().contains("check CUSTOM_DATA")));
        assertTrue(context.todos().stream().anyMatch(todo -> todo.summary().contains("wrap the compound")));
    }

    @Test
    void discoversCustomPluginYamlAndTsrgMappingTablesBidirectionally() throws Exception {
        var mappings = new RuleDiscovery(Thread.currentThread().getContextClassLoader())
            .discoverMappingTables();

        var customYaml = mappings.stream()
            .filter(mapping -> mapping.resourcePath()
                .equals("mappings/custom/1.20.5-to-1.21.1-template.yml"))
            .findFirst()
            .orElseThrow(() -> new AssertionError("Custom YAML mapping table was not discovered"));
        assertEquals(150, customYaml.priority());
        assertEquals("com/example/template/ModernHelper", customYaml.table().mapClass(
            "com/example/template/LegacyHelper", MappingNamespace.YARN,
            MappingNamespace.MOJANG).orElseThrow());
        assertEquals("oldCall", customYaml.table().mapMethodByOwnerAndName(
            "com/example/template/ModernHelper", "newCall", "()V",
            MappingNamespace.MOJANG, MappingNamespace.YARN).orElseThrow().name());

        var customTsrg = mappings.stream()
            .filter(mapping -> mapping.resourcePath()
                .equals("mappings/custom/1.16.5-to-1.17.1-template.tsrg"))
            .findFirst()
            .orElseThrow(() -> new AssertionError("Custom TSRG mapping table was not discovered"));
        assertEquals(140, customTsrg.priority());
        assertEquals("com/example/template/ModernTsrgHelper", customTsrg.table().mapClass(
            "com/example/template/LegacyTsrgHelper", MappingNamespace.MCP,
            MappingNamespace.MOJANG).orElseThrow());
        assertEquals("legacyTick", customTsrg.table().mapMethodByOwnerAndName(
            "com/example/template/ModernTsrgHelper", "modernTick", "()V",
            MappingNamespace.MOJANG, MappingNamespace.MCP).orElseThrow().name());
    }

    @Test
    void filtersRulesAndMappingTablesByNamespaceAndOrdersByPriority() throws Exception {
        var discovery = new RuleDiscovery(Thread.currentThread().getContextClassLoader());

        var mcpToMojangTables = discovery.discoverMappingTables(
            MappingNamespace.MCP, MappingNamespace.MOJANG);
        assertTrue(mcpToMojangTables.stream().anyMatch(mapping -> mapping.resourcePath()
            .equals("mappings/custom/1.16.5-to-1.17.1-template.tsrg")));
        assertFalse(mcpToMojangTables.stream().anyMatch(mapping -> mapping.resourcePath()
            .equals("mappings/1.12.2-to-1.13.2.yml")));
        assertFalse(mcpToMojangTables.stream().anyMatch(mapping -> mapping.resourcePath()
            .equals("mappings/custom/1.20.5-to-1.21.1-template.yml")));

        var hop1205Mappings = discovery.discoverMappingTables().stream()
            .filter(mapping -> mapping.from().equals("1.20.5") && mapping.to().equals("1.21.1"))
            .toList();
        assertTrue(hop1205Mappings.size() >= 2);
        assertEquals("mappings/custom/1.20.5-to-1.21.1-template.yml",
            hop1205Mappings.get(0).resourcePath());
        assertTrue(hop1205Mappings.get(0).priority() > hop1205Mappings.get(1).priority());

        var hop1165Mappings = discovery.discoverMappingTables().stream()
            .filter(mapping -> mapping.from().equals("1.16.5") && mapping.to().equals("1.17.1"))
            .toList();
        assertTrue(hop1165Mappings.size() >= 2);
        assertEquals("mappings/custom/1.16.5-to-1.17.1-template.tsrg",
            hop1165Mappings.get(0).resourcePath());

        var mcpToMojangRules = discovery.discover(MappingNamespace.MCP, MappingNamespace.MOJANG);
        var customRule = mcpToMojangRules.stream()
            .filter(rule -> rule.id().equals("template-custom-priority"))
            .findFirst()
            .orElseThrow();
        assertEquals(200, customRule.priority());
        assertTrue(mcpToMojangRules.stream().anyMatch(rule -> rule.id()
            .equals("nbt-to-data-components")));

        var yarnToMojangRules = discovery.discover(MappingNamespace.YARN, MappingNamespace.MOJANG);
        assertFalse(yarnToMojangRules.stream().anyMatch(rule -> rule.id()
            .equals("template-custom-priority")));
        assertTrue(yarnToMojangRules.stream().anyMatch(rule -> rule.id()
            .equals("nbt-to-data-components")));
    }
}
