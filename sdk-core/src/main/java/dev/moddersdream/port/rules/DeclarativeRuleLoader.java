package dev.moddersdream.port.rules;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.github.javaparser.ast.body.AnnotationDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.EnumDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.RecordDeclaration;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.SimpleName;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter;
import io.github.classgraph.ClassGraph;
import dev.moddersdream.port.api.MigrationContext;
import dev.moddersdream.port.api.PortingRule;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

public final class DeclarativeRuleLoader {
    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory());
    private static final ObjectMapper JSON = new ObjectMapper();

    public RuleDocument loadResource(ClassLoader loader, String from, String to) throws IOException {
        String resource = "rules/" + from + "-to-" + to + ".yml";
        try (InputStream input = loader.getResourceAsStream(resource)) {
            if (input == null) {
                return null;
            }
            return YAML.readValue(input, RuleDocument.class);
        }
    }

    public RuleDocument load(Path file) throws IOException {
        return YAML.readValue(file.toFile(), RuleDocument.class);
    }

    public List<LoadedRule> loadAll(ClassLoader loader) throws IOException {
        List<LoadedRule> loaded = new ArrayList<>();
        var pathPattern = java.util.regex.Pattern.compile(
            "^rules/(\\d+\\.\\d+(?:\\.\\d+)?)-to-(\\d+\\.\\d+(?:\\.\\d+)?)\\.yml$");
        try (var scan = new ClassGraph().overrideClassLoaders(loader).scan()) {
            for (var resource : scan.getResourcesWithExtension("yml")) {
                var match = pathPattern.matcher(resource.getPath());
                if (!match.matches()) {
                    continue;
                }
                try (InputStream input = resource.open()) {
                    RuleDocument document = YAML.readValue(input, RuleDocument.class);
                    loaded.add(new LoadedRule(match.group(1), match.group(2), document));
                } catch (IOException e) {
                    throw new IOException("Could not load declarative rule " + resource.getPath(), e);
                }
            }
        }
        return List.copyOf(loaded);
    }

    public PortingRule asPortingRule(String ruleId, RuleDocument document) {
        return context -> apply(ruleId, document, context);
    }

    public RuleDocument reversed(RuleDocument source) {
        RuleDocument reversed = new RuleDocument();
        reversed.version.from = source.version.to;
        reversed.version.to = source.version.from;
        reversed.classRenames = reverseUnique(source.classRenames);
        reversed.methodRenames = reverseUnique(source.methodRenames);
        reversed.identifierRenames = reverseUnique(source.identifierRenames);
        reversed.jsonKeyMappings = reverseUnique(source.jsonKeyMappings);
        reversed.resourcePathMappings = reverseUnique(source.resourcePathMappings);
        reversed.packFormatMappings = reverseUnique(source.packFormatMappings);
        for (Replacement replacement : source.textReplacements) {
            if (replacement.from != null && replacement.to != null
                    && replacement.from.contains("/") && replacement.to.contains("/")
                    && !replacement.from.contains(":") && !replacement.to.contains(":")) {
                Replacement inverse = new Replacement();
                inverse.from = replacement.to;
                inverse.to = replacement.from;
                reversed.textReplacements.add(inverse);
            }
        }
        for (AssetMove move : source.assetMoves) {
            AssetMove inverse = new AssetMove();
            inverse.from = move.to;
            inverse.to = move.from;
            inverse.format = "properties-to-json".equals(move.format)
                ? "json-to-properties" : move.format;
            reversed.assetMoves.add(inverse);
        }
        reversed.manualFlags.addAll(source.manualFlags);
        return reversed;
    }

    private void apply(String ruleId, RuleDocument rules, MigrationContext context) throws Exception {
        for (Path file : context.javaFiles()) {
            var unit = context.compilationUnit(file);
            String original = Files.readString(file, StandardCharsets.UTF_8);
            boolean changed = renameTypes(unit, rules.classRenames);
            for (MethodCallExpr call : unit.findAll(MethodCallExpr.class)) {
                changed |= rename(call.getName(), rules.methodRenames);
            }
            for (MethodDeclaration method : unit.findAll(MethodDeclaration.class)) {
                changed |= rename(method.getName(), rules.methodRenames);
            }
            for (MethodReferenceExpr reference : unit.findAll(MethodReferenceExpr.class)) {
                String replacement = rules.methodRenames.get(reference.getIdentifier());
                if (replacement != null && !replacement.equals(reference.getIdentifier())) {
                    reference.setIdentifier(replacement);
                    changed = true;
                }
            }
            for (SimpleName name : unit.findAll(SimpleName.class)) {
                changed |= rename(name, rules.identifierRenames);
            }
            String updated = LexicalPreservingPrinter.print(unit);
            if (changed) {
                context.record(ruleId, file, firstChangedLine(original, updated),
                    "Applied AST-aware declarative source transformations", 0.9);
            }
        }

        for (Replacement replacement : rules.textReplacements) {
            if (replacement.from == null || replacement.from.isEmpty()) {
                continue;
            }
            try (var paths = Files.walk(context.projectRoot())) {
                for (Path file : paths.filter(Files::isRegularFile)
                        .filter(path -> !path.toString().endsWith(".java"))
                        .filter(path -> !context.excluded(path))
                        .toList()) {
                    byte[] bytes = Files.readAllBytes(file);
                    if (containsBinaryData(bytes)) {
                        continue;
                    }
                    String original = context.proposedChanges().getOrDefault(file,
                        new String(bytes, StandardCharsets.UTF_8));
                    String updated = replaceResourceToken(original, replacement);
                    if (!original.equals(updated)) {
                        context.proposedChanges().put(file, updated);
                        context.record(ruleId, file, firstChangedLine(original, updated),
                            "Applied boundary-aware resource replacement", 0.85);
                    }
                }
            }
        }

        if (!rules.jsonKeyMappings.isEmpty() || !rules.resourcePathMappings.isEmpty()
                || !rules.packFormatMappings.isEmpty()) {
            context.remapJsonFiles(rules.jsonKeyMappings, rules.resourcePathMappings,
                rules.packFormatMappings);
        }

        for (ManualFlag flag : rules.manualFlags) {
            for (Path file : context.javaFiles()) {
                String source = LexicalPreservingPrinter.print(context.compilationUnit(file));
                int line = matchingLine(source, flag.contains);
                if (line > 0) {
                    context.flag(file, line, flag.todo, flag.confidence);
                }
            }
        }
        for (AssetMove move : rules.assetMoves) {
            for (Path source : findAssetSources(context, move.from)) {
                Path targetRoot = assetTarget(context, move, source);
                if (!targetRoot.startsWith(context.projectRoot())) {
                    throw new IOException("Asset destination escapes the project: " + move.to);
                }
                if (Files.isDirectory(source)) {
                    try (var paths = Files.walk(source)) {
                        for (Path asset : paths.filter(Files::isRegularFile).toList()) {
                            Path target = targetRoot.resolve(source.relativize(asset)).normalize();
                            moveAsset(ruleId, move, context, asset, target);
                        }
                    }
                } else {
                    moveAsset(ruleId, move, context, source, targetRoot);
                }
            }
        }
    }

    private static void moveAsset(String ruleId, AssetMove move, MigrationContext context,
                                 Path source, Path target) throws IOException {
        if (!target.startsWith(context.projectRoot())) {
            throw new IOException("Asset destination escapes the project: " + target);
        }
        if (Files.exists(target) && !target.equals(source)
                && !context.deletions().contains(target.toAbsolutePath().normalize())) {
            throw new IOException("Asset migration would overwrite an existing file: " + target);
        }
        if (move.format != null && !"properties-to-json".equals(move.format)
                && !"json-to-properties".equals(move.format)) {
            throw new IOException("Unsupported asset migration format: " + move.format);
        }
        byte[] contents = context.proposedChanges().containsKey(source)
            ? context.proposedChanges().get(source).getBytes(StandardCharsets.UTF_8)
            : Files.readAllBytes(source);
        if ("properties-to-json".equals(move.format)) {
            contents = propertiesToJson(contents, source);
        } else if ("json-to-properties".equals(move.format)) {
            contents = jsonToProperties(contents, source);
        }
        if (!target.equals(source)) {
            context.proposedAssets().put(target, contents);
            context.delete(source);
            context.record(ruleId, target, 1, "Move asset from " + source, 0.95);
        }
    }

    private static boolean renameTypes(com.github.javaparser.ast.CompilationUnit unit,
                                       Map<String, String> renames) {
        boolean changed = false;
        for (ClassOrInterfaceType type : unit.findAll(ClassOrInterfaceType.class)) {
            changed |= rename(type.getName(), renames);
        }
        for (ClassOrInterfaceDeclaration type : unit.findAll(ClassOrInterfaceDeclaration.class)) {
            changed |= rename(type.getName(), renames);
        }
        for (EnumDeclaration type : unit.findAll(EnumDeclaration.class)) {
            changed |= rename(type.getName(), renames);
        }
        for (AnnotationDeclaration type : unit.findAll(AnnotationDeclaration.class)) {
            changed |= rename(type.getName(), renames);
        }
        for (RecordDeclaration type : unit.findAll(RecordDeclaration.class)) {
            changed |= rename(type.getName(), renames);
        }
        for (var declaration : unit.getImports()) {
            String qualifiedName = declaration.getNameAsString();
            int separator = qualifiedName.lastIndexOf('.');
            String simpleName = qualifiedName.substring(separator + 1);
            String replacement = renames.get(simpleName);
            if (replacement != null && !replacement.equals(simpleName)) {
                declaration.getName().setIdentifier(replacement);
                changed = true;
            }
        }
        return changed;
    }

    private static boolean rename(SimpleName name, Map<String, String> renames) {
        String replacement = renames.get(name.getIdentifier());
        if (replacement != null && !replacement.equals(name.getIdentifier())) {
            name.setIdentifier(replacement);
            return true;
        }
        return false;
    }

    private static String replaceResourceToken(String source, Replacement replacement) {
        StringBuilder expression = new StringBuilder();
        if (Character.isJavaIdentifierPart(replacement.from.charAt(0))) {
            expression.append("(?<![\\p{L}\\p{N}_$])");
        }
        expression.append(Pattern.quote(replacement.from));
        if (Character.isJavaIdentifierPart(replacement.from.charAt(replacement.from.length() - 1))) {
            expression.append("(?![\\p{L}\\p{N}_$])");
        }
        return Pattern.compile(expression.toString())
            .matcher(source)
            .replaceAll(java.util.regex.Matcher.quoteReplacement(replacement.to));
    }

    private static List<Path> findAssetSources(MigrationContext context, String from) throws IOException {
        if (from.startsWith("**/")) {
            Path suffix = Path.of(from.substring(3));
            try (var paths = Files.walk(context.projectRoot())) {
                return paths.filter(path -> !path.equals(context.projectRoot()))
                    .filter(path -> path.endsWith(suffix))
                    .filter(path -> Files.isDirectory(path) || Files.isRegularFile(path))
                    .filter(path -> !context.excluded(path))
                    .sorted()
                    .toList();
            }
        }
        Path source = context.projectRoot().resolve(from).normalize();
        if (!source.startsWith(context.projectRoot())) {
            throw new IOException("Asset source escapes the project: " + from);
        }
        return Files.exists(source) ? List.of(source) : List.of();
    }

    private static Path assetTarget(MigrationContext context, AssetMove move, Path source)
            throws IOException {
        if (move.from.startsWith("**/") && move.to.startsWith("**/")) {
            Path relative = context.projectRoot().relativize(source);
            Path fromSuffix = Path.of(move.from.substring(3));
            Path toSuffix = Path.of(move.to.substring(3));
            int prefixLength = relative.getNameCount() - fromSuffix.getNameCount();
            if (prefixLength < 0) {
                throw new IOException("Asset path does not match configured suffix: " + source);
            }
            Path target = context.projectRoot();
            for (int i = 0; i < prefixLength; i++) {
                target = target.resolve(relative.getName(i));
            }
            return target.resolve(toSuffix).normalize();
        }
        Path target = context.projectRoot().resolve(move.to).normalize();
        if (!target.startsWith(context.projectRoot())) {
            throw new IOException("Asset destination escapes the project: " + move.to);
        }
        return target;
    }

    private static byte[] propertiesToJson(byte[] contents, Path source) throws IOException {
        Map<String, String> entries = new LinkedHashMap<>();
        String text = new String(contents, StandardCharsets.UTF_8);
        String[] lines = text.split("\\R", -1);
        for (int index = 0; index < lines.length; index++) {
            String line = lines[index].trim();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) {
                continue;
            }
            int separator = line.indexOf('=');
            if (separator <= 0) {
                throw new IOException("Cannot safely convert malformed language entry at "
                    + source + ":" + (index + 1));
            }
            entries.put(line.substring(0, separator).trim(), line.substring(separator + 1).trim());
        }
        return (JSON.writerWithDefaultPrettyPrinter().writeValueAsString(entries) + "\n")
            .getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] jsonToProperties(byte[] contents, Path source) throws IOException {
        var root = JSON.readTree(contents);
        if (root == null || !root.isObject()) {
            throw new IOException("Cannot safely convert non-object language JSON at " + source);
        }
        StringBuilder properties = new StringBuilder();
        var fields = root.fields();
        while (fields.hasNext()) {
            var entry = fields.next();
            if (!entry.getValue().isTextual()) {
                throw new IOException("Cannot safely convert non-string language value at "
                    + source + ": " + entry.getKey());
            }
            properties.append(escapeProperty(entry.getKey())).append('=')
                .append(escapeProperty(entry.getValue().asText())).append('\n');
        }
        return properties.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String escapeProperty(String value) {
        StringBuilder escaped = new StringBuilder(value.length());
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            switch (character) {
                case '\\' -> escaped.append("\\\\");
                case '\t' -> escaped.append("\\t");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '=', ':', '#', '!' -> escaped.append('\\').append(character);
                case ' ' -> {
                    if (index == 0) escaped.append('\\');
                    escaped.append(character);
                }
                default -> escaped.append(character);
            }
        }
        return escaped.toString();
    }

    private static <K, V> Map<V, K> reverseUnique(Map<K, V> source) {
        Map<V, Integer> counts = new HashMap<>();
        source.values().forEach(value -> counts.merge(value, 1, Integer::sum));
        Map<V, K> reversed = new LinkedHashMap<>();
        source.forEach((key, value) -> {
            if (counts.get(value) == 1) {
                reversed.put(value, key);
            }
        });
        return reversed;
    }

    private static int matchingLine(String source, String contains) {
        String[] lines = source.split("\\R", -1);
        for (int i = 0; i < lines.length; i++) {
            if (!lines[i].stripLeading().startsWith("// TODO(ModdersDream):")
                    && !lines[i].stripLeading().startsWith("// TODO [ModdersDream]:")
                    && lines[i].contains(contains)) {
                return i + 1;
            }
        }
        return -1;
    }

    private static boolean containsBinaryData(byte[] bytes) {
        for (byte value : bytes) {
            if (value == 0) {
                return true;
            }
        }
        return false;
    }

    private static int firstChangedLine(String before, String after) {
        String[] oldLines = before.split("\\R", -1);
        String[] newLines = after.split("\\R", -1);
        int limit = Math.min(oldLines.length, newLines.length);
        for (int i = 0; i < limit; i++) {
            if (!oldLines[i].equals(newLines[i])) {
                return i + 1;
            }
        }
        return limit + 1;
    }

    public static final class RuleDocument {
        public Version version = new Version();
        public Map<String, String> classRenames = new LinkedHashMap<>();
        public Map<String, String> methodRenames = new LinkedHashMap<>();
        public Map<String, String> identifierRenames = new LinkedHashMap<>();
        public Map<String, String> jsonKeyMappings = new LinkedHashMap<>();
        public Map<String, String> resourcePathMappings = new LinkedHashMap<>();
        public Map<Integer, Integer> packFormatMappings = new LinkedHashMap<>();
        public List<Replacement> textReplacements = new ArrayList<>();
        public List<AssetMove> assetMoves = new ArrayList<>();
        public List<ManualFlag> manualFlags = new ArrayList<>();
    }

    public static final class Version {
        public String from;
        public String to;
    }

    public static final class Replacement {
        public String from;
        public String to;
    }

    public static final class AssetMove {
        public String from;
        public String to;
        public String format;
    }

    public static final class ManualFlag {
        public String contains;
        public String todo;
        public double confidence = 0.5;
    }

    public record LoadedRule(String from, String to, RuleDocument document) { }
}
