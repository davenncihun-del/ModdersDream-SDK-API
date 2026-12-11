package dev.moddersdream.port.cli;

import dev.moddersdream.port.engine.DefaultMigrationContext;
import dev.moddersdream.port.engine.RuleDiscovery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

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
}
