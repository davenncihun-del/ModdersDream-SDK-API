package dev.moddersdream.port.rules;

import dev.moddersdream.port.engine.DefaultMigrationContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;

class DeclarativeRuleLoaderTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void renamesAstIdentifiersWithoutChangingComments() throws Exception {
        Path sourceFile = temporaryDirectory.resolve("Example.java");
        Files.writeString(sourceFile, "// Random is mentioned in this license comment\n"
            + "class Example { Random value; void getTag() {} }\n");
        var context = new DefaultMigrationContext(temporaryDirectory, "1.20.4", "1.20.5", true);
        var rules = new DeclarativeRuleLoader.RuleDocument();
        rules.classRenames = Map.of("Random", "RandomSource");
        rules.methodRenames = Map.of("getTag", "getData");

        new DeclarativeRuleLoader().asPortingRule("test", rules).apply(context);
        assertTrue(context.compilationUnit(sourceFile).findAll(
            com.github.javaparser.ast.type.ClassOrInterfaceType.class).stream()
            .anyMatch(type -> type.getNameAsString().equals("RandomSource")));
        context.collectAstChanges();
        String result = context.proposedChanges().get(sourceFile);

        assertTrue(result.contains("// Random is mentioned in this license comment"));
        assertTrue(result.contains("RandomSource value"), result);
        assertTrue(result.contains("void getData()"), result);
    }

    @Test
    void resourceReplacementsDoNotTouchJavaCommentsOrStringLiterals() throws Exception {
        Path sourceFile = temporaryDirectory.resolve("Example.java");
        Files.writeString(sourceFile,
            "class Example { String path = \"textures/blocks/stone.png\"; "
                + "// textures/blocks/ is a legacy path\n}\n");
        Path resourceFile = temporaryDirectory.resolve("pack.mcmeta");
        Files.writeString(resourceFile,
            "{\"texture\":\"textures/blocks/stone.png\",\"block\":\"minecraft:stone:0\"}\n");
        var context = new DefaultMigrationContext(temporaryDirectory, "1.12.2", "1.13.2", true);
        var rules = new DeclarativeRuleLoader.RuleDocument();
        rules.textReplacements.add(replacement("textures/blocks/", "textures/block/"));
        rules.textReplacements.add(replacement("minecraft:stone:0", "minecraft:stone"));

        new DeclarativeRuleLoader().asPortingRule("test", rules).apply(context);

        String unchangedJava = Files.readString(sourceFile);
        assertTrue(unchangedJava.contains("\"textures/blocks/stone.png\""));
        assertTrue(unchangedJava.contains("// textures/blocks/"));
        assertTrue(context.proposedChanges().get(resourceFile)
            .contains("\"textures/block/stone.png\""));
        assertTrue(context.proposedChanges().get(resourceFile)
            .contains("\"block\":\"minecraft:stone\""));
    }

    private static DeclarativeRuleLoader.Replacement replacement(String from, String to) {
        var replacement = new DeclarativeRuleLoader.Replacement();
        replacement.from = from;
        replacement.to = to;
        return replacement;
    }
}
