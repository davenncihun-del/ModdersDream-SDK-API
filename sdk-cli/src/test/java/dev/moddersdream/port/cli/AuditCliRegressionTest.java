package dev.moddersdream.port.cli;

import dev.moddersdream.port.engine.DefaultMigrationContext;
import dev.moddersdream.port.template.NbtToDataComponentRule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuditCliRegressionTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void rejectsConflictingDryRunAndApplyFlagsWithoutModifyingProject() throws Exception {
        Path project = temporaryDirectory.resolve("project");
        Path javaFile = project.resolve("src/main/java/example/Example.java");
        Files.createDirectories(javaFile.getParent());
        String original = "package example; class Example {}\n";
        Files.writeString(javaFile, original);
        Path output = temporaryDirectory.resolve("output");

        int exitCode = new CommandLine(new PortCli()).execute(
            "--from", "1.20.4",
            "--to", "1.20.5",
            "--dry-run",
            "--apply",
            "--project", project.toString(),
            "--output", output.toString());

        assertNotEquals(0, exitCode);
        assertEquals(original, Files.readString(javaFile));
    }

    @Test
    void supportsSameVersionNamespaceTranslation() throws Exception {
        Path project = temporaryDirectory.resolve("srg-same");
        Path javaFile = project.resolve("src/main/java/example/SrgSameVersion.java");
        Files.createDirectories(javaFile.getParent());
        Files.writeString(javaFile, """
            package example;

            import net.minecraft.init.Blocks;
            import net.minecraft.util.math.BlockPos;

            public class SrgSameVersion {
                public int readX(BlockPos pos) {
                    Object wool = Blocks.field_150325_L;
                    return pos.func_177958_n();
                }
            }
            """);
        Path output = temporaryDirectory.resolve("srg-same-out");

        int exitCode = new CommandLine(new PortCli()).execute(
            "--from", "1.12.2",
            "--to", "1.12.2",
            "--from-namespace", "SRG",
            "--to-namespace", "MCP",
            "--project", project.toString(),
            "--output", output.toString());

        assertEquals(0, exitCode);
        String ported = Files.readString(output.resolve("src/main/java/example/SrgSameVersion.java"));
        assertTrue(ported.contains("Blocks.WOOL"), ported);
        assertTrue(ported.contains("pos.getX()"), ported);
    }

    @Test
    void nbtRuleAvoidsNonItemStackFalsePositivesAndDetectsChainedHandItems() throws Exception {
        Path sourceFile = temporaryDirectory.resolve("NbtScope.java");
        Files.writeString(sourceFile, """
            import java.util.Deque;

            class NbtScope {
                void nonStack(Deque<String> stack) {
                    stack.hasTag();
                }

                void playerHand(Player player) {
                    player.getMainHandItem().getTag();
                }
            }
            """);

        var context = new DefaultMigrationContext(temporaryDirectory, "1.20.4", "1.20.5", true);
        new NbtToDataComponentRule().apply(context);

        assertEquals(1, context.todos().size());
        assertTrue(context.todos().get(0).summary().contains("tag reads"));
        String updated = context.proposedChanges().get(sourceFile);
        assertFalse(updated.contains("check CUSTOM_DATA presence"), updated);
        assertTrue(updated.contains("player.getMainHandItem().getTag()"), updated);
    }

    @Test
    void handlesEmptyOrCommentOnlyPortingYmlWithoutCrashing() throws Exception {
        Path project = temporaryDirectory.resolve("empty-yml-project");
        Path javaFile = project.resolve("src/main/java/example/EmptyCfg.java");
        Files.createDirectories(javaFile.getParent());
        Files.writeString(javaFile, "package example; class EmptyCfg {}\n");
        Files.writeString(project.resolve("porting.yml"), "# comment-only config\n\n");
        Path output = temporaryDirectory.resolve("empty-yml-out");

        int exitCode = new CommandLine(new PortCli()).execute(
            "--from", "1.20.4",
            "--to", "1.20.5",
            "--project", project.toString(),
            "--output", output.toString());

        assertEquals(0, exitCode);
        assertTrue(Files.exists(output.resolve("migration-report.json")));
    }
}
