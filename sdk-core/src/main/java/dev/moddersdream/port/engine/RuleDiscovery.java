package dev.moddersdream.port.engine;

import dev.moddersdream.port.api.PortRule;
import dev.moddersdream.port.api.PortingRule;
import dev.moddersdream.port.rules.DeclarativeRuleLoader;
import io.github.classgraph.ClassGraph;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class RuleDiscovery {
    private static final java.util.regex.Pattern MAPPING_PATH = java.util.regex.Pattern.compile(
        "^mappings/(\\d+\\.\\d+(?:\\.\\d+)?)-to-(\\d+\\.\\d+(?:\\.\\d+)?)\\.yml$");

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
                    rules.add(new DiscoveredRule(annotation.from(), annotation.to(),
                        annotation.id().isBlank() ? type.getName() : annotation.id(), rule));
                } catch (ReflectiveOperationException e) {
                    throw new IOException("Annotated rule needs an accessible no-argument constructor: "
                        + type.getName(), e);
                }
            }
        }
        return rules.stream().sorted(Comparator.comparing(DiscoveredRule::from)
            .thenComparing(DiscoveredRule::to).thenComparing(DiscoveredRule::id)).toList();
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
            for (var resource : scan.getResourcesWithExtension("yml")) {
                var match = MAPPING_PATH.matcher(resource.getPath());
                if (!match.matches()) {
                    continue;
                }
                try (InputStream input = resource.open()) {
                    mappings.add(new DiscoveredMapping(match.group(1), match.group(2),
                        SymbolMappingTable.load(input, resource.getPath())));
                } catch (IOException e) {
                    throw new IOException("Could not load bundled symbol mapping table "
                        + resource.getPath(), e);
                }
            }
        }
        return mappings.stream().sorted(Comparator.comparing(DiscoveredMapping::from)
            .thenComparing(DiscoveredMapping::to)).toList();
    }

    public record DiscoveredRule(String from, String to, String id, PortingRule rule) { }

    public record DiscoveredMapping(String from, String to, SymbolMappingTable table) { }
}
