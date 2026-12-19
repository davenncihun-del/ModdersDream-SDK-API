package dev.moddersdream.port.engine;

import dev.moddersdream.port.api.PortingRule;
import dev.moddersdream.port.report.MigrationReportWriter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
        {"1.21.1", "1.21.4"},
        {"1.21.4", "1.21.5"},
        {"1.20.4", "1.21"},
        {"1.18.2", "1.19.4"}
    };

    private final RuleDiscovery discovery;
    private final MigrationReportWriter reportWriter = new MigrationReportWriter();
    private final ModMetadataMigrator metadataMigrator = new ModMetadataMigrator();

    public MigrationEngine(ClassLoader classLoader) {
        discovery = new RuleDiscovery(classLoader);
    }

    public MigrationResult migrate(Path project, String from, String to, boolean apply,
                                   Path outputDirectory) throws Exception {
        return migrate(project, from, to, apply, outputDirectory, null, null);
    }

    public MigrationResult migrate(Path project, String from, String to, boolean apply,
                                   Path outputDirectory, MappingNamespace fromNamespace,
                                   MappingNamespace toNamespace) throws Exception {
        List<RuleDiscovery.DiscoveredRule> allAnnotated = discovery.discover();
        List<RuleDiscovery.DiscoveredRule> annotated = (fromNamespace == null && toNamespace == null)
            ? allAnnotated
            : discovery.discover(fromNamespace, toNamespace);
        List<RuleDiscovery.DiscoveredRule> declarative = discovery.discoverDeclarativeRules();
        List<RuleDiscovery.DiscoveredMapping> mappings = discovery.discoverMappingTables();
        MigrationGraph graph = new MigrationGraph();
        for (String[] hop : BUILTIN_HOPS) {
            graph.addHop(hop[0], hop[1]);
        }
        for (var rule : allAnnotated) {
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
        List<MigrationGraph.StateHop> executedNamespaceHops = new ArrayList<>();
        MappingNamespace currentNamespace = fromNamespace == null ? null : fromNamespace.canonical();

        if (from.equals(to) && fromNamespace != null && toNamespace != null
                && fromNamespace.canonical() != toNamespace.canonical()) {
            if (applyNamespaceRoute(context, from, fromNamespace, toNamespace, executedNamespaceHops)) {
                currentNamespace = toNamespace.canonical();
            }
        } else if (!route.isEmpty() && currentNamespace != null) {
            MappingNamespace expectedStartNamespace = firstHopSourceNamespace(route.get(0), mappings);
            if (expectedStartNamespace != null && currentNamespace != expectedStartNamespace) {
                if (applyNamespaceRoute(context, from, currentNamespace, expectedStartNamespace,
                        executedNamespaceHops)) {
                    currentNamespace = expectedStartNamespace;
                }
            } else if (expectedStartNamespace == null
                    && (currentNamespace == MappingNamespace.SRG
                        || currentNamespace == MappingNamespace.OBFUSCATED)) {
                if (applyNamespaceRoute(context, from, currentNamespace, MappingNamespace.MCP,
                        executedNamespaceHops)) {
                    currentNamespace = MappingNamespace.MCP;
                }
            }
        }

        for (MigrationGraph.Hop hop : route) {
            for (RuleDiscovery.DiscoveredMapping mapping : mappings) {
                if (mapping.from().equals(hop.from()) && mapping.to().equals(hop.to())) {
                    context.applySymbolMappings(mapping.table(),
                        mapping.table().sourceNamespace(), mapping.table().targetNamespace(),
                        mapping.priority());
                    currentNamespace = mapping.table().targetNamespace().canonical();
                } else if (mapping.from().equals(hop.to()) && mapping.to().equals(hop.from())) {
                    context.applySymbolMappings(mapping.table(),
                        mapping.table().targetNamespace(), mapping.table().sourceNamespace(),
                        mapping.priority());
                    currentNamespace = mapping.table().sourceNamespace().canonical();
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

        if (!from.equals(to) && toNamespace != null) {
            MappingNamespace targetNamespace = toNamespace.canonical();
            if (currentNamespace != null && currentNamespace != targetNamespace) {
                if (applyNamespaceRoute(context, to, currentNamespace, targetNamespace,
                        executedNamespaceHops)) {
                    currentNamespace = targetNamespace;
                    context.collectAstChanges();
                    context.refreshJavaSources();
                }
            }
        }
        context.setNamespaceHops(executedNamespaceHops);
        metadataMigrator.migrate(context);

        reportWriter.write(context, output);

        if (apply) {
            applyChangesSafely(root, context);
        }
        return new MigrationResult(route, context.proposedChanges().size()
            + context.proposedAssets().size() + context.deletions().size(),
            context.todos().size(), List.copyOf(missingRuleHops), output);
    }

    private boolean applyNamespaceRoute(DefaultMigrationContext context, String version,
                                        MappingNamespace fromNs, MappingNamespace toNs,
                                        List<MigrationGraph.StateHop> executedHops) throws IOException {
        MappingNamespace normalizedFrom = fromNs.canonical();
        MappingNamespace normalizedTo = toNs.canonical();
        if (normalizedFrom == normalizedTo) {
            return false;
        }
        List<RuleDiscovery.DiscoveredMapping> tables = discovery.discoverNamespaceMappingTables(version);
        if (tables.isEmpty()) {
            return false;
        }
        MigrationGraph nsGraph = new MigrationGraph();
        for (RuleDiscovery.DiscoveredMapping mapping : tables) {
            nsGraph.addHop(
                new MigrationGraph.State(version, mapping.table().sourceNamespace()),
                new MigrationGraph.State(version, mapping.table().targetNamespace()));
        }
        List<MigrationGraph.StateHop> path;
        try {
            path = nsGraph.findPath(
                new MigrationGraph.State(version, normalizedFrom),
                new MigrationGraph.State(version, normalizedTo));
        } catch (IllegalArgumentException ignored) {
            return false;
        }
        for (MigrationGraph.StateHop hop : path) {
            MappingNamespace stepFrom = hop.from().namespace().canonical();
            MappingNamespace stepTo = hop.to().namespace().canonical();
            for (RuleDiscovery.DiscoveredMapping mapping : tables) {
                MappingNamespace tableSource = mapping.table().sourceNamespace().canonical();
                MappingNamespace tableTarget = mapping.table().targetNamespace().canonical();
                if ((tableSource == stepFrom && tableTarget == stepTo)
                        || (tableTarget == stepFrom && tableSource == stepTo)) {
                    context.applySymbolMappings(mapping.table(), stepFrom, stepTo, mapping.priority());
                }
            }
            executedHops.add(hop);
        }
        return !path.isEmpty();
    }

    private static MappingNamespace firstHopSourceNamespace(
            MigrationGraph.Hop firstHop, List<RuleDiscovery.DiscoveredMapping> mappings) {
        for (RuleDiscovery.DiscoveredMapping mapping : mappings) {
            if (mapping.from().equals(firstHop.from()) && mapping.to().equals(firstHop.to())) {
                return mapping.table().sourceNamespace().canonical();
            }
            if (mapping.from().equals(firstHop.to()) && mapping.to().equals(firstHop.from())) {
                return mapping.table().targetNamespace().canonical();
            }
        }
        return null;
    }

    private static void applyChangesSafely(Path root, DefaultMigrationContext context) throws IOException {
        Map<Path, byte[]> writes = new LinkedHashMap<>();
        for (var change : context.proposedChanges().entrySet()) {
            Path target = validateWithinProject(root, change.getKey());
            writes.put(target, change.getValue().getBytes(StandardCharsets.UTF_8));
        }
        for (var asset : context.proposedAssets().entrySet()) {
            Path target = validateWithinProject(root, asset.getKey());
            writes.put(target, asset.getValue());
        }
        Set<Path> effectiveDeletions = new LinkedHashSet<>();
        for (Path deleted : context.deletions()) {
            Path target = validateWithinProject(root, deleted);
            if (!writes.containsKey(target)) {
                effectiveDeletions.add(target);
            }
        }

        Map<Path, byte[]> backups = new LinkedHashMap<>();
        for (Path target : writes.keySet()) {
            backups.put(target, Files.exists(target, LinkOption.NOFOLLOW_LINKS)
                ? Files.readAllBytes(target) : null);
        }
        for (Path target : effectiveDeletions) {
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                backups.putIfAbsent(target, Files.readAllBytes(target));
            }
        }

        try {
            for (var entry : writes.entrySet()) {
                Files.createDirectories(entry.getKey().getParent());
                Files.write(entry.getKey(), entry.getValue());
            }
            for (Path target : effectiveDeletions) {
                Files.deleteIfExists(target);
            }
        } catch (IOException | RuntimeException e) {
            rollback(backups);
            throw e;
        }
    }

    private static void rollback(Map<Path, byte[]> backups) {
        for (var entry : backups.entrySet()) {
            try {
                if (entry.getValue() == null) {
                    Files.deleteIfExists(entry.getKey());
                } else {
                    if (entry.getKey().getParent() != null) {
                        Files.createDirectories(entry.getKey().getParent());
                    }
                    Files.write(entry.getKey(), entry.getValue());
                }
            } catch (IOException ignored) {
                // Best-effort rollback of earlier writes
            }
        }
    }

    private static Path validateWithinProject(Path root, Path target) throws IOException {
        Path normalized = target.toAbsolutePath().normalize();
        if (!normalized.startsWith(root)) {
            throw new IOException("Target path escapes project root: " + target);
        }
        if (Files.isSymbolicLink(normalized)) {
            throw new IOException("Refusing to write or delete symbolic link: " + target);
        }
        Path probe = normalized;
        while (probe != null && !probe.equals(root)) {
            if (Files.exists(probe, LinkOption.NOFOLLOW_LINKS)) {
                if (Files.isSymbolicLink(probe)) {
                    throw new IOException("Refusing to traverse symbolic link: " + probe);
                }
                if (!probe.toRealPath().startsWith(root)) {
                    throw new IOException("Target path escapes project root: " + target);
                }
                break;
            }
            probe = probe.getParent();
        }
        return normalized;
    }

    public record MigrationResult(List<MigrationGraph.Hop> route, int changedFiles,
                                  int manualTasks, List<String> missingRuleHops,
                                  Path outputDirectory) { }
}
