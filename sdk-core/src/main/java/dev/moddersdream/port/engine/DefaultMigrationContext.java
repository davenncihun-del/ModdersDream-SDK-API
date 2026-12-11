package dev.moddersdream.port.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.ArrayInitializerExpr;
import com.github.javaparser.ast.expr.ClassExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.NormalAnnotationExpr;
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter;
import com.github.difflib.DiffUtils;
import dev.moddersdream.port.api.MigrationContext;
import dev.moddersdream.port.api.RuleResult;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public final class DefaultMigrationContext implements MigrationContext {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern MIXIN_METHOD_TARGET = Pattern.compile(
        "^L([^;]+);([^(:]+)(\\(.*)$");
    private static final Pattern MIXIN_FIELD_TARGET = Pattern.compile(
        "^L([^;]+);([^:]+):(.+)$");
    private static final Pattern DESCRIPTOR_CLASS = Pattern.compile("L([^;]+);");

    private final Path projectRoot;
    private final String fromVersion;
    private final String toVersion;
    private final boolean dryRun;
    private final Path excludedDirectory;
    private final List<Path> javaFiles;
    private final Map<Path, String> proposedChanges = new LinkedHashMap<>();
    private final Map<Path, byte[]> proposedAssets = new LinkedHashMap<>();
    private final java.util.Set<Path> deletions = new java.util.LinkedHashSet<>();
    private final List<RuleResult> results = new ArrayList<>();
    private final List<RuleResult> todos = new ArrayList<>();
    private final Map<Path, CompilationUnit> compilationUnits = new LinkedHashMap<>();
    private final Map<Path, String> renderedAst = new LinkedHashMap<>();
    private final Map<Path, List<TodoMarker>> todoMarkers = new LinkedHashMap<>();
    private final Map<Path, String> sourceEditBases = new LinkedHashMap<>();
    private final Map<Path, List<SourceEditClaim>> sourceEditClaims = new LinkedHashMap<>();
    private final List<ConflictRecord> conflicts = new ArrayList<>();
    private final List<SymbolTranslation> translations = new ArrayList<>();
    private List<MigrationGraph.Hop> versionHops = List.of();
    private final JavaParser parser = new JavaParser(new ParserConfiguration()
        .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17));

    public DefaultMigrationContext(Path projectRoot, String fromVersion, String toVersion, boolean dryRun)
            throws IOException {
        this(projectRoot, fromVersion, toVersion, dryRun, null);
    }

    public DefaultMigrationContext(Path projectRoot, String fromVersion, String toVersion,
                                   boolean dryRun, Path excludedDirectory) throws IOException {
        this.projectRoot = projectRoot.toRealPath();
        this.fromVersion = fromVersion;
        this.toVersion = toVersion;
        this.dryRun = dryRun;
        this.excludedDirectory = excludedDirectory == null
            ? null : excludedDirectory.toAbsolutePath().normalize();
        try (Stream<Path> paths = Files.walk(this.projectRoot)) {
            this.javaFiles = paths.filter(Files::isRegularFile)
                .filter(path -> path.toString().endsWith(".java"))
                .filter(path -> !excluded(path))
                .sorted()
                .toList();
        }
    }

    @Override
    public boolean excluded(Path path) {
        Path absolute = path.toAbsolutePath().normalize();
        if (excludedDirectory != null && absolute.startsWith(excludedDirectory)) {
            return true;
        }
        Path relative = projectRoot.relativize(absolute);
        for (Path part : relative) {
            String name = part.toString();
            if (name.equals(".git") || name.equals(".gradle") || name.equals("build")
                    || name.equals("ported-output")) {
                return true;
            }
        }
        return false;
    }

    @Override public Path projectRoot() { return projectRoot; }
    @Override public String fromVersion() { return fromVersion; }
    @Override public String toVersion() { return toVersion; }
    @Override public boolean dryRun() { return dryRun; }
    @Override public List<Path> javaFiles() { return javaFiles; }
    @Override public Map<Path, String> proposedChanges() { return proposedChanges; }
    @Override public Map<Path, byte[]> proposedAssets() { return proposedAssets; }
    @Override public Set<Path> deletions() { return deletions; }
    @Override public void delete(Path file) { deletions.add(file.toAbsolutePath().normalize()); }

    @Override
    public boolean proposeSourceEdit(Path file, int start, int end, String expected,
                                     String replacement, String ruleId, int priority,
                                     double confidence) throws IOException {
        Path normalized = file.toAbsolutePath().normalize();
        if (!normalized.startsWith(projectRoot) || excluded(normalized)) {
            throw new IOException("Source edit is outside the migration scope: " + file);
        }
        String base = sourceEditBases.get(normalized);
        if (base == null) {
            base = proposedChanges.getOrDefault(normalized,
                Files.readString(normalized, StandardCharsets.UTF_8));
            sourceEditBases.put(normalized, base);
        }
        if (start < 0 || end < start || end > base.length()) {
            throw new IOException("Invalid source edit range " + start + ".." + end + " in " + file);
        }
        String actual = base.substring(start, end);
        if (!actual.equals(expected)) {
            throw new IOException("Source edit no longer matches " + file + " at offset " + start
                + ": expected '" + expected + "', found '" + actual + "'");
        }
        if (expected.equals(replacement)) {
            return false;
        }

        List<SourceEditClaim> claims = sourceEditClaims.computeIfAbsent(
            normalized, ignored -> new ArrayList<>());
        List<SourceEditClaim> overlapping = claims.stream()
            .filter(incumbent -> start < incumbent.end() && incumbent.start() < end)
            .toList();
        for (SourceEditClaim incumbent : overlapping) {
            if (start == incumbent.start() && end == incumbent.end()
                    && replacement.equals(incumbent.replacement())) {
                return false;
            }
        }
        boolean incomingWins = overlapping.stream()
            .allMatch(incumbent -> priority > incumbent.priority());
        for (SourceEditClaim incumbent : overlapping) {
            String winner = incomingWins ? ruleId : incumbent.ruleId();
            conflicts.add(new ConflictRecord(relative(normalized),
                lineNumber(base, Math.min(start, incumbent.start())),
                lineNumber(base, Math.max(end, incumbent.end())),
                incumbent.ruleId(), ruleId, winner,
                incomingWins ? replacement : incumbent.replacement(),
                incomingWins ? incumbent.replacement() : replacement));
        }
        if (!incomingWins) {
            return false;
        }
        for (SourceEditClaim incumbent : overlapping) {
            claims.remove(incumbent);
            translations.remove(incumbent.translation());
        }

        SymbolTranslation translation = new SymbolTranslation(relative(normalized),
            lineNumber(base, start), expected, replacement, ruleId, confidence);
        SourceEditClaim claim = new SourceEditClaim(start, end, replacement, ruleId,
            priority, translation);
        claims.add(claim);
        translations.add(translation);
        String updated = applyClaims(base, claims);
        proposedChanges.put(normalized, updated);
        record(ruleId, normalized, translation.line(),
            "Mapped " + expected + " to " + replacement, confidence);
        return true;
    }

    @Override
    public CompilationUnit compilationUnit(Path file) throws IOException {
        CompilationUnit cached = compilationUnits.get(file);
        if (cached != null) {
            return cached;
        }
        var parsed = parser.parse(file);
        if (!parsed.isSuccessful() || parsed.getResult().isEmpty()) {
            throw new IOException("Could not parse Java source " + file + ": " + parsed.getProblems());
        }
        CompilationUnit unit = parsed.getResult().orElseThrow();
        LexicalPreservingPrinter.setup(unit);
        compilationUnits.put(file, unit);
        return unit;
    }

    @Override
    public void record(String ruleId, Path file, int line, String summary, double confidence) {
        results.add(new RuleResult(ruleId, relative(file), line, summary, confidence));
    }

    @Override
    public void flag(Path file, int line, String todo, double confidence) {
        String marker = "// TODO(ModdersDream): " + todo;
        Path normalized = file.toAbsolutePath().normalize();
        List<TodoMarker> markers = todoMarkers.computeIfAbsent(normalized, ignored -> new ArrayList<>());
        if (markers.stream().anyMatch(existing -> existing.comment().equals(marker))) {
            return;
        }
        collectAstChanges();
        try {
            String updated = proposedChanges.getOrDefault(normalized,
                Files.readString(normalized, StandardCharsets.UTF_8));
            int priorAtOrBefore = (int) markers.stream()
                .filter(existing -> existing.sourceLine() <= line).count();
            int actualLine = Math.max(1, line + priorAtOrBefore);
            int offset = lineOffset(updated, actualLine);
            String separator = updated.contains("\r\n") ? "\r\n" : "\n";
            int contentStart = offset;
            while (contentStart < updated.length()
                    && (updated.charAt(contentStart) == ' ' || updated.charAt(contentStart) == '\t')) {
                contentStart++;
            }
            String indentation = updated.substring(offset, contentStart);
            updated = updated.substring(0, offset) + indentation + marker + separator
                + updated.substring(offset);
            proposedChanges.put(normalized, updated);

            for (TodoMarker existing : markers) {
                if (existing.sourceLine() > line) {
                    RuleResult previous = todos.get(existing.resultIndex());
                    todos.set(existing.resultIndex(), new RuleResult(previous.ruleId(), previous.file(),
                        previous.line() + 1, previous.summary(), previous.confidence()));
                }
            }
            int resultIndex = todos.size();
            todos.add(new RuleResult("manual-review", relative(normalized), actualLine, todo, confidence));
            markers.add(new TodoMarker(line, marker, resultIndex));
        } catch (IOException e) {
            throw new IllegalStateException("Could not read source for migration marker: " + normalized, e);
        }
    }

    public List<RuleResult> results() { return List.copyOf(results); }
    public List<RuleResult> todos() { return List.copyOf(todos); }
    public List<ConflictRecord> conflicts() { return List.copyOf(conflicts); }
    public List<SymbolTranslation> translations() { return List.copyOf(translations); }
    public List<MigrationGraph.Hop> versionHops() { return versionHops; }

    public void setVersionHops(List<MigrationGraph.Hop> hops) {
        versionHops = List.copyOf(hops);
    }

    public int applySymbolMappings(SymbolMappingTable table, MappingNamespace from,
                                   MappingNamespace to) throws IOException {
        int changed = 0;
        for (Path file : javaFiles) {
            CompilationUnit unit = compilationUnit(file);
            String source = proposedChanges.getOrDefault(file,
                Files.readString(file, StandardCharsets.UTF_8));
            Map<String, String> importedTypes = new LinkedHashMap<>();

            for (var declaration : unit.getImports()) {
                String oldName = declaration.getNameAsString();
                if (declaration.isStatic()) {
                    if (declaration.isAsterisk()) {
                        String oldOwner = oldName.substring(0, oldName.length() - 2);
                        importedTypes.put(simpleName(oldOwner), oldOwner);
                        Optional<String> mappedOwner = table.mapClass(oldOwner, from, to);
                        if (mappedOwner.isEmpty()) {
                            mappedOwner = table.mapPackage(oldOwner, from, to);
                        }
                        if (mappedOwner.isPresent()) {
                            changed += proposeRange(file, source,
                                declaration.getName().getRange().orElse(null), oldOwner,
                                mappedOwner.get().replace('/', '.'),
                                "symbol-static-import", 100, 0.95) ? 1 : 0;
                        }
                    } else {
                        int separator = oldName.lastIndexOf('.');
                        if (separator <= 0) {
                            continue;
                        }
                        String oldOwner = oldName.substring(0, separator);
                        String oldMember = oldName.substring(separator + 1);
                        importedTypes.put(simpleName(oldOwner), oldOwner);
                        String newMember = table.mapFieldByOwnerAndName(oldOwner, oldMember,
                            null, from, to).map(SymbolMappingTable.FieldSymbol::name)
                            .orElseGet(() -> table.mapMethodByOwnerAndName(oldOwner, oldMember,
                                null, from, to).map(SymbolMappingTable.MethodSymbol::name)
                                .orElse(oldMember));
                        String newOwner = table.mapClass(oldOwner, from, to).orElse(oldOwner);
                        String replacement = newOwner.replace('/', '.') + "." + newMember;
                        if (!replacement.equals(oldName)) {
                            changed += proposeRange(file, source,
                                declaration.getName().getRange().orElse(null), oldName,
                                replacement, "symbol-static-import", 100, 0.95) ? 1 : 0;
                        }
                    }
                    continue;
                }
                importedTypes.put(simpleName(oldName), oldName);
                Optional<String> mapped = table.mapClass(oldName, from, to);
                if (mapped.isEmpty() && declaration.isAsterisk()) {
                    mapped = table.mapPackage(oldName, from, to);
                }
                if (mapped.isEmpty()) {
                    continue;
                }
                String replacement = mapped.get().replace('/', '.');
                changed += proposeRange(file, source, declaration.getName().getRange().orElse(null),
                    oldName, replacement, "symbol-class", 100, 1.0) ? 1 : 0;
            }

            for (ClassOrInterfaceType type : unit.findAll(ClassOrInterfaceType.class)) {
                String oldName = type.getNameAsString();
                String qualified = importedTypes.get(oldName);
                Optional<String> mapped = qualified == null
                    ? table.mapSimpleClassName(oldName, from, to)
                    : table.mapClass(qualified, from, to).or(() -> Optional.of(qualified));
                if (mapped.isPresent()) {
                    String replacement = simpleName(mapped.get().replace('.', '/'));
                    changed += proposeRange(file, source, type.getName().getRange().orElse(null),
                        oldName, replacement, "symbol-class", 100, 0.95) ? 1 : 0;
                }
            }

            for (ClassOrInterfaceDeclaration declaration : unit.findAll(ClassOrInterfaceDeclaration.class)) {
                String oldName = declaration.getNameAsString();
                Optional<String> replacement = table.mapSimpleClassName(oldName, from, to);
                if (replacement.isPresent()) {
                    changed += proposeRange(file, source, declaration.getName().getRange().orElse(null),
                        oldName, replacement.get(), "symbol-class", 100, 0.95) ? 1 : 0;
                }
            }

            for (MethodDeclaration declaration : unit.findAll(MethodDeclaration.class)) {
                String owner = enclosingOwner(declaration, unit, importedTypes);
                if (owner == null) {
                    continue;
                }
                Optional<SymbolMappingTable.MethodSymbol> mapped = table.mapMethodByOwnerAndName(
                    owner, declaration.getNameAsString(), null, from, to);
                if (mapped.isPresent()) {
                    changed += proposeRange(file, source, declaration.getName().getRange().orElse(null),
                        declaration.getNameAsString(), mapped.get().name(),
                        "symbol-method", 100, 0.9) ? 1 : 0;
                }
            }

            for (MethodCallExpr call : unit.findAll(MethodCallExpr.class)) {
                String owner = resolveOwner(call.getScope().orElse(null), call, unit, importedTypes);
                if (owner == null) {
                    owner = enclosingOwner(call, unit, importedTypes);
                }
                if (owner == null) {
                    continue;
                }
                Optional<SymbolMappingTable.MethodSymbol> mapped = table.mapMethodByOwnerAndName(
                    owner, call.getNameAsString(), null, from, to);
                if (mapped.isPresent()) {
                    changed += proposeRange(file, source, call.getName().getRange().orElse(null),
                        call.getNameAsString(), mapped.get().name(), "symbol-method", 100, 0.9) ? 1 : 0;
                }
            }

            for (MethodReferenceExpr reference : unit.findAll(MethodReferenceExpr.class)) {
                String owner = resolveOwner(reference.getScope(), reference, unit, importedTypes);
                if (owner == null) {
                    continue;
                }
                Optional<SymbolMappingTable.MethodSymbol> mapped = table.mapMethodByOwnerAndName(
                    owner, reference.getIdentifier(), null, from, to);
                if (mapped.isPresent()) {
                    changed += proposeIdentifierInNode(file, source, reference,
                        reference.getIdentifier(), mapped.get().name(),
                        "symbol-method", 100, 0.9) ? 1 : 0;
                }
            }

            for (FieldAccessExpr access : unit.findAll(FieldAccessExpr.class)) {
                String owner = resolveOwner(access.getScope(), access, unit, importedTypes);
                if (owner == null) {
                    continue;
                }
                Optional<SymbolMappingTable.FieldSymbol> mapped = table.mapFieldByOwnerAndName(
                    owner, access.getNameAsString(), null, from, to);
                if (mapped.isPresent()) {
                    changed += proposeRange(file, source, access.getName().getRange().orElse(null),
                        access.getNameAsString(), mapped.get().name(), "symbol-field", 100, 0.9) ? 1 : 0;
                }
            }

            for (NameExpr name : unit.findAll(NameExpr.class)) {
                if (variableType(name.getNameAsString(), name, unit).isPresent()) {
                    continue;
                }
                String owner = enclosingOwner(name, unit, importedTypes);
                if (owner == null) {
                    continue;
                }
                Optional<SymbolMappingTable.FieldSymbol> mapped = table.mapFieldByOwnerAndName(
                    owner, name.getNameAsString(), null, from, to);
                if (mapped.isPresent()) {
                    changed += proposeRange(file, source, name.getName().getRange().orElse(null),
                        name.getNameAsString(), mapped.get().name(), "symbol-field", 100, 0.85) ? 1 : 0;
                }
            }

            changed += mapMixinTargets(table, from, to, file, source, unit, importedTypes);
            String updated = proposedChanges.get(file);
            if (updated != null && !updated.equals(source)) {
                var parsed = parser.parse(updated);
                if (!parsed.isSuccessful() || parsed.getResult().isEmpty()) {
                    throw new IOException("Symbol remapping produced invalid Java in " + file
                        + ": " + parsed.getProblems());
                }
                CompilationUnit remapped = parsed.getResult().orElseThrow();
                LexicalPreservingPrinter.setup(remapped);
                compilationUnits.put(file, remapped);
                renderedAst.put(file, updated);
                sourceEditBases.remove(file);
                sourceEditClaims.remove(file);
            }
        }
        return changed;
    }

    public void remapJsonFiles(Map<String, String> keyMappings,
                               Map<String, String> pathSegmentMappings) throws IOException {
        remapJsonFiles(keyMappings, pathSegmentMappings, Map.of());
    }

    @Override
    public void remapJsonFiles(Map<String, String> keyMappings,
                               Map<String, String> pathSegmentMappings,
                               Map<Integer, Integer> packFormatMappings) throws IOException {
        List<Path> files;
        try (Stream<Path> paths = Files.walk(projectRoot)) {
            files = paths.filter(Files::isRegularFile).filter(path -> !excluded(path))
                .sorted().toList();
        }
        for (Path file : files) {
            String name = file.getFileName().toString();
            if (!name.endsWith(".json") && !name.equals("pack.mcmeta")) {
                continue;
            }
            String source = proposedChanges.getOrDefault(file,
                Files.readString(file, StandardCharsets.UTF_8));
            JsonNode parsed;
            try {
                parsed = JSON.readTree(source);
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                throw new IOException("Could not parse JSON resource " + file, e);
            }
            JsonNode mapped = remapJsonNode(parsed, keyMappings,
                name.equals("pack.mcmeta"), packFormatMappings, relative(file));
            String updated = JSON.writerWithDefaultPrettyPrinter().writeValueAsString(mapped)
                + (source.endsWith("\n") ? "\n" : "");
            if (!parsed.equals(mapped)) {
                proposedChanges.put(file, updated);
                record("json-symbol-mapping", file, 1,
                    "Remapped structured JSON keys and values", 0.9);
            }
        }
        migrateResourcePaths(pathSegmentMappings, "resource-path-mapping", 100);
    }

    public int migrateResourcePaths(Map<String, String> segmentMappings, String ruleId, int priority)
            throws IOException {
        List<Path> files;
        try (Stream<Path> paths = Files.walk(projectRoot)) {
            files = paths.filter(Files::isRegularFile).filter(path -> !excluded(path))
                .sorted().toList();
        }
        int moved = 0;
        for (Path source : files) {
            String originalRelative = relative(source);
            String updatedRelative = rewritePathSegments(originalRelative, segmentMappings);
            if (updatedRelative.equals(originalRelative)) {
                continue;
            }
            Path target = projectRoot.resolve(updatedRelative).normalize();
            if (!target.startsWith(projectRoot)) {
                throw new IOException("Resource path migration escaped project root: " + updatedRelative);
            }
            if (Files.exists(target) || proposedAssets.containsKey(target)) {
                conflicts.add(new ConflictRecord(originalRelative, 1, 1, "existing-resource",
                    ruleId, "existing-resource", target.toString(), source.toString()));
                continue;
            }
            byte[] content = proposedChanges.containsKey(source)
                ? proposedChanges.get(source).getBytes(StandardCharsets.UTF_8)
                : Files.readAllBytes(source);
            proposedAssets.put(target, content);
            deletions.add(source);
            record(ruleId, source, 1, "Move resource to " + updatedRelative, 0.95);
            moved++;
        }
        return moved;
    }

    public void collectAstChanges() {
        compilationUnits.forEach((file, unit) -> {
            try {
                String previousAst = renderedAst.getOrDefault(file,
                    Files.readString(file, StandardCharsets.UTF_8));
                String updated = renderAstChanges(previousAst, unit);
                if (!previousAst.equals(updated)) {
                    String proposed = proposedChanges.get(file);
                    if (proposed == null || proposed.equals(previousAst)) {
                        proposedChanges.put(file, updated);
                    } else {
                        List<String> previousLines = splitLines(previousAst);
                        List<String> newLines = splitLines(updated);
                        List<String> proposedLines = splitLines(proposed);
                        var patch = DiffUtils.diff(previousLines, newLines);
                        List<String> merged = DiffUtils.patch(proposedLines, patch);
                        String separator = previousAst.contains("\r\n") ? "\r\n" : "\n";
                        proposedChanges.put(file, String.join(separator, merged));
                    }
                }
                renderedAst.put(file, updated);
            } catch (IOException e) {
                throw new IllegalStateException("Could not read changed source: " + file, e);
            } catch (com.github.difflib.patch.PatchFailedException e) {
                throw new IllegalStateException("AST rule conflicts with an earlier rule's changes in " + file, e);
            }
        });
    }

    public void refreshJavaSources() throws IOException {
        for (Path file : javaFiles) {
            String source = proposedChanges.get(file);
            if (source == null) {
                continue;
            }
            var parsed = parser.parse(source);
            if (!parsed.isSuccessful() || parsed.getResult().isEmpty()) {
                throw new IOException("Could not reparse staged Java source " + file
                    + ": " + parsed.getProblems());
            }
            CompilationUnit refreshed = parsed.getResult().orElseThrow();
            LexicalPreservingPrinter.setup(refreshed);
            compilationUnits.put(file, refreshed);
            renderedAst.put(file, source);
            sourceEditBases.remove(file);
            sourceEditClaims.remove(file);
        }
    }

    private static String renderAstChanges(String original, CompilationUnit unit) {
        List<SourceEdit> edits = new ArrayList<>();
        unit.findAll(com.github.javaparser.ast.expr.SimpleName.class).forEach(name ->
            name.getRange().ifPresent(range -> {
                int start = sourceOffset(original, range.begin.line, range.begin.column);
                int end = sourceOffset(original, range.end.line, range.end.column + 1);
                if (start >= 0 && end <= original.length() && start <= end
                        && !original.substring(start, end).equals(name.getIdentifier())) {
                    edits.add(new SourceEdit(start, end, name.getIdentifier()));
                }
            }));
        unit.getImports().forEach(declaration -> declaration.getName().getRange().ifPresent(range -> {
            int start = sourceOffset(original, range.begin.line, range.begin.column);
            int end = sourceOffset(original, range.end.line, range.end.column + 1);
            if (start >= 0 && end <= original.length() && start <= end) {
                String current = declaration.getNameAsString();
                if (!original.substring(start, end).equals(current)) {
                    edits.add(new SourceEdit(start, end, current));
                }
            }
        }));
        if (edits.isEmpty()) {
            return LexicalPreservingPrinter.print(unit);
        }
        edits.sort(Comparator.comparingInt(SourceEdit::start).reversed());
        String updated = original;
        int previousStart = Integer.MAX_VALUE;
        for (SourceEdit edit : edits) {
            if (edit.end() > previousStart) {
                continue;
            }
            updated = updated.substring(0, edit.start()) + edit.replacement()
                + updated.substring(edit.end());
            previousStart = edit.start();
        }
        return updated;
    }

    private int mapMixinTargets(SymbolMappingTable table, MappingNamespace from,
                                MappingNamespace to, Path file, String source,
                                CompilationUnit unit, Map<String, String> importedTypes)
            throws IOException {
        int changed = 0;
        for (NormalAnnotationExpr annotation : unit.findAll(NormalAnnotationExpr.class)) {
            String annotationName = simpleName(annotation.getNameAsString());
            String mixinOwner = mixinOwner(annotation, unit, importedTypes, table, from, to);
            for (var pair : annotation.getPairs()) {
                String member = pair.getNameAsString();
                if (annotationName.equals("Mixin") && (member.equals("targets")
                        || member.equals("value"))) {
                    for (StringLiteralExpr literal : pair.getValue().findAll(StringLiteralExpr.class)) {
                        String mapped = mapMixinClassString(literal.asString(), table, from, to);
                        if (!mapped.equals(literal.asString())) {
                            changed += proposeRange(file, source, literal.getRange().orElse(null),
                                literal.toString(), new StringLiteralExpr(mapped).toString(),
                                "mixin-target", 120, 0.9) ? 1 : 0;
                        }
                    }
                } else if (annotationName.equals("Inject") && member.equals("method")
                        && mixinOwner != null) {
                    for (StringLiteralExpr literal : pair.getValue().findAll(StringLiteralExpr.class)) {
                        String mapped = mapMixinMethodString(literal.asString(), mixinOwner,
                            table, from, to);
                        if (!mapped.equals(literal.asString())) {
                            changed += proposeRange(file, source, literal.getRange().orElse(null),
                                literal.toString(), new StringLiteralExpr(mapped).toString(),
                                "mixin-method-target", 120, 0.9) ? 1 : 0;
                        }
                    }
                } else if (annotationName.equals("At") && member.equals("target")) {
                    for (StringLiteralExpr literal : pair.getValue().findAll(StringLiteralExpr.class)) {
                        String mapped = mapMixinTargetString(literal.asString(), table, from, to);
                        if (!mapped.equals(literal.asString())) {
                            changed += proposeRange(file, source, literal.getRange().orElse(null),
                                literal.toString(), new StringLiteralExpr(mapped).toString(),
                                "mixin-at-target", 120, 0.9) ? 1 : 0;
                        }
                    }
                }
            }
        }
        return changed;
    }

    private String mixinOwner(NormalAnnotationExpr annotation, CompilationUnit unit,
                              Map<String, String> importedTypes, SymbolMappingTable table,
                              MappingNamespace from, MappingNamespace to) {
        ClassOrInterfaceDeclaration mixin = annotation.findAncestor(ClassOrInterfaceDeclaration.class)
            .orElse(null);
        if (mixin == null) {
            return null;
        }
        for (AnnotationExpr classAnnotation : mixin.getAnnotations()) {
            if (!simpleName(classAnnotation.getNameAsString()).equals("Mixin")) {
                continue;
            }
            List<ClassExpr> targets = classAnnotation.findAll(ClassExpr.class);
            if (!targets.isEmpty()) {
                return resolveTypeName(targets.get(0).getType().asString(), unit, importedTypes);
            }
            for (StringLiteralExpr literal : classAnnotation.findAll(StringLiteralExpr.class)) {
                String candidate = literal.asString();
                if (candidate.startsWith("L") && candidate.endsWith(";")) {
                    return candidate.substring(1, candidate.length() - 1);
                }
                return candidate.replace('.', '/');
            }
        }
        return enclosingOwner(annotation, unit, importedTypes);
    }

    private String mapMixinClassString(String value, SymbolMappingTable table,
                                       MappingNamespace from, MappingNamespace to) {
        String oldClass;
        boolean descriptor = value.startsWith("L") && value.endsWith(";");
        if (descriptor) {
            oldClass = value.substring(1, value.length() - 1);
        } else {
            oldClass = value.replace('.', '/');
        }
        Optional<String> mapped = table.mapClass(oldClass, from, to);
        if (mapped.isEmpty()) {
            return value;
        }
        String newClass = mapped.get().replace('.', '/');
        return descriptor ? "L" + newClass + ";" : newClass.replace('/', '.');
    }

    private String mapMixinMethodString(String value, String owner, SymbolMappingTable table,
                                        MappingNamespace from, MappingNamespace to) {
        Matcher matcher = Pattern.compile("^([^(:]+)(\\(.*)$").matcher(value);
        String name = matcher.matches() ? matcher.group(1) : value;
        String descriptor = matcher.matches() ? matcher.group(2) : null;
        Optional<SymbolMappingTable.MethodSymbol> mapped = table.mapMethodByOwnerAndName(
            owner, name, descriptor, from, to);
        if (mapped.isEmpty()) {
            return value;
        }
        return mapped.get().name() + (descriptor == null ? ""
            : mapDescriptor(mapped.get().descriptor(), table, from, to));
    }

    private String mapMixinTargetString(String value, SymbolMappingTable table,
                                        MappingNamespace from, MappingNamespace to) {
        Matcher method = MIXIN_METHOD_TARGET.matcher(value);
        if (method.matches()) {
            String owner = method.group(1);
            String oldName = method.group(2);
            String descriptor = method.group(3);
            String mappedOwner = table.mapClass(owner, from, to)
                .map(mapped -> mapped.replace('.', '/')).orElse(owner);
            Optional<SymbolMappingTable.MethodSymbol> mapped = table.mapMethodByOwnerAndName(
                owner, oldName, descriptor, from, to);
            String mappedName = mapped.map(SymbolMappingTable.MethodSymbol::name).orElse(oldName);
            String mappedDescriptor = mapped.map(SymbolMappingTable.MethodSymbol::descriptor)
                .orElse(descriptor);
            return "L" + mappedOwner + ";" + mappedName
                + mapDescriptor(mappedDescriptor, table, from, to);
        }
        Matcher field = MIXIN_FIELD_TARGET.matcher(value);
        if (field.matches()) {
            String owner = field.group(1);
            String oldName = field.group(2);
            String descriptor = field.group(3);
            String mappedOwner = table.mapClass(owner, from, to)
                .map(mapped -> mapped.replace('.', '/')).orElse(owner);
            Optional<SymbolMappingTable.FieldSymbol> mapped = table.mapFieldByOwnerAndName(
                owner, oldName, descriptor, from, to);
            String mappedName = mapped.map(SymbolMappingTable.FieldSymbol::name).orElse(oldName);
            String mappedDescriptor = mapped.map(SymbolMappingTable.FieldSymbol::descriptor)
                .orElse(descriptor);
            return "L" + mappedOwner + ";" + mappedName + ":"
                + mapDescriptor(mappedDescriptor, table, from, to);
        }
        if (value.startsWith("L") && value.endsWith(";")) {
            return mapMixinClassString(value, table, from, to);
        }
        return value;
    }

    private static String mapDescriptor(String descriptor, SymbolMappingTable table,
                                        MappingNamespace from, MappingNamespace to) {
        Matcher matcher = DESCRIPTOR_CLASS.matcher(descriptor);
        StringBuffer mapped = new StringBuffer();
        while (matcher.find()) {
            String className = table.mapClass(matcher.group(1), from, to).orElse(matcher.group(1));
            matcher.appendReplacement(mapped, Matcher.quoteReplacement("L" + className + ";"));
        }
        matcher.appendTail(mapped);
        return mapped.toString();
    }

    private boolean proposeRange(Path file, String source, com.github.javaparser.Range range,
                                 String expected, String replacement, String ruleId,
                                 int priority, double confidence) throws IOException {
        if (range == null) {
            return false;
        }
        int start = sourceOffset(source, range.begin.line, range.begin.column);
        int end = sourceOffset(source, range.end.line, range.end.column + 1);
        if (start < 0 || end > source.length() || end < start
                || !source.substring(start, end).equals(expected)) {
            return false;
        }
        return proposeSourceEdit(file, start, end, expected, replacement,
            ruleId, priority, confidence);
    }

    private boolean proposeIdentifierInNode(Path file, String source, Node node, String expected,
                                            String replacement, String ruleId, int priority,
                                            double confidence) throws IOException {
        com.github.javaparser.Range range = node.getRange().orElse(null);
        if (range == null) {
            return false;
        }
        int start = sourceOffset(source, range.begin.line, range.begin.column);
        int end = sourceOffset(source, range.end.line, range.end.column + 1);
        if (start < 0 || end > source.length() || end < start) {
            return false;
        }
        int tokenStart = source.lastIndexOf(expected, end - expected.length());
        if (tokenStart < start || tokenStart + expected.length() > end) {
            return false;
        }
        return proposeSourceEdit(file, tokenStart, tokenStart + expected.length(), expected,
            replacement, ruleId, priority, confidence);
    }

    private String resolveOwner(Expression scope, Node location, CompilationUnit unit,
                                Map<String, String> importedTypes) {
        if (scope == null || scope.isThisExpr() || scope.isSuperExpr()) {
            return enclosingOwner(location, unit, importedTypes);
        }
        String name = scope.toString();
        if (scope.isNameExpr()) {
            String simple = scope.asNameExpr().getNameAsString();
            Optional<String> variableType = variableType(simple, location, unit);
            if (variableType.isPresent()) {
                return resolveTypeName(variableType.get(), unit, importedTypes);
            }
            if (importedTypes.containsKey(simple)) {
                return importedTypes.get(simple).replace('.', '/');
            }
            if (unit.findAll(ClassOrInterfaceDeclaration.class).stream()
                    .anyMatch(type -> type.getNameAsString().equals(simple))) {
                return enclosingOwnerForName(simple, unit);
            }
        }
        if (scope.isFieldAccessExpr()) {
            return resolveOwner(scope.asFieldAccessExpr().getScope(), location, unit, importedTypes);
        }
        if (scope.isClassExpr()) {
            return resolveTypeName(scope.asClassExpr().getType().asString(), unit, importedTypes);
        }
        return resolveTypeName(name, unit, importedTypes);
    }

    private Optional<String> variableType(String name, Node location, CompilationUnit unit) {
        MethodDeclaration method = location.findAncestor(MethodDeclaration.class).orElse(null);
        if (method != null) {
            for (Parameter parameter : method.getParameters()) {
                if (parameter.getNameAsString().equals(name)) {
                    return Optional.of(parameter.getType().asString());
                }
            }
            VariableDeclarator nearest = null;
            for (VariableDeclarator variable : method.findAll(VariableDeclarator.class)) {
                if (variable.getNameAsString().equals(name) && occursBefore(variable, location)) {
                    nearest = variable;
                }
            }
            if (nearest != null) {
                return Optional.of(nearest.getType().asString());
            }
        }
        ClassOrInterfaceDeclaration owner = location.findAncestor(ClassOrInterfaceDeclaration.class)
            .orElse(null);
        if (owner != null) {
            for (VariableDeclarator variable : owner.findAll(VariableDeclarator.class)) {
                if (variable.getNameAsString().equals(name)
                        && variable.findAncestor(ClassOrInterfaceDeclaration.class).orElse(null) == owner
                        && variable.findAncestor(MethodDeclaration.class).isEmpty()) {
                    return Optional.of(variable.getType().asString());
                }
            }
        }
        return Optional.empty();
    }

    private static boolean occursBefore(Node candidate, Node location) {
        com.github.javaparser.Range candidateRange = candidate.getRange().orElse(null);
        com.github.javaparser.Range locationRange = location.getRange().orElse(null);
        if (candidateRange == null || locationRange == null) {
            return false;
        }
        return candidateRange.begin.line < locationRange.begin.line
            || (candidateRange.begin.line == locationRange.begin.line
                && candidateRange.begin.column <= locationRange.begin.column);
    }

    private String resolveTypeName(String typeName, CompilationUnit unit,
                                   Map<String, String> importedTypes) {
        String cleanName = typeName.replace("[]", "");
        int generic = cleanName.indexOf('<');
        if (generic >= 0) {
            cleanName = cleanName.substring(0, generic);
        }
        if (cleanName.contains(".")) {
            return cleanName.replace('.', '/');
        }
        if (importedTypes.containsKey(cleanName)) {
            return importedTypes.get(cleanName).replace('.', '/');
        }
        for (var declaration : unit.getImports()) {
            if (!declaration.isStatic() && !declaration.isAsterisk()
                    && simpleName(declaration.getNameAsString()).equals(cleanName)) {
                return declaration.getNameAsString().replace('.', '/');
            }
        }
        for (ClassOrInterfaceDeclaration declaration : unit.findAll(ClassOrInterfaceDeclaration.class)) {
            if (declaration.getNameAsString().equals(cleanName)) {
                return enclosingOwnerForName(cleanName, unit);
            }
        }
        return cleanName;
    }

    private String enclosingOwner(Node location, CompilationUnit unit,
                                  Map<String, String> importedTypes) {
        ClassOrInterfaceDeclaration declaration = location.findAncestor(ClassOrInterfaceDeclaration.class)
            .orElse(null);
        if (declaration == null) {
            return null;
        }
        return resolveTypeName(declaration.getNameAsString(), unit, importedTypes);
    }

    private String enclosingOwnerForName(String name, CompilationUnit unit) {
        String packageName = unit.getPackageDeclaration()
            .map(declaration -> declaration.getNameAsString().replace('.', '/') + "/")
            .orElse("");
        return packageName + name;
    }

    private JsonNode remapJsonNode(JsonNode node, Map<String, String> keyMappings,
                                   boolean packMetadata,
                                   Map<Integer, Integer> packFormatMappings,
                                   String fileName) {
        if (node.isObject()) {
            ObjectNode mapped = JSON.createObjectNode();
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            Map<String, String> sourceKeys = new LinkedHashMap<>();
            node.fieldNames().forEachRemaining(key ->
                sourceKeys.put(keyMappings.getOrDefault(key, key), key));
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> field = fields.next();
                String key = field.getKey();
                String targetKey = keyMappings.getOrDefault(key, key);
                if (!targetKey.equals(key) && node.has(targetKey)) {
                    conflicts.add(new ConflictRecord(fileName, 1, 1, targetKey,
                        "json-key-mapping", targetKey, targetKey, key));
                    continue;
                }
                JsonNode value = field.getValue();
                if (packMetadata && key.equals("pack_format") && value.canConvertToInt()) {
                    int oldFormat = value.intValue();
                    int newFormat = packFormatMappings.getOrDefault(oldFormat, oldFormat);
                    value = JSON.getNodeFactory().numberNode(newFormat);
                    if (oldFormat != newFormat) {
                        translations.add(new SymbolTranslation(fileName, 1,
                            Integer.toString(oldFormat), Integer.toString(newFormat),
                            "pack-format-mapping", 1.0));
                    }
                } else {
                    value = remapJsonNode(value, keyMappings, packMetadata,
                        packFormatMappings, fileName);
                }
                if (mapped.has(targetKey)) {
                    String winner = sourceKeys.getOrDefault(targetKey, key);
                    conflicts.add(new ConflictRecord(fileName, 1, 1, winner,
                        "json-key-mapping", winner, targetKey, key));
                    continue;
                }
                mapped.set(targetKey, value);
                if (!targetKey.equals(key)) {
                    translations.add(new SymbolTranslation(fileName, 1, key, targetKey,
                        "json-key-mapping", 0.9));
                }
            }
            return mapped;
        }
        if (node.isArray()) {
            var mapped = JSON.createArrayNode();
            for (JsonNode child : node) {
                mapped.add(remapJsonNode(child, keyMappings, packMetadata,
                    packFormatMappings, fileName));
            }
            return mapped;
        }
        return node;
    }

    private static String rewritePathSegments(String path, Map<String, String> mappings) {
        String[] segments = path.split("/");
        List<Map.Entry<String, String>> entries = mappings.entrySet().stream()
            .sorted(Comparator.<Map.Entry<String, String>>comparingInt(entry ->
                entry.getKey().split("/").length).reversed()
                .thenComparing(Map.Entry::getKey))
            .toList();
        for (Map.Entry<String, String> entry : entries) {
            String[] from = entry.getKey().split("/");
            String[] to = entry.getValue().split("/");
            for (int start = 0; start <= segments.length - from.length; start++) {
                boolean matches = true;
                for (int offset = 0; offset < from.length; offset++) {
                    if (!segments[start + offset].equals(from[offset])) {
                        matches = false;
                        break;
                    }
                }
                if (matches) {
                    String[] updated = new String[segments.length - from.length + to.length];
                    System.arraycopy(segments, 0, updated, 0, start);
                    System.arraycopy(to, 0, updated, start, to.length);
                    System.arraycopy(segments, start + from.length, updated,
                        start + to.length, segments.length - start - from.length);
                    segments = updated;
                    start += to.length - 1;
                }
            }
        }
        return String.join("/", segments);
    }

    private static int lineNumber(String source, int offset) {
        int line = 1;
        for (int index = 0; index < Math.min(offset, source.length()); index++) {
            if (source.charAt(index) == '\n') {
                line++;
            }
        }
        return line;
    }

    private static String applyClaims(String source, List<SourceEditClaim> claims) {
        List<SourceEditClaim> ordered = claims.stream()
            .sorted(Comparator.comparingInt(SourceEditClaim::start).reversed()).toList();
        String updated = source;
        for (SourceEditClaim claim : ordered) {
            updated = updated.substring(0, claim.start()) + claim.replacement()
                + updated.substring(claim.end());
        }
        return updated;
    }

    private static String simpleName(String name) {
        int separator = Math.max(name.lastIndexOf('/'), name.lastIndexOf('.'));
        return name.substring(separator + 1);
    }

    private static int sourceOffset(String source, int line, int column) {
        int offset = 0;
        for (int currentLine = 1; currentLine < line && offset < source.length(); currentLine++) {
            int newline = source.indexOf('\n', offset);
            if (newline < 0) {
                return source.length();
            }
            offset = newline + 1;
        }
        return Math.min(source.length(), offset + column - 1);
    }

    private String relative(Path file) {
        return projectRoot.relativize(file.toAbsolutePath().normalize()).toString().replace('\\', '/');
    }

    private static int lineOffset(String source, int line) {
        int offset = 0;
        for (int current = 1; current < line && offset < source.length(); current++) {
            int newline = source.indexOf('\n', offset);
            if (newline < 0) {
                return source.length();
            }

            offset = newline + 1;
        }
        return offset;
    }

    private static List<String> splitLines(String source) {
        return new ArrayList<>(java.util.Arrays.asList(source.split("\\R", -1)));
    }

    private record SourceEdit(int start, int end, String replacement) { }

    private record SourceEditClaim(int start, int end, String replacement, String ruleId,
                                   int priority, SymbolTranslation translation) { }

    private record TodoMarker(int sourceLine, String comment, int resultIndex) { }
}
