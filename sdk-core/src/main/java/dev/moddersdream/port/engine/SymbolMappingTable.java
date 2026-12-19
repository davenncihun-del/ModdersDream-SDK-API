package dev.moddersdream.port.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

public final class SymbolMappingTable {
    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory());

    private final MappingNamespace sourceNamespace;
    private final MappingNamespace targetNamespace;
    private final Map<String, String> classes;
    private final Map<MethodSymbol, MethodSymbol> methods;
    private final Map<FieldSymbol, FieldSymbol> fields;
    private final Map<String, String> packages;

    private SymbolMappingTable(Builder builder) {
        sourceNamespace = builder.sourceNamespace;
        targetNamespace = builder.targetNamespace;
        classes = Map.copyOf(builder.classes);
        methods = Map.copyOf(builder.methods);
        fields = Map.copyOf(builder.fields);
        packages = Map.copyOf(builder.packages);
    }

    public static Builder builder(MappingNamespace sourceNamespace,
                                  MappingNamespace targetNamespace) {
        return new Builder(sourceNamespace, targetNamespace);
    }

    public MappingNamespace sourceNamespace() {
        return sourceNamespace;
    }

    public MappingNamespace targetNamespace() {
        return targetNamespace;
    }

    public Optional<String> mapClass(String name, MappingNamespace from, MappingNamespace to) {
        Direction direction = direction(from, to);
        if (direction == null) {
            return Optional.empty();
        }
        String normalized = normalizeClass(name);
        String mapped = direction.forward ? classes.get(normalized) : reverse(classes, normalized);
        if (mapped == null) {
            mapped = mapPackagePrefix(normalized, direction.forward);
        }
        return Optional.ofNullable(mapped).map(value -> preserveSeparator(value, name));
    }

    public Optional<String> mapSimpleClassName(String name,
                                               MappingNamespace from, MappingNamespace to) {
        Direction direction = direction(from, to);
        if (direction == null) {
            return Optional.empty();
        }
        String result = null;
        for (Map.Entry<String, String> entry : classes.entrySet()) {
            String source = direction.forward ? entry.getKey() : entry.getValue();
            String target = direction.forward ? entry.getValue() : entry.getKey();
            if (simpleName(source).equals(name)) {
                String mappedName = simpleName(target);
                if (result != null && !result.equals(mappedName)) {
                    return Optional.empty();
                }
                result = mappedName;
            }
        }
        return Optional.ofNullable(result);
    }

    public Optional<String> mapPackage(String name, MappingNamespace from, MappingNamespace to) {
        Direction direction = direction(from, to);
        if (direction == null) {
            return Optional.empty();
        }
        String normalized = normalizePackage(name);
        String mapped = mapPackagePrefix(normalized, direction.forward);
        return Optional.ofNullable(mapped).map(value -> preserveSeparator(value, name));
    }

    public Optional<MethodSymbol> mapMethod(MethodSymbol symbol,
                                            MappingNamespace from, MappingNamespace to) {
        Direction direction = direction(from, to);
        if (direction == null) {
            return Optional.empty();
        }
        MethodSymbol normalized = normalize(symbol);
        MethodSymbol mapped = direction.forward ? methods.get(normalized) : reverse(methods, normalized);
        return Optional.ofNullable(mapped);
    }

    public Optional<MethodSymbol> mapMethodByOwnerAndName(String owner, String name,
                                                          String descriptor,
                                                          MappingNamespace from,
                                                          MappingNamespace to) {
        Direction direction = direction(from, to);
        if (direction == null) {
            return Optional.empty();
        }
        String normalizedOwner = normalizeClass(owner);
        Optional<MethodSymbol> exact = findMethodByOwnerAndName(
            normalizedOwner, name, descriptor, direction.forward, false);
        if (exact.isPresent() || normalizedOwner.contains("/")) {
            return exact;
        }
        return findMethodByOwnerAndName(normalizedOwner, name, descriptor, direction.forward, true);
    }

    private Optional<MethodSymbol> findMethodByOwnerAndName(String normalizedOwner, String name,
                                                            String descriptor, boolean forward,
                                                            boolean matchSimpleOwner) {
        MethodSymbol result = null;
        for (Map.Entry<MethodSymbol, MethodSymbol> entry : methods.entrySet()) {
            MethodSymbol source = forward ? entry.getKey() : entry.getValue();
            MethodSymbol target = forward ? entry.getValue() : entry.getKey();
            boolean ownerMatches = matchSimpleOwner
                ? simpleName(source.owner()).equals(normalizedOwner)
                : source.owner().equals(normalizedOwner);
            if (!ownerMatches || !source.name().equals(name)
                    || (descriptor != null && !descriptor.equals(source.descriptor()))) {
                continue;
            }
            if (result != null && !result.equals(target)) {
                return Optional.empty();
            }
            result = target;
        }
        return Optional.ofNullable(result);
    }

    public Optional<MethodSymbol> mapMethodByOwnerAndArity(String owner, String name,
                                                            int argumentCount,
                                                            MappingNamespace from,
                                                            MappingNamespace to) {
        Direction direction = direction(from, to);
        if (direction == null || argumentCount < 0) {
            return Optional.empty();
        }
        String normalizedOwner = normalizeClass(owner);
        Optional<MethodSymbol> exact = findMethodByOwnerAndArity(
            normalizedOwner, name, argumentCount, direction.forward, false);
        if (exact.isPresent() || normalizedOwner.contains("/")) {
            return exact;
        }
        return findMethodByOwnerAndArity(normalizedOwner, name, argumentCount, direction.forward, true);
    }

    private Optional<MethodSymbol> findMethodByOwnerAndArity(String normalizedOwner, String name,
                                                             int argumentCount, boolean forward,
                                                             boolean matchSimpleOwner) {
        MethodSymbol exactResult = null;
        boolean ambiguousExact = false;
        MethodSymbol varargsResult = null;
        boolean ambiguousVarargs = false;
        for (Map.Entry<MethodSymbol, MethodSymbol> entry : methods.entrySet()) {
            MethodSymbol source = forward ? entry.getKey() : entry.getValue();
            MethodSymbol target = forward ? entry.getValue() : entry.getKey();
            boolean ownerMatches = matchSimpleOwner
                ? simpleName(source.owner()).equals(normalizedOwner)
                : source.owner().equals(normalizedOwner);
            if (!ownerMatches || !source.name().equals(name)) {
                continue;
            }
            DescriptorArity arity = parseDescriptorArity(source.descriptor());
            if (arity == null) {
                continue;
            }
            if (argumentCount == arity.parameterCount()) {
                if (exactResult != null && !exactResult.equals(target)) {
                    ambiguousExact = true;
                } else {
                    exactResult = target;
                }
            } else if (arity.lastParameterArray() && argumentCount >= arity.parameterCount() - 1) {
                if (varargsResult != null && !varargsResult.equals(target)) {
                    ambiguousVarargs = true;
                } else {
                    varargsResult = target;
                }
            }
        }
        if (exactResult != null) {
            return ambiguousExact ? Optional.empty() : Optional.of(exactResult);
        }
        if (varargsResult != null && !ambiguousVarargs) {
            return Optional.of(varargsResult);
        }
        return Optional.empty();
    }

    public Optional<FieldSymbol> mapField(FieldSymbol symbol,
                                          MappingNamespace from, MappingNamespace to) {
        Direction direction = direction(from, to);
        if (direction == null) {
            return Optional.empty();
        }
        FieldSymbol normalized = normalize(symbol);
        FieldSymbol mapped = direction.forward ? fields.get(normalized) : reverse(fields, normalized);
        return Optional.ofNullable(mapped);
    }

    public Optional<FieldSymbol> mapFieldByOwnerAndName(String owner, String name,
                                                        String descriptor,
                                                        MappingNamespace from,
                                                        MappingNamespace to) {
        Direction direction = direction(from, to);
        if (direction == null) {
            return Optional.empty();
        }
        String normalizedOwner = normalizeClass(owner);
        Optional<FieldSymbol> exact = findFieldByOwnerAndName(
            normalizedOwner, name, descriptor, direction.forward, false);
        if (exact.isPresent() || normalizedOwner.contains("/")) {
            return exact;
        }
        return findFieldByOwnerAndName(normalizedOwner, name, descriptor, direction.forward, true);
    }

    private Optional<FieldSymbol> findFieldByOwnerAndName(String normalizedOwner, String name,
                                                          String descriptor, boolean forward,
                                                          boolean matchSimpleOwner) {
        FieldSymbol result = null;
        for (Map.Entry<FieldSymbol, FieldSymbol> entry : fields.entrySet()) {
            FieldSymbol source = forward ? entry.getKey() : entry.getValue();
            FieldSymbol target = forward ? entry.getValue() : entry.getKey();
            boolean ownerMatches = matchSimpleOwner
                ? simpleName(source.owner()).equals(normalizedOwner)
                : source.owner().equals(normalizedOwner);
            if (!ownerMatches || !source.name().equals(name)
                    || (descriptor != null && !descriptor.equals(source.descriptor()))) {
                continue;
            }
            if (result != null && !result.equals(target)) {
                return Optional.empty();
            }
            result = target;
        }
        return Optional.ofNullable(result);
    }

    public static SymbolMappingTable load(Path file) throws IOException {
        return load(file, null, null);
    }

    public static SymbolMappingTable load(Path file, MappingNamespace sourceNamespace,
                                          MappingNamespace targetNamespace) throws IOException {
        return load(Files.readString(file), file.toString(), sourceNamespace, targetNamespace);
    }

    public static SymbolMappingTable load(InputStream input, String sourceName) throws IOException {
        return load(input, sourceName, null, null);
    }

    public static SymbolMappingTable load(InputStream input, String sourceName,
                                          MappingNamespace sourceNamespace,
                                          MappingNamespace targetNamespace) throws IOException {
        Objects.requireNonNull(input, "input");
        return load(new String(input.readAllBytes(), StandardCharsets.UTF_8), sourceName,
            sourceNamespace, targetNamespace);
    }

    public static SymbolMappingTable load(String content, String sourceName) throws IOException {
        return load(content, sourceName, null, null);
    }

    public static int readPriority(String content) {
        if (content == null || content.isBlank()) {
            return 100;
        }
        for (String line : content.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("#")) {
                var matcher = java.util.regex.Pattern.compile(
                    "^#\\s*priority\\s*:\\s*(-?\\d+)\\s*$").matcher(trimmed);
                if (matcher.matches()) {
                    return Integer.parseInt(matcher.group(1));
                }
            } else if (!trimmed.isEmpty()) {
                break;
            }
        }
        String firstLine = content.lines().map(String::trim)
            .filter(line -> !line.isEmpty() && !line.startsWith("#"))
            .findFirst().orElse("");
        if (!firstLine.startsWith("tiny\t") && !firstLine.startsWith("v1\t")
                && !firstLine.startsWith("tsrg2") && !isTsrgRows(content)) {
            try {
                JsonNode root = YAML.readTree(content);
                if (root != null && root.path("priority").isInt()) {
                    return root.path("priority").asInt();
                }
            } catch (IOException ignored) {
                return 100;
            }
        }
        return 100;
    }

    private static SymbolMappingTable load(String content, String sourceName,
                                           MappingNamespace sourceNamespace,
                                           MappingNamespace targetNamespace) throws IOException {
        String firstLine = content.lines().map(String::trim)
            .filter(line -> !line.isEmpty() && !line.startsWith("#"))
            .findFirst().orElse("");
        if (firstLine.startsWith("tiny\t") || firstLine.startsWith("v1\t")) {
            return loadTiny(content, sourceNamespace, targetNamespace);
        }
        if (firstLine.startsWith("tsrg2") || isTsrgRows(content)) {
            return loadTsrg(content, sourceNamespace, targetNamespace);
        }
        try {
            return loadYaml(YAML.readTree(content), sourceNamespace, targetNamespace);
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid mapping table " + sourceName + ": " + e.getMessage(), e);
        }
    }

    private String mapPackagePrefix(String name, boolean forward) {
        List<Map.Entry<String, String>> entries = new ArrayList<>(packages.entrySet());
        entries.sort(Comparator.<Map.Entry<String, String>>comparingInt(entry ->
            (forward ? entry.getKey() : entry.getValue()).length()).reversed());
        for (Map.Entry<String, String> entry : entries) {
            String from = forward ? entry.getKey() : entry.getValue();
            String to = forward ? entry.getValue() : entry.getKey();
            if (name.equals(from) || name.startsWith(from + "/")) {
                return to + name.substring(from.length());
            }
        }
        return null;
    }

    private Direction direction(MappingNamespace from, MappingNamespace to) {
        if (from == null || to == null) {
            return null;
        }
        MappingNamespace normalizedFrom = from.canonical();
        MappingNamespace normalizedTo = to.canonical();
        if (normalizedFrom == sourceNamespace && normalizedTo == targetNamespace) {
            return new Direction(true);
        }
        if (normalizedFrom == targetNamespace && normalizedTo == sourceNamespace) {
            return new Direction(false);
        }
        return null;
    }

    private static String normalizeClass(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Class name must not be blank");
        }
        return name.replace('.', '/');
    }

    private static String normalizePackage(String name) {
        String normalized = normalizeClass(name);
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    private static String simpleName(String name) {
        int separator = name.lastIndexOf('/');
        return name.substring(separator + 1);
    }

    private static String preserveSeparator(String mapped, String original) {
        return original.indexOf('.') >= 0 && original.indexOf('/') < 0
            ? mapped.replace('/', '.') : mapped;
    }

    private static MethodSymbol normalize(MethodSymbol symbol) {
        return new MethodSymbol(normalizeClass(symbol.owner()), symbol.name(), symbol.descriptor());
    }

    private static FieldSymbol normalize(FieldSymbol symbol) {
        return new FieldSymbol(normalizeClass(symbol.owner()), symbol.name(), symbol.descriptor());
    }

    private static <T> T reverse(Map<T, T> mappings, T target) {
        for (Map.Entry<T, T> entry : mappings.entrySet()) {
            if (entry.getValue().equals(target)) {
                return entry.getKey();
            }
        }
        return null;
    }

    private static SymbolMappingTable loadYaml(JsonNode root, MappingNamespace sourceOverride,
                                                MappingNamespace targetOverride) throws IOException {
        if (root == null || root.isMissingNode() || !root.isObject()) {
            throw new IOException("Mapping YAML must be a mapping object");
        }
        MappingNamespace source = sourceOverride == null
            ? namespace(root, "sourceNamespace", "fromNamespace", "from")
            : sourceOverride;
        MappingNamespace target = targetOverride == null
            ? namespace(root, "targetNamespace", "toNamespace", "to")
            : targetOverride;
        Builder builder = builder(source, target);
        readMappings(root.path("classes"), builder::addClassMapping);
        readMappings(root.path("packages"), builder::addPackageMapping);

        JsonNode methodRows = root.path("methods");
        if (methodRows.isArray()) {
            for (JsonNode row : methodRows) {
                if (!row.isObject()) {
                    throw new IOException("Method mapping entry must be an object");
                }
                JsonNode from = row.path("from");
                JsonNode to = row.path("to");
                MethodSymbol sourceMethod = from.isObject()
                    ? method(from) : new MethodSymbol(
                        requireText(row, "owner", "method"),
                        requireText(row, "name", "method"),
                        requireText(row, "descriptor", "method"));
                MethodSymbol targetMethod = to.isObject()
                    ? method(to) : new MethodSymbol(
                        text(row, "targetOwner", sourceMethod.owner()),
                        requireText(row, "targetName", "method"),
                        text(row, "targetDescriptor", sourceMethod.descriptor()));
                builder.addMethodMapping(sourceMethod, targetMethod);
            }
        } else if (!methodRows.isMissingNode() && !methodRows.isNull()) {
            throw new IOException("Mapping 'methods' must be an array");
        }

        JsonNode fieldRows = root.path("fields");
        if (fieldRows.isArray()) {
            for (JsonNode row : fieldRows) {
                if (!row.isObject()) {
                    throw new IOException("Field mapping entry must be an object");
                }
                JsonNode from = row.path("from");
                JsonNode to = row.path("to");
                FieldSymbol sourceField = from.isObject()
                    ? field(from) : new FieldSymbol(
                        requireText(row, "owner", "field"),
                        requireText(row, "name", "field"),
                        text(row, "descriptor", ""));
                FieldSymbol targetField = to.isObject()
                    ? field(to) : new FieldSymbol(
                        text(row, "targetOwner", sourceField.owner()),
                        requireText(row, "targetName", "field"),
                        text(row, "targetDescriptor", sourceField.descriptor()));
                builder.addFieldMapping(sourceField, targetField);
            }
        } else if (!fieldRows.isMissingNode() && !fieldRows.isNull()) {
            throw new IOException("Mapping 'fields' must be an array");
        }
        return builder.build();
    }

    private static void readMappings(JsonNode node, StringMappingConsumer consumer)
            throws IOException {
        if (node.isObject()) {
            var fields = node.fields();
            while (fields.hasNext()) {
                var entry = fields.next();
                if (!entry.getValue().isTextual()) {
                    throw new IOException("Mapping value for '" + entry.getKey() + "' must be a string");
                }
                consumer.accept(entry.getKey(), entry.getValue().asText());
            }
            return;
        }
        if (node.isArray()) {
            for (JsonNode row : node) {
                if (!row.isObject()) {
                    throw new IOException("Mapping array entry must be an object");
                }
                consumer.accept(requireText(row, "from", "mapping"),
                    requireText(row, "to", "mapping"));
            }
            return;
        }
        if (!node.isMissingNode() && !node.isNull()) {
            throw new IOException("Mapping entries must be an object or an array");
        }
    }

    private static MethodSymbol method(JsonNode node) throws IOException {
        return new MethodSymbol(
            requireText(node, "owner", "method"),
            requireText(node, "name", "method"),
            requireText(node, "descriptor", "method"));
    }

    private static FieldSymbol field(JsonNode node) throws IOException {
        return new FieldSymbol(
            requireText(node, "owner", "field"),
            requireText(node, "name", "field"),
            text(node, "descriptor", ""));
    }

    private static MappingNamespace namespace(JsonNode node, String... names) throws IOException {
        for (String name : names) {
            if (node.path(name).isTextual()) {
                try {
                    return MappingNamespace.parse(node.path(name).asText());
                } catch (IllegalArgumentException e) {
                    throw new IOException(e.getMessage(), e);
                }
            }
        }
        throw new IOException("Mapping YAML must declare sourceNamespace and targetNamespace");
    }

    private static String requireText(JsonNode node, String key, String kind) throws IOException {
        JsonNode value = node.path(key);
        if (!value.isTextual() || value.asText().isBlank()) {
            throw new IOException("Missing or invalid '" + key + "' in " + kind + " mapping entry");
        }
        return value.asText();
    }

    private static String text(JsonNode node, String key, String fallback) {
        JsonNode value = node.path(key);
        return value.isTextual() ? value.asText() : fallback;
    }

    private static boolean isTsrgRows(String content) {
        String firstLine = content.lines().map(String::trim)
            .filter(line -> !line.isEmpty() && !line.startsWith("#"))
            .findFirst().orElse("");
        return !firstLine.contains(":") && !firstLine.contains("\t")
            && firstLine.split("\\s+").length >= 2;
    }

    private static SymbolMappingTable loadTsrg(String content, MappingNamespace sourceOverride,
                                                MappingNamespace targetOverride) throws IOException {
        String[] lines = content.split("\\R", -1);
        int headerIndex = firstContentLineIndex(lines);
        String[] header = headerIndex >= 0
            ? lines[headerIndex].trim().split("\\s+") : new String[0];
        List<String> namespaceNames = new ArrayList<>();
        if (header.length > 0 && header[0].equals("tsrg2")) {
            namespaceNames.addAll(List.of(header).subList(1, header.length));
        }
        MappingNamespace source = sourceOverride;
        MappingNamespace target = targetOverride;
        if (source == null || target == null) {
            if (namespaceNames.size() < 2) {
                throw new IOException("TSRG mappings need source and target namespaces");
            }
            source = parseNamespace(namespaceNames.get(0));
            target = parseNamespace(namespaceNames.get(1));
        }
        int sourceIndex = namespaceIndex(namespaceNames, source, 0);
        int targetIndex = namespaceIndex(namespaceNames, target, 1);
        Builder builder = builder(source, target);
        Map<String, String> ns0ToSource = new LinkedHashMap<>();
        Map<String, String> ns0ToTarget = new LinkedHashMap<>();
        for (String line : lines) {
            if (line.isBlank() || line.trim().startsWith("#") || line.trim().startsWith("tsrg2")) {
                continue;
            }
            if (!Character.isWhitespace(line.charAt(0))) {
                String[] columns = line.trim().split("\\s+");
                int expected = namespaceNames.isEmpty() ? 2 : namespaceNames.size();
                if (columns.length < expected || sourceIndex >= columns.length
                        || targetIndex >= columns.length) {
                    continue;
                }
                String ns0Owner = normalizeClass(columns[0]);
                String sourceOwner = columns[sourceIndex];
                String targetOwner = columns[targetIndex];
                ns0ToSource.put(ns0Owner, normalizeClass(sourceOwner));
                ns0ToTarget.put(ns0Owner, normalizeClass(targetOwner));
                builder.addClassMapping(sourceOwner, targetOwner);
            }
        }
        String sourceOwner = null;
        String targetOwner = null;
        for (String line : lines) {
            if (line.isBlank() || line.trim().startsWith("#") || line.trim().startsWith("tsrg2")) {
                continue;
            }
            String[] columns = line.trim().split("\\s+");
            if (!Character.isWhitespace(line.charAt(0))) {
                int expected = namespaceNames.isEmpty() ? 2 : namespaceNames.size();
                if (columns.length < expected || sourceIndex >= columns.length
                        || targetIndex >= columns.length) {
                    sourceOwner = null;
                    targetOwner = null;
                    continue;
                }
                sourceOwner = columns[sourceIndex];
                targetOwner = columns[targetIndex];
                continue;
            }
            if (sourceOwner == null || columns.length < 2 || isTsrgParameterLine(line, columns)) {
                continue;
            }
            int descriptorIndex = -1;
            for (int i = 0; i < columns.length; i++) {
                if (columns[i].startsWith("(")) {
                    descriptorIndex = i;
                    break;
                }
            }
            if (descriptorIndex < 0 && columns.length >= 3
                    && isFieldDescriptor(columns[1])) {
                descriptorIndex = 1;
            }
            String descriptor = descriptorIndex >= 0 ? columns[descriptorIndex] : "";
            List<String> memberNames = new ArrayList<>(List.of(columns));
            if (descriptorIndex >= 0) {
                memberNames.remove(descriptorIndex);
            }
            int memberSourceIndex = namespaceNames.isEmpty() ? 0 : sourceIndex;
            int memberTargetIndex = namespaceNames.isEmpty() ? memberNames.size() - 1 : targetIndex;
            if (memberSourceIndex >= memberNames.size() || memberTargetIndex >= memberNames.size()) {
                continue;
            }
            String sourceName = memberNames.get(memberSourceIndex);
            String targetName = memberNames.get(memberTargetIndex);
            String sourceDescriptor = descriptor.isEmpty() ? ""
                : remapDescriptor(descriptor, ns0ToSource);
            String targetDescriptor = descriptor.isEmpty() ? ""
                : remapDescriptor(descriptor, ns0ToTarget);
            if (descriptor.startsWith("(")) {
                builder.addMethodMapping(
                    new MethodSymbol(sourceOwner, sourceName, sourceDescriptor),
                    new MethodSymbol(targetOwner, targetName, targetDescriptor));
            } else {
                builder.addFieldMapping(
                    new FieldSymbol(sourceOwner, sourceName, sourceDescriptor),
                    new FieldSymbol(targetOwner, targetName, targetDescriptor));
            }
        }
        return builder.build();
    }

    private static boolean isTsrgParameterLine(String line, String[] columns) {
        if (line.startsWith("\t\t")) {
            return true;
        }
        return columns.length >= 2 && columns[0].matches("\\d+");
    }

    private static SymbolMappingTable loadTiny(String content, MappingNamespace sourceOverride,
                                                MappingNamespace targetOverride) throws IOException {
        String[] lines = content.split("\\R", -1);
        int headerIndex = firstContentLineIndex(lines);
        if (headerIndex < 0) {
            throw new IOException("Unsupported Tiny mapping header");
        }
        String[] header = lines[headerIndex].split("\\t");
        boolean tinyV2 = header.length >= 5 && header[0].equals("tiny") && header[1].equals("2");
        List<String> namespaces = new ArrayList<>();
        if (tinyV2) {
            namespaces.addAll(List.of(header).subList(3, header.length));
        } else if (header.length >= 3 && header[0].equals("v1")) {
            namespaces.addAll(List.of(header).subList(1, header.length));
        } else {
            throw new IOException("Unsupported Tiny mapping header");
        }
        MappingNamespace source = sourceOverride == null
            ? parseNamespace(namespaces.get(0)) : sourceOverride;
        MappingNamespace target = targetOverride == null
            ? parseNamespace(namespaces.get(1)) : targetOverride;
        int sourceIndex = namespaceIndex(namespaces, source, 0);
        int targetIndex = namespaceIndex(namespaces, target, 1);
        Builder builder = builder(source, target);
        Map<String, String> ns0ToSource = new LinkedHashMap<>();
        Map<String, String> ns0ToTarget = new LinkedHashMap<>();

        for (int lineNumber = headerIndex + 1; lineNumber < lines.length; lineNumber++) {
            String line = lines[lineNumber];
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String[] columns = line.split("\\t", -1);
            if (tinyV2 && columns[0].equals("c")
                    && 1 + sourceIndex < columns.length && 1 + targetIndex < columns.length) {
                String sourceOwner = columns[1 + sourceIndex];
                String targetOwner = columns[1 + targetIndex];
                if (!sourceOwner.isBlank() && !targetOwner.isBlank()) {
                    ns0ToSource.put(normalizeClass(columns[1]), normalizeClass(sourceOwner));
                    ns0ToTarget.put(normalizeClass(columns[1]), normalizeClass(targetOwner));
                    builder.addClassMapping(sourceOwner, targetOwner);
                }
            } else if (!tinyV2 && columns[0].equals("CLASS")
                    && 1 + sourceIndex < columns.length && 1 + targetIndex < columns.length) {
                String sourceOwner = columns[1 + sourceIndex];
                String targetOwner = columns[1 + targetIndex];
                if (!sourceOwner.isBlank() && !targetOwner.isBlank()) {
                    ns0ToSource.put(normalizeClass(columns[1]), normalizeClass(sourceOwner));
                    ns0ToTarget.put(normalizeClass(columns[1]), normalizeClass(targetOwner));
                    builder.addClassMapping(sourceOwner, targetOwner);
                }
            }
        }

        String sourceOwner = null;
        String targetOwner = null;
        for (int lineNumber = headerIndex + 1; lineNumber < lines.length; lineNumber++) {
            String line = lines[lineNumber];
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String[] columns = line.split("\\t", -1);
            if (tinyV2) {
                if (columns[0].equals("c")) {
                    if (1 + sourceIndex < columns.length && 1 + targetIndex < columns.length
                            && !columns[1 + sourceIndex].isBlank()
                            && !columns[1 + targetIndex].isBlank()) {
                        sourceOwner = columns[1 + sourceIndex];
                        targetOwner = columns[1 + targetIndex];
                    } else {
                        sourceOwner = null;
                        targetOwner = null;
                    }
                } else if (columns[0].isEmpty() && columns.length >= 5
                        && (columns[1].equals("m") || columns[1].equals("f"))
                        && sourceOwner != null && targetOwner != null
                        && 3 + sourceIndex < columns.length && 3 + targetIndex < columns.length) {
                    String descriptor = columns[2];
                    String sourceName = columns[3 + sourceIndex];
                    String targetName = columns[3 + targetIndex];
                    if (sourceName.isBlank() || targetName.isBlank()) {
                        continue;
                    }
                    String sourceDescriptor = remapDescriptor(descriptor, ns0ToSource);
                    String targetDescriptor = remapDescriptor(descriptor, ns0ToTarget);
                    if (columns[1].equals("m")) {
                        builder.addMethodMapping(
                            new MethodSymbol(sourceOwner, sourceName, sourceDescriptor),
                            new MethodSymbol(targetOwner, targetName, targetDescriptor));
                    } else {
                        builder.addFieldMapping(
                            new FieldSymbol(sourceOwner, sourceName, sourceDescriptor),
                            new FieldSymbol(targetOwner, targetName, targetDescriptor));
                    }
                }
            } else if ((columns[0].equals("METHOD") || columns[0].equals("FIELD"))
                    && columns.length >= 5
                    && 3 + sourceIndex < columns.length && 3 + targetIndex < columns.length) {
                String ns0Owner = normalizeClass(columns[1]);
                String descriptor = columns[2];
                String sourceName = columns[3 + sourceIndex];
                String targetName = columns[3 + targetIndex];
                if (sourceName.isBlank() || targetName.isBlank()) {
                    continue;
                }
                String resolvedSourceOwner = ns0ToSource.getOrDefault(ns0Owner, ns0Owner);
                String resolvedTargetOwner = ns0ToTarget.getOrDefault(ns0Owner, ns0Owner);
                String sourceDescriptor = remapDescriptor(descriptor, ns0ToSource);
                String targetDescriptor = remapDescriptor(descriptor, ns0ToTarget);
                if (columns[0].equals("METHOD")) {
                    builder.addMethodMapping(
                        new MethodSymbol(resolvedSourceOwner, sourceName, sourceDescriptor),
                        new MethodSymbol(resolvedTargetOwner, targetName, targetDescriptor));
                } else {
                    builder.addFieldMapping(
                        new FieldSymbol(resolvedSourceOwner, sourceName, sourceDescriptor),
                        new FieldSymbol(resolvedTargetOwner, targetName, targetDescriptor));
                }
            }
        }
        return builder.build();
    }

    private static String remapDescriptor(String descriptor, Map<String, String> classMappings) {
        if (descriptor == null || descriptor.isEmpty() || classMappings.isEmpty()) {
            return descriptor;
        }
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("L([^;]+);").matcher(descriptor);
        StringBuilder mapped = new StringBuilder();
        while (matcher.find()) {
            String internalName = normalizeClass(matcher.group(1));
            String replacement = classMappings.getOrDefault(internalName, internalName);
            matcher.appendReplacement(mapped,
                java.util.regex.Matcher.quoteReplacement("L" + replacement + ";"));
        }
        matcher.appendTail(mapped);
        return mapped.toString();
    }

    private static int firstContentLineIndex(String[] lines) {
        for (int i = 0; i < lines.length; i++) {
            String trimmed = lines[i].trim();
            if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                return i;
            }
        }
        return -1;
    }

    private static boolean isFieldDescriptor(String value) {
        return value.matches("(?:\\[*[BCDFIJSZ]|\\[*L[^;]+;)");
    }

    private static MappingNamespace parseNamespace(String value) throws IOException {
        try {
            return MappingNamespace.parse(value);
        } catch (IllegalArgumentException e) {
            throw new IOException(e.getMessage(), e);
        }
    }

    private static int namespaceIndex(List<String> names, MappingNamespace namespace, int fallback)
            throws IOException {
        if (names.isEmpty()) {
            return fallback;
        }
        for (int i = 0; i < names.size(); i++) {
            try {
                if (MappingNamespace.parse(names.get(i)).canonical() == namespace.canonical()) {
                    return i;
                }
            } catch (IllegalArgumentException ignored) {
                continue;
            }
        }
        throw new IOException("Mapping namespace not found in table: " + namespace);
    }

    private static <K, V> void addUnique(Map<K, V> mappings, K from, V to, String kind) {
        V previous = mappings.putIfAbsent(from, to);
        if (previous != null && !previous.equals(to)) {
            throw new IllegalArgumentException("Conflicting " + kind + " mapping for " + from);
        }
    }

    public record MethodSymbol(String owner, String name, String descriptor) {
        public MethodSymbol {
            Objects.requireNonNull(owner, "owner");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(descriptor, "descriptor");
        }
    }

    public record FieldSymbol(String owner, String name, String descriptor) {
        public FieldSymbol {
            Objects.requireNonNull(owner, "owner");
            Objects.requireNonNull(name, "name");
            descriptor = descriptor == null ? "" : descriptor;
        }
    }

    public static final class Builder {
        private final MappingNamespace sourceNamespace;
        private final MappingNamespace targetNamespace;
        private final Map<String, String> classes = new LinkedHashMap<>();
        private final Map<MethodSymbol, MethodSymbol> methods = new LinkedHashMap<>();
        private final Map<FieldSymbol, FieldSymbol> fields = new LinkedHashMap<>();
        private final Map<String, String> packages = new LinkedHashMap<>();

        private Builder(MappingNamespace sourceNamespace, MappingNamespace targetNamespace) {
            this.sourceNamespace = Objects.requireNonNull(sourceNamespace, "sourceNamespace").canonical();
            this.targetNamespace = Objects.requireNonNull(targetNamespace, "targetNamespace").canonical();
            if (this.sourceNamespace == this.targetNamespace) {
                throw new IllegalArgumentException("Source and target namespaces must differ");
            }
        }

        public Builder addClassMapping(String from, String to) {
            addUnique(classes, normalizeClass(from), normalizeClass(to), "class");
            return this;
        }

        public Builder addMethodMapping(MethodSymbol from, MethodSymbol to) {
            addUnique(methods, normalize(from), normalize(to), "method");
            return this;
        }

        public Builder addFieldMapping(FieldSymbol from, FieldSymbol to) {
            addUnique(fields, normalize(from), normalize(to), "field");
            return this;
        }

        public Builder addPackageMapping(String from, String to) {
            addUnique(packages, normalizePackage(from), normalizePackage(to), "package");
            return this;
        }

        public SymbolMappingTable build() {
            ensureReverseUnique(classes, "class");
            ensureReverseUnique(methods, "method");
            ensureReverseUnique(fields, "field");
            ensureReverseUnique(packages, "package");
            return new SymbolMappingTable(this);
        }

        private static <T> void ensureReverseUnique(Map<T, T> mappings, String kind) {
            Map<T, T> reverse = new LinkedHashMap<>();
            for (Map.Entry<T, T> entry : mappings.entrySet()) {
                T previous = reverse.putIfAbsent(entry.getValue(), entry.getKey());
                if (previous != null && !previous.equals(entry.getKey())) {
                    throw new IllegalArgumentException("Ambiguous reverse " + kind + " mapping for "
                        + entry.getValue());
                }
            }
        }
    }

    private static DescriptorArity parseDescriptorArity(String descriptor) {
        if (descriptor == null || !descriptor.startsWith("(")) {
            return null;
        }
        int close = descriptor.indexOf(')');
        if (close < 1) {
            return null;
        }
        int count = 0;
        boolean lastArray = false;
        int index = 1;
        while (index < close) {
            boolean isArray = false;
            while (index < close && descriptor.charAt(index) == '[') {
                isArray = true;
                index++;
            }
            if (index >= close) {
                return null;
            }
            char c = descriptor.charAt(index);
            if (c == 'L') {
                int semi = descriptor.indexOf(';', index);
                if (semi < 0 || semi >= close) {
                    return null;
                }
                index = semi + 1;
            } else {
                index++;
            }
            count++;
            lastArray = isArray;
        }
        return new DescriptorArity(count, lastArray);
    }

    private record DescriptorArity(int parameterCount, boolean lastParameterArray) { }

    private record Direction(boolean forward) { }

    @FunctionalInterface
    private interface StringMappingConsumer {
        void accept(String from, String to);
    }
}
