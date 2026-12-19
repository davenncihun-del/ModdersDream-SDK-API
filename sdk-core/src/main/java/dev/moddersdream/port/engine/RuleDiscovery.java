package dev.moddersdream.port.engine;

import dev.moddersdream.port.api.PortRule;
import dev.moddersdream.port.api.PortingRule;
import dev.moddersdream.port.rules.DeclarativeRuleLoader;
import io.github.classgraph.ClassGraph;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

public final class RuleDiscovery {
    private static final Pattern MAPPING_PATH = Pattern.compile(
        "^mappings/(?:.+/)?(\\d+\\.\\d+(?:\\.\\d+)?)-to-(\\d+\\.\\d+(?:\\.\\d+)?)(?:-[^/]+)?\\.(?:ya?ml|tsrg|tiny)$");
    private static final Pattern NAMESPACE_MAPPING_PATH = Pattern.compile(
        "^mappings/(?:.+/)?(\\d+\\.\\d+(?:\\.\\d+)?)-([a-zA-Z]+)-to-([a-zA-Z]+)(?:-[^/]+)?\\.(?:ya?ml|tsrg|tiny)$");
    private static final List<String> MAPPING_EXTENSIONS = List.of("yml", "yaml", "tsrg", "tiny");

    private final ClassLoader classLoader;
    private final DeclarativeRuleLoader yamlLoader = new DeclarativeRuleLoader();

    public RuleDiscovery(ClassLoader classLoader) {
        this.classLoader = classLoader;
    }

    public List<DiscoveredRule> discover() throws IOException {
        List<DiscoveredRule> rules = new ArrayList<>();
        try (var scan = new ClassGraph().enableClassInfo().enableAnnotationInfo()
                .overrideClassLoaders(classLoader).scan()) {
            for (var info : scan.getClassesWithAnnotation(PortRule.class.getName())) {
                Class<?> type;
                try {
                    type = info.loadClass();
                } catch (LinkageError | RuntimeException e) {
                    throw new IOException("Could not load annotated port rule " + info.getName(), e);
                }
                if (!PortingRule.class.isAssignableFrom(type) || type.isInterface()
                        || java.lang.reflect.Modifier.isAbstract(type.getModifiers())) {
                    throw new IOException("@PortRule class must implement PortingRule: " + type.getName());
                }
                PortRule annotation = type.getAnnotation(PortRule.class);
                try {
                    var constructor = type.getDeclaredConstructor();
                    constructor.setAccessible(true);
                    PortingRule rule = (PortingRule) constructor.newInstance();
                    MappingNamespace sourceNs = annotation.sourceNamespace().isBlank()
                        ? null : MappingNamespace.parse(annotation.sourceNamespace()).canonical();
                    MappingNamespace targetNs = annotation.targetNamespace().isBlank()
                        ? null : MappingNamespace.parse(annotation.targetNamespace()).canonical();
                    rules.add(new DiscoveredRule(annotation.from(), annotation.to(),
                        annotation.id().isBlank() ? type.getName() : annotation.id(), rule,
                        annotation.priority(), sourceNs, targetNs));
                } catch (ReflectiveOperationException e) {
                    throw new IOException("Annotated rule needs an accessible no-argument constructor: "
                        + type.getName(), e);
                }
            }
        }
        return rules.stream()
            .sorted(Comparator.comparing(DiscoveredRule::from)
                .thenComparing(DiscoveredRule::to)
                .thenComparing(Comparator.comparingInt(DiscoveredRule::priority).reversed())
                .thenComparing(DiscoveredRule::id))
            .toList();
    }

    public List<DiscoveredRule> discover(MappingNamespace sourceNamespace,
                                         MappingNamespace targetNamespace) throws IOException {
        MappingNamespace normalizedSource = sourceNamespace == null ? null : sourceNamespace.canonical();
        MappingNamespace normalizedTarget = targetNamespace == null ? null : targetNamespace.canonical();
        return discover().stream()
            .filter(rule -> (normalizedSource == null || rule.sourceNamespace() == null
                    || rule.sourceNamespace().canonical() == normalizedSource)
                && (normalizedTarget == null || rule.targetNamespace() == null
                    || rule.targetNamespace().canonical() == normalizedTarget))
            .toList();
    }

    public DiscoveredRule discoverDeclarative(String from, String to) throws IOException {
        var document = yamlLoader.loadResource(classLoader, from, to);
        if (document == null) {
            return null;
        }
        return new DiscoveredRule(from, to, "declarative:" + from + "-to-" + to,
            yamlLoader.asPortingRule("declarative:" + from + "-to-" + to, document));
    }

    public DiscoveredRule discoverDeclarativeForHop(String from, String to) throws IOException {
        var direct = yamlLoader.loadResource(classLoader, from, to);
        if (direct != null) {
            return new DiscoveredRule(from, to, "declarative:" + from + "-to-" + to,
                yamlLoader.asPortingRule("declarative:" + from + "-to-" + to, direct));
        }
        var inverse = yamlLoader.loadResource(classLoader, to, from);
        if (inverse == null) {
            return null;
        }
        var reversed = yamlLoader.reversed(inverse);
        String id = "declarative-reverse:" + from + "-to-" + to;
        return new DiscoveredRule(from, to, id, yamlLoader.asPortingRule(id, reversed));
    }

    public List<DiscoveredRule> discoverDeclarativeRules() throws IOException {
        return yamlLoader.loadAll(classLoader).stream()
            .map(rule -> new DiscoveredRule(rule.from(), rule.to(),
                "declarative:" + rule.from() + "-to-" + rule.to(),
                yamlLoader.asPortingRule("declarative:" + rule.from() + "-to-" + rule.to(),
                    rule.document())))
            .toList();
    }

    public List<DiscoveredMapping> discoverMappingTables() throws IOException {
        List<DiscoveredMapping> mappings = new ArrayList<>();
        try (var scan = new ClassGraph().overrideClassLoaders(classLoader).scan()) {
            for (String extension : MAPPING_EXTENSIONS) {
                for (var resource : scan.getResourcesWithExtension(extension)) {
                    var match = MAPPING_PATH.matcher(resource.getPath());
                    if (!match.matches()) {
                        continue;
                    }
                    try (InputStream input = resource.open()) {
                        String content = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                        int priority = SymbolMappingTable.readPriority(content);
                        mappings.add(new DiscoveredMapping(match.group(1), match.group(2),
                            SymbolMappingTable.load(content, resource.getPath()),
                            priority, resource.getPath()));
                    } catch (IOException e) {
                        throw new IOException("Could not load bundled symbol mapping table "
                            + resource.getPath(), e);
                    }
                }
            }
        }
        return mappings.stream()
            .sorted(Comparator.comparing(DiscoveredMapping::from)
                .thenComparing(DiscoveredMapping::to)
                .thenComparing(Comparator.comparingInt(DiscoveredMapping::priority).reversed())
                .thenComparing(DiscoveredMapping::resourcePath))
            .toList();
    }

    public List<DiscoveredMapping> discoverMappingTables(MappingNamespace sourceNamespace,
                                                       MappingNamespace targetNamespace)
            throws IOException {
        MappingNamespace normalizedSource = sourceNamespace == null ? null : sourceNamespace.canonical();
        MappingNamespace normalizedTarget = targetNamespace == null ? null : targetNamespace.canonical();
        return discoverMappingTables().stream()
            .filter(mapping -> matchesNamespaces(mapping.table(), normalizedSource, normalizedTarget))
            .toList();
    }

    public List<DiscoveredMapping> discoverNamespaceMappingTables(String version) throws IOException {
        List<DiscoveredMapping> mappings = new ArrayList<>();
        try (var scan = new ClassGraph().overrideClassLoaders(classLoader).scan()) {
            for (String extension : MAPPING_EXTENSIONS) {
                for (var resource : scan.getResourcesWithExtension(extension)) {
                    var match = NAMESPACE_MAPPING_PATH.matcher(resource.getPath());
                    if (!match.matches() || !match.group(1).equals(version)) {
                        continue;
                    }
                    try (InputStream input = resource.open()) {
                        String content = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                        int priority = SymbolMappingTable.readPriority(content);
                        mappings.add(new DiscoveredMapping(version, version,
                            SymbolMappingTable.load(content, resource.getPath()),
                            priority, resource.getPath()));
                    } catch (IOException e) {
                        throw new IOException("Could not load namespace symbol mapping table "
                            + resource.getPath(), e);
                    }
                }
            }
        }
        return mappings.stream()
            .sorted(Comparator.comparingInt(DiscoveredMapping::priority).reversed()
                .thenComparing(DiscoveredMapping::resourcePath))
            .toList();
    }

    private static boolean matchesNamespaces(SymbolMappingTable table,
                                             MappingNamespace source,
                                             MappingNamespace target) {
        MappingNamespace tableSource = table.sourceNamespace().canonical();
        MappingNamespace tableTarget = table.targetNamespace().canonical();
        boolean forward = (source == null || tableSource == source)
            && (target == null || tableTarget == target);
        boolean reverse = (source == null || tableTarget == source)
            && (target == null || tableSource == target);
        return forward || reverse;
    }

    public record DiscoveredRule(String from, String to, String id, PortingRule rule,
                                 int priority, MappingNamespace sourceNamespace,
                                 MappingNamespace targetNamespace) {
        public DiscoveredRule(String from, String to, String id, PortingRule rule) {
            this(from, to, id, rule, 100, null, null);
        }
    }

    public record DiscoveredMapping(String from, String to, SymbolMappingTable table,
                                    int priority, String resourcePath) {
        public DiscoveredMapping(String from, String to, SymbolMappingTable table) {
            this(from, to, table, 100, "");
        }
    }
}
