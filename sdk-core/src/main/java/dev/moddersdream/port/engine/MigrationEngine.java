package dev.moddersdream.port.engine;

import dev.moddersdream.port.api.PortingRule;
import dev.moddersdream.port.report.MigrationReportWriter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class MigrationEngine {
    private static final String[][] BUILTIN_HOPS = {
        {"1.12.2", "1.13.2"},
        {"1.13.2", "1.16.5"},
        {"1.16.5", "1.17.1"},
        {"1.17.1", "1.18.2"},
        {"1.18.2", "1.19.2"},
        {"1.19.2", "1.19.4"},
        {"1.19.4", "1.20.4"},
        {"1.20.4", "1.20.5"},
        {"1.20.5", "1.21"},
        {"1.21", "1.21.1"},
        {"1.20.4", "1.21"},
        {"1.18.2", "1.19.4"}
    };

    private final RuleDiscovery discovery;
    private final MigrationReportWriter reportWriter = new MigrationReportWriter();

    public MigrationEngine(ClassLoader classLoader) {
        discovery = new RuleDiscovery(classLoader);
    }

    public MigrationResult migrate(Path project, String from, String to, boolean apply,
                                   Path outputDirectory) throws Exception {
        List<RuleDiscovery.DiscoveredRule> annotated = discovery.discover();
        List<RuleDiscovery.DiscoveredRule> declarative = discovery.discoverDeclarativeRules();
        List<RuleDiscovery.DiscoveredMapping> mappings = discovery.discoverMappingTables();
        MigrationGraph graph = new MigrationGraph();
        for (String[] hop : BUILTIN_HOPS) {
            graph.addHop(hop[0], hop[1]);
        }
        for (var rule : annotated) {
            graph.addHop(rule.from(), rule.to());
        }
        for (var rule : declarative) {
            graph.addHop(rule.from(), rule.to());
        }
        List<MigrationGraph.Hop> route = graph.findPath(from, to);
        Path root = project.toRealPath();
        Path output = outputDirectory.toAbsolutePath().normalize();
        if (output.equals(root) || root.startsWith(output)) {
            throw new IllegalArgumentException("Output directory must not be the project root or its parent: " + output);
        }
        DefaultMigrationContext context = new DefaultMigrationContext(root, from, to, !apply, output);
        context.setVersionHops(route);
        List<String> missingRuleHops = new ArrayList<>();

        for (MigrationGraph.Hop hop : route) {
            for (RuleDiscovery.DiscoveredMapping mapping : mappings) {
                if (mapping.from().equals(hop.from()) && mapping.to().equals(hop.to())) {
                    context.applySymbolMappings(mapping.table(),
                        mapping.table().sourceNamespace(), mapping.table().targetNamespace());
                    break;
                }
                if (mapping.from().equals(hop.to()) && mapping.to().equals(hop.from())) {
                    context.applySymbolMappings(mapping.table(),
                        mapping.table().targetNamespace(), mapping.table().sourceNamespace());
                    break;
                }
            }
            List<PortingRule> rules = new ArrayList<>();
            var declarativeRule = discovery.discoverDeclarativeForHop(hop.from(), hop.to());
            if (declarativeRule != null) {
                rules.add(declarativeRule.rule());
            } else {
                missingRuleHops.add(hop.from() + " -> " + hop.to());
            }
            annotated.stream()
                .filter(rule -> rule.from().equals(hop.from()) && rule.to().equals(hop.to()))
                .forEach(rule -> rules.add(rule.rule()));
            for (PortingRule rule : rules) {
                rule.apply(context);
            }
            context.collectAstChanges();
            context.refreshJavaSources();
        }

        reportWriter.write(context, output);

        for (var change : context.proposedChanges().entrySet()) {
            if (!change.getKey().startsWith(context.projectRoot())) {
                continue;
            }
            if (apply) {
                Files.createDirectories(change.getKey().getParent());
                Files.writeString(change.getKey(), change.getValue(), StandardCharsets.UTF_8);
            }
        }
        for (var asset : context.proposedAssets().entrySet()) {
            if (apply) {
                Files.createDirectories(asset.getKey().getParent());
                Files.write(asset.getKey(), asset.getValue());
            }
        }
        for (Path deleted : context.deletions()) {
            if (apply) {
                Files.deleteIfExists(deleted);
            }
        }
        return new MigrationResult(route, context.proposedChanges().size()
            + context.proposedAssets().size() + context.deletions().size(),
            context.todos().size(), List.copyOf(missingRuleHops), output);
    }

    public record MigrationResult(List<MigrationGraph.Hop> route, int changedFiles,
                                  int manualTasks, List<String> missingRuleHops,
                                  Path outputDirectory) { }
}
