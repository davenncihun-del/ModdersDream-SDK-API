package dev.moddersdream.port.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import dev.moddersdream.port.engine.MappingNamespace;
import dev.moddersdream.port.engine.MigrationEngine;
import picocli.CommandLine;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.Callable;

@CommandLine.Command(
    name = "mc-port",
    mixinStandardHelpOptions = true,
    description = "Safely migrate a Minecraft mod between supported version eras"
)
public final class PortCli implements Callable<Integer> {
    @CommandLine.Option(names = "--from", description = "Source Minecraft version")
    private String from;

    @CommandLine.Option(names = "--to", description = "Target Minecraft version")
    private String to;

    @CommandLine.Option(names = "--project",
        description = "Mod project directory (default: current directory)")
    private Path project;

    @CommandLine.Option(names = "--output", description = "Generated files directory (default: <project>/ported-output)")
    private Path output;

    @CommandLine.Option(names = "--dry-run",
        description = "Do not modify project sources; write changes and patches to output (default)")
    private Boolean dryRun;

    @CommandLine.Option(names = "--apply",
        description = "Apply generated changes to project files after generating the report")
    private boolean apply;

    @CommandLine.Option(names = "--from-namespace",
        description = "Source mapping namespace (for example MCP, SRG, YARN, MOJANG)")
    private String fromNamespace;

    @CommandLine.Option(names = "--to-namespace",
        description = "Target mapping namespace (for example YARN, MOJANG, MCP)")
    private String toNamespace;

    @Override
    public Integer call() throws Exception {
        Map<?, ?> config;
        Path configProject = project == null ? Path.of(".") : project;
        Path preliminaryRoot = configProject.toAbsolutePath().normalize();
        config = readConfig(preliminaryRoot.resolve("porting.yml"));
        if (project == null) {
            String configuredProject = stringValue(config, "project");
            project = configuredProject == null ? Path.of(".") : Path.of(configuredProject);
        }
        Path root = project.toAbsolutePath().normalize();
        if (!Files.isDirectory(root)) {
            throw new IllegalArgumentException("Project directory does not exist: " + root);
        }
        if (!root.equals(preliminaryRoot)) {
            config = readConfig(root.resolve("porting.yml"));
        }
        if (from == null) from = stringValue(config, "from");
        if (to == null) to = stringValue(config, "to");
        if (from == null || to == null) {
            throw new IllegalArgumentException("Provide --from and --to or configure both in porting.yml");
        }
        if (fromNamespace == null) fromNamespace = stringValue(config, "fromNamespace");
        if (toNamespace == null) toNamespace = stringValue(config, "toNamespace");
        MappingNamespace parsedFromNamespace = fromNamespace == null || fromNamespace.isBlank()
            ? null : MappingNamespace.parse(fromNamespace);
        MappingNamespace parsedToNamespace = toNamespace == null || toNamespace.isBlank()
            ? null : MappingNamespace.parse(toNamespace);
        if (output == null) {
            String configuredOutput = stringValue(config, "output");
            output = configuredOutput == null ? root.resolve("ported-output") : root.resolve(configuredOutput);
        } else if (!output.isAbsolute()) {
            output = root.resolve(output);
        }
        if (Boolean.TRUE.equals(dryRun) && apply) {
            throw new IllegalArgumentException("Cannot combine --dry-run and --apply");
        }

        MigrationEngine.MigrationResult result = new MigrationEngine(
            Thread.currentThread().getContextClassLoader())
            .migrate(root, from, to, apply, output.toAbsolutePath().normalize(),
                parsedFromNamespace, parsedToNamespace);

        if (result.route().isEmpty()) {
            System.out.println("Migration route: " + from);
        } else {
            System.out.println("Migration route: " + from + " -> " + String.join(" -> ",
                result.route().stream().map(hop -> hop.to()).toList()));
        }
        System.out.println("Changed files: " + result.changedFiles()
            + "; manual review items: " + result.manualTasks());
        System.out.println("Reports and output: " + result.outputDirectory());
        if (apply) {
            System.out.println("Changes were applied to the project. Review generated patches before committing.");
        } else {
            System.out.println("Dry run: project sources were not modified.");
        }
        for (String missing : result.missingRuleHops()) {
            System.err.println("Warning: no declarative rule resource was found for hop " + missing);
        }
        return 0;
    }

    private static Map<?, ?> readConfig(Path file) throws Exception {
        if (!Files.isRegularFile(file)) {
            return Map.of();
        }
        String content = Files.readString(file);
        if (content.lines().map(String::trim).allMatch(line -> line.isEmpty() || line.startsWith("#"))) {
            return Map.of();
        }
        Map<?, ?> parsed = new ObjectMapper(new YAMLFactory()).readValue(content, Map.class);
        return parsed == null ? Map.of() : parsed;
    }

    private static String stringValue(Map<?, ?> values, String key) {
        Object value = values.get(key);
        return value == null ? null : value.toString();
    }

    public static void main(String[] args) {
        int exitCode = new CommandLine(new PortCli()).execute(args);
        System.exit(exitCode);
    }
}
