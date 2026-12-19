package dev.moddersdream.port.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.AnnotationDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.EnumDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.RecordDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.ClassExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.NormalAnnotationExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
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
import java.util.HashSet;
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
    private List<MigrationGraph.StateHop> namespaceHops = List.of();
    private final JavaParser parser = new JavaParser(new ParserConfiguration()
        .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21));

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
            this.javaFiles = paths.filter(path -> !Files.isSymbolicLink(path))
                .filter(Files::isRegularFile)
                .filter(path -> path.toString().endsWith(".java"))
                .filter(path -> !excluded(path))
                .filter(this::isRealPathInsideRoot)
                .sorted()
                .toList();
        }
    }

    private boolean isRealPathInsideRoot(Path path) {
        try {
            return path.toRealPath().startsWith(projectRoot);
        } catch (IOException e) {
            return false;
        }
    }

    @Override
    public boolean excluded(Path path) {
        Path absolute = path.toAbsolutePath().normalize();
        if (excludedDirectory != null && absolute.startsWith(excludedDirectory)) {
            return true;
        }
        if (!absolute.startsWith(projectRoot)) {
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

    @Override
    public void delete(Path file) {
        Path normalized = file.toAbsolutePath().normalize();
        if (!normalized.startsWith(projectRoot)) {
            throw new IllegalArgumentException("Deletion target escapes project root: " + file);
        }
        deletions.add(normalized);
    }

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
        Path normalized = file.toAbsolutePath().normalize();
        CompilationUnit cached = compilationUnits.get(normalized);
        if (cached != null) {
            return cached;
        }
        String staged = proposedChanges.get(normalized);
        var parsed = staged != null ? parser.parse(staged) : parser.parse(normalized);
        if (!parsed.isSuccessful() || parsed.getResult().isEmpty()) {
            throw new IOException("Could not parse Java source " + file + ": " + parsed.getProblems());
        }
        CompilationUnit unit = parsed.getResult().orElseThrow();
        LexicalPreservingPrinter.setup(unit);
        compilationUnits.put(normalized, unit);
        return unit;
    }

    @Override
    public void record(String ruleId, Path file, int line, String summary, double confidence) {
        results.add(new RuleResult(ruleId, relative(file), line, summary, confidence));
    }

    @Override
    public void flag(Path file, int line, String todo, double confidence) {
        Path normalized = file.toAbsolutePath().normalize();
        String fileName = normalized.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
        if (fileName.endsWith(".json") || fileName.endsWith(".mcmeta")) {
            String rel = relative(normalized);
            boolean exists = todos.stream().anyMatch(existing -> existing.file().equals(rel)
                && existing.line() == Math.max(1, line) && existing.summary().equals(todo));
            if (!exists) {
                todos.add(new RuleResult("manual-review", rel, Math.max(1, line), todo, confidence));
            }
            return;
        }
        String commentPrefix = (fileName.endsWith(".toml") || fileName.endsWith(".properties")
                || fileName.endsWith(".yml") || fileName.endsWith(".yaml"))
            ? "# TODO(ModdersDream): "
            : "// TODO(ModdersDream): ";
        String marker = commentPrefix + todo;
        List<TodoMarker> markers = todoMarkers.computeIfAbsent(normalized, ignored -> new ArrayList<>());
        if (markers.stream().anyMatch(existing -> existing.sourceLine() == line
                && existing.comment().equals(marker))) {
            return;
        }
        collectAstChanges();
        try {
            String updated = proposedChanges.getOrDefault(normalized,
                Files.readString(normalized, StandardCharsets.UTF_8));
            int priorAtOrBefore = (int) markers.stream()
                .filter(existing -> existing.sourceLine() <= line).count();
            int actualLine = Math.max(1, line + priorAtOrBefore);
            if (hasPrecedingMarker(updated, actualLine, marker)) {
                return;
            }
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
            sourceEditBases.remove(normalized);
            sourceEditClaims.remove(normalized);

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

    private static boolean hasPrecedingMarker(String source, int line, String marker) {
        if (line <= 1) {
            return false;
        }
        List<String> lines = splitLines(source);
        int previousIndex = line - 2;
        if (previousIndex < 0 || previousIndex >= lines.size()) {
            return false;
        }
        return lines.get(previousIndex).trim().equals(marker);
    }

    public List<RuleResult> results() { return List.copyOf(results); }
    public List<RuleResult> todos() { return List.copyOf(todos); }
    public List<ConflictRecord> conflicts() { return List.copyOf(conflicts); }
    public List<SymbolTranslation> translations() { return List.copyOf(translations); }
    public List<MigrationGraph.Hop> versionHops() { return versionHops; }
    public List<MigrationGraph.StateHop> namespaceHops() { return namespaceHops; }

    public void setVersionHops(List<MigrationGraph.Hop> hops) {
        versionHops = List.copyOf(hops);
    }

    public void setNamespaceHops(List<MigrationGraph.StateHop> hops) {
        namespaceHops = List.copyOf(hops);
    }

    public int applySymbolMappings(SymbolMappingTable table, MappingNamespace from,
                                   MappingNamespace to) throws IOException {
        return applySymbolMappings(table, from, to, 100);
    }

    public int applySymbolMappings(SymbolMappingTable table, MappingNamespace from,
                                   MappingNamespace to, int basePriority) throws IOException {
        int ctorPriority = basePriority + 10;
        int mixinPriority = basePriority + 20;
        int changed = 0;
        for (Path file : javaFiles) {
            CompilationUnit unit = compilationUnit(file);
            String source = proposedChanges.getOrDefault(file,
                Files.readString(file, StandardCharsets.UTF_8));
            Map<String, String> constructorOwnerReplacements = new LinkedHashMap<>();
            for (int pass = 0; pass < 8; pass++) {
                String passSource = source;
                Map<String, String> passImports = collectNonStaticImports(unit);
                List<ObjectCreationExpr> creations = new ArrayList<>(unit.findAll(ObjectCreationExpr.class));
                creations.sort(Comparator.comparingInt(node -> node.getRange()
                    .map(r -> sourceOffset(passSource, r.end.line, r.end.column + 1)
                        - sourceOffset(passSource, r.begin.line, r.begin.column))
                    .orElse(Integer.MAX_VALUE)));
                List<int[]> claimedRanges = new ArrayList<>();
                boolean remappedAny = false;
                for (ObjectCreationExpr creation : creations) {
                    if (creation.getScope().isPresent() || creation.getAnonymousClassBody().isPresent()) {
                        continue;
                    }
                    com.github.javaparser.Range range = creation.getRange().orElse(null);
                    if (range == null) {
                        continue;
                    }
                    int start = sourceOffset(source, range.begin.line, range.begin.column);
                    int end = sourceOffset(source, range.end.line, range.end.column + 1);
                    if (start < 0 || end > source.length() || end < start) {
                        continue;
                    }
                    if (overlapsAny(claimedRanges, start, end)) {
                        continue;
                    }
                    String owner = resolveTypeName(creation.getType().asString(), unit, passImports);
                    Optional<SymbolMappingTable.MethodSymbol> mapped = table.mapMethodByOwnerAndArity(
                        owner, "<init>", creation.getArguments().size(), from, to);
                    if (mapped.isEmpty() || mapped.get().name().equals("<init>")) {
                        continue;
                    }
                    String expected = source.substring(start, end);
                    int openParen = expected.indexOf('(');
                    int closeParen = expected.lastIndexOf(')');
                    if (openParen < 0 || closeParen < openParen) {
                        continue;
                    }
                    String argsText = expected.substring(openParen + 1, closeParen);
                    String replacement = simpleName(mapped.get().owner()) + "." + mapped.get().name()
                        + "(" + argsText + ")";
                    if (proposeSourceEdit(file, start, end, expected, replacement,
                            "symbol-constructor", ctorPriority, 0.95)) {
                        claimedRanges.add(new int[] {start, end});
                        changed++;
                        remappedAny = true;
                        String qualifiedSourceOwner = owner.contains("/")
                            ? owner.replace('/', '.')
                            : passImports.getOrDefault(owner, owner);
                        String qualifiedTargetOwner = mapped.get().owner().replace('/', '.');
                        if (!qualifiedSourceOwner.equals(qualifiedTargetOwner)) {
                            constructorOwnerReplacements.put(qualifiedSourceOwner, qualifiedTargetOwner);
                        }
                    }
                }
                if (!remappedAny) {
                    break;
                }
                String updatedAfterCtor = proposedChanges.get(file);
                if (updatedAfterCtor == null || updatedAfterCtor.equals(source)) {
                    break;
                }
                source = updatedAfterCtor;
                unit = parseAndStageUnit(file, source);
            }

            Map<String, String> importedTypes = new LinkedHashMap<>();
            Map<String, String> staticImportedMembers = new LinkedHashMap<>();
            List<String> staticWildcardOwners = new ArrayList<>();
            Set<String> allNonStaticImports = new HashSet<>();
            for (var declaration : unit.getImports()) {
                if (!declaration.isStatic()) {
                    allNonStaticImports.add(declaration.getNameAsString());
                }
            }

            for (var declaration : unit.getImports()) {
                String oldName = declaration.getNameAsString();
                if (declaration.isStatic()) {
                    if (declaration.isAsterisk()) {
                        String oldOwner = oldName.endsWith(".*")
                            ? oldName.substring(0, oldName.length() - 2) : oldName;
                        importedTypes.put(simpleName(oldOwner), oldOwner);
                        staticWildcardOwners.add(oldOwner.replace('.', '/'));
                        Optional<String> mappedOwner = table.mapClass(oldOwner, from, to);
                        if (mappedOwner.isEmpty()) {
                            mappedOwner = table.mapPackage(oldOwner, from, to);
                        }
                        if (mappedOwner.isPresent()) {
                            changed += proposeRange(file, source,
                                declaration.getName().getRange().orElse(null), oldOwner,
                                mappedOwner.get().replace('/', '.').replace('$', '.'),
                                "symbol-static-import", basePriority, 0.95) ? 1 : 0;
                        }
                    } else {
                        int separator = oldName.lastIndexOf('.');
                        if (separator <= 0) {
                            continue;
                        }
                        String oldOwner = oldName.substring(0, separator);
                        String oldMember = oldName.substring(separator + 1);
                        importedTypes.put(simpleName(oldOwner), oldOwner);
                        staticImportedMembers.put(oldMember, oldOwner.replace('.', '/'));
                        String newMember = table.mapFieldByOwnerAndName(oldOwner, oldMember,
                            null, from, to).map(SymbolMappingTable.FieldSymbol::name)
                            .orElseGet(() -> table.mapMethodByOwnerAndName(oldOwner, oldMember,
                                null, from, to).map(SymbolMappingTable.MethodSymbol::name)
                                .orElse(oldMember));
                        String newOwner = table.mapClass(oldOwner, from, to).orElse(oldOwner);
                        String replacement = newOwner.replace('/', '.').replace('$', '.') + "." + newMember;
                        if (!replacement.equals(oldName)) {
                            changed += proposeRange(file, source,
                                declaration.getName().getRange().orElse(null), oldName,
                                replacement, "symbol-static-import", basePriority, 0.95) ? 1 : 0;
                        }
                    }
                    continue;
                }
                importedTypes.put(simpleName(oldName), oldName);
                Optional<String> mapped = table.mapClass(oldName, from, to);
                if (mapped.isEmpty() && declaration.isAsterisk()) {
                    mapped = table.mapPackage(oldName, from, to);
                }
                if (mapped.isEmpty() && constructorOwnerReplacements.containsKey(oldName)) {
                    String replacementOwner = constructorOwnerReplacements.get(oldName);
                    if (!allNonStaticImports.contains(replacementOwner)
                            && !isTypeReferenced(unit, simpleName(oldName))) {
                        mapped = Optional.of(replacementOwner);
                    }
                }
                if (mapped.isEmpty()) {
                    continue;
                }
                String replacement = mapped.get().replace('/', '.').replace('$', '.');
                changed += proposeRange(file, source, declaration.getName().getRange().orElse(null),
                    oldName, replacement, "symbol-class", basePriority, 1.0) ? 1 : 0;
            }

            Set<String> localDeclaredTypes = collectLocalDeclaredTypes(unit);
            for (ClassOrInterfaceType type : unit.findAll(ClassOrInterfaceType.class)) {
                if (isScopeOfAnotherType(type)) {
                    continue;
                }
                if (type.getScope().isPresent()) {
                    String fullName = qualifiedTypeName(type);
                    Optional<String> mapped = table.mapClass(fullName, from, to);
                    if (mapped.isPresent()) {
                        com.github.javaparser.Range scopeBegin = type.getScope().get().getRange().orElse(null);
                        com.github.javaparser.Range nameEnd = type.getName().getRange().orElse(null);
                        if (scopeBegin != null && nameEnd != null) {
                            int start = sourceOffset(source, scopeBegin.begin.line, scopeBegin.begin.column);
                            int end = sourceOffset(source, nameEnd.end.line, nameEnd.end.column + 1);
                            if (start >= 0 && end <= source.length() && end >= start) {
                                String expected = source.substring(start, end);
                                String replacement = mapped.get().replace('/', '.').replace('$', '.');
                                if (!expected.equals(replacement)) {
                                    changed += proposeSourceEdit(file, start, end, expected, replacement,
                                        "symbol-class", basePriority, 0.95) ? 1 : 0;
                                    continue;
                                }
                            }
                        }
                    }
                }
                String oldName = type.getNameAsString();
                String qualified = importedTypes.get(oldName);
                if (qualified == null && type.getScope().isEmpty() && localDeclaredTypes.contains(oldName)) {
                    continue;
                }
                Optional<String> mapped = qualified == null
                    ? table.mapSimpleClassName(oldName, from, to)
                    : table.mapClass(qualified, from, to).or(() -> Optional.of(qualified));
                if (mapped.isPresent()) {
                    String replacement = simpleName(mapped.get().replace('.', '/')).replace('$', '.');
                    changed += proposeRange(file, source, type.getName().getRange().orElse(null),
                        oldName, replacement, "symbol-class", basePriority, 0.95) ? 1 : 0;
                }
            }

            for (ClassOrInterfaceDeclaration declaration : unit.findAll(ClassOrInterfaceDeclaration.class)) {
                String oldName = declaration.getNameAsString();
                String owner = enclosingOwnerForName(oldName, unit);
                Optional<String> mapped = table.mapClass(owner, from, to);
                if (mapped.isPresent()) {
                    String replacement = simpleName(mapped.get().replace('.', '/')).replace('$', '.');
                    changed += proposeRange(file, source, declaration.getName().getRange().orElse(null),
                        oldName, replacement, "symbol-class", basePriority, 0.95) ? 1 : 0;
                }
            }

            for (MethodDeclaration declaration : unit.findAll(MethodDeclaration.class)) {
                Optional<SymbolMappingTable.MethodSymbol> mapped = Optional.empty();
                for (String owner : enclosingOwners(declaration, unit, importedTypes)) {
                    mapped = table.mapMethodByOwnerAndArity(
                        owner, declaration.getNameAsString(), declaration.getParameters().size(), from, to);
                    if (mapped.isEmpty()) {
                        mapped = table.mapMethodByOwnerAndName(
                            owner, declaration.getNameAsString(), null, from, to);
                    }
                    if (mapped.isPresent()) {
                        break;
                    }
                }
                if (mapped.isPresent()) {
                    changed += proposeRange(file, source, declaration.getName().getRange().orElse(null),
                        declaration.getNameAsString(), mapped.get().name(),
                        "symbol-method", basePriority, 0.9) ? 1 : 0;
                }
            }

            for (MethodCallExpr call : unit.findAll(MethodCallExpr.class)) {
                String owner = resolveOwner(call.getScope().orElse(null), call, unit, importedTypes);
                if (owner == null && call.getScope().isEmpty()) {
                    owner = staticImportedMembers.get(call.getNameAsString());
                }
                if (owner == null) {
                    owner = enclosingOwner(call, unit, importedTypes);
                }
                if (owner == null) {
                    continue;
                }
                Optional<SymbolMappingTable.MethodSymbol> mapped = table.mapMethodByOwnerAndArity(
                    owner, call.getNameAsString(), call.getArguments().size(), from, to);
                if (mapped.isEmpty()) {
                    mapped = table.mapMethodByOwnerAndName(
                        owner, call.getNameAsString(), null, from, to);
                }
                if (mapped.isEmpty() && (call.getScope().isEmpty()
                        || call.getScope().get().isThisExpr() || call.getScope().get().isSuperExpr())) {
                    for (String candidateOwner : enclosingOwners(call, unit, importedTypes)) {
                        if (candidateOwner.equals(owner)) {
                            continue;
                        }
                        mapped = table.mapMethodByOwnerAndArity(
                            candidateOwner, call.getNameAsString(), call.getArguments().size(), from, to);
                        if (mapped.isEmpty()) {
                            mapped = table.mapMethodByOwnerAndName(
                                candidateOwner, call.getNameAsString(), null, from, to);
                        }
                        if (mapped.isPresent()) {
                            break;
                        }
                    }
                }
                if (mapped.isEmpty() && call.getScope().isEmpty()) {
                    for (String wildcardOwner : staticWildcardOwners) {
                        mapped = table.mapMethodByOwnerAndArity(
                            wildcardOwner, call.getNameAsString(), call.getArguments().size(), from, to);
                        if (mapped.isEmpty()) {
                            mapped = table.mapMethodByOwnerAndName(
                                wildcardOwner, call.getNameAsString(), null, from, to);
                        }
                        if (mapped.isPresent()) {
                            break;
                        }
                    }
                }
                if (mapped.isPresent()) {
                    if (mapped.get().name().equals("<init>")) {
                        com.github.javaparser.Range range = call.getRange().orElse(null);
                        if (range == null) {
                            continue;
                        }
                        int start = sourceOffset(source, range.begin.line, range.begin.column);
                        int end = sourceOffset(source, range.end.line, range.end.column + 1);
                        if (start < 0 || end > source.length() || end < start) {
                            continue;
                        }
                        String expected = source.substring(start, end);
                        int openParen = expected.indexOf('(');
                        int closeParen = expected.lastIndexOf(')');
                        if (openParen < 0 || closeParen < openParen) {
                            continue;
                        }
                        String argsText = expected.substring(openParen + 1, closeParen);
                        String replacement = "new " + simpleName(mapped.get().owner())
                            + "(" + argsText + ")";
                        changed += proposeSourceEdit(file, start, end, expected, replacement,
                            "symbol-constructor", ctorPriority, 0.95) ? 1 : 0;
                    } else {
                        changed += proposeRange(file, source, call.getName().getRange().orElse(null),
                            call.getNameAsString(), mapped.get().name(), "symbol-method", basePriority, 0.9) ? 1 : 0;
                    }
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
                        "symbol-method", basePriority, 0.9) ? 1 : 0;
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
                        access.getNameAsString(), mapped.get().name(), "symbol-field", basePriority, 0.9) ? 1 : 0;
                }
            }

            for (NameExpr name : unit.findAll(NameExpr.class)) {
                if (variableType(name.getNameAsString(), name, unit).isPresent()) {
                    continue;
                }
                String symbolName = name.getNameAsString();
                if (isStaticClassReceiver(name)) {
                    String qualified = importedTypes.get(symbolName);
                    if (qualified != null || !localDeclaredTypes.contains(symbolName)) {
                        Optional<String> mappedClass = qualified != null
                            ? table.mapClass(qualified, from, to)
                            : table.mapSimpleClassName(symbolName, from, to);
                        if (mappedClass.isPresent()) {
                            String replacement = simpleName(mappedClass.get().replace('.', '/')).replace('$', '.');
                            if (!replacement.equals(symbolName)) {
                                changed += proposeRange(file, source, name.getName().getRange().orElse(null),
                                    symbolName, replacement, "symbol-class", basePriority, 0.95) ? 1 : 0;
                                continue;
                            }
                        }
                    }
                }
                Optional<SymbolMappingTable.FieldSymbol> mapped = Optional.empty();
                String staticOwner = staticImportedMembers.get(symbolName);
                if (staticOwner != null) {
                    mapped = table.mapFieldByOwnerAndName(staticOwner, symbolName, null, from, to);
                }
                if (mapped.isEmpty()) {
                    for (String wildcardOwner : staticWildcardOwners) {
                        mapped = table.mapFieldByOwnerAndName(wildcardOwner, symbolName, null, from, to);
                        if (mapped.isPresent()) {
                            break;
                        }
                    }
                }
                if (mapped.isEmpty()) {
                    String owner = enclosingOwner(name, unit, importedTypes);
                    if (owner != null) {
                        mapped = table.mapFieldByOwnerAndName(owner, symbolName, null, from, to);
                    }
                }
                if (mapped.isPresent()) {
                    changed += proposeRange(file, source, name.getName().getRange().orElse(null),
                        symbolName, mapped.get().name(), "symbol-field", basePriority, 0.85) ? 1 : 0;
                }
            }

            changed += mapMixinTargets(table, from, to, file, source, unit, importedTypes, mixinPriority);
            String updated = proposedChanges.get(file);
            if (updated != null && !updated.equals(source)) {
                parseAndStageUnit(file, updated);
            }
        }
        return changed;
    }

    private CompilationUnit parseAndStageUnit(Path file, String updated) throws IOException {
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
        return remapped;
    }

    private static Map<String, String> collectNonStaticImports(CompilationUnit unit) {
        Map<String, String> imported = new LinkedHashMap<>();
        for (var declaration : unit.getImports()) {
            if (!declaration.isStatic()) {
                String name = declaration.getNameAsString();
                imported.put(simpleName(name), name);
            }
        }
        return imported;
    }

    private static Set<String> collectLocalDeclaredTypes(CompilationUnit unit) {
        Set<String> names = new HashSet<>();
        unit.findAll(ClassOrInterfaceDeclaration.class).forEach(d -> names.add(d.getNameAsString()));
        unit.findAll(EnumDeclaration.class).forEach(d -> names.add(d.getNameAsString()));
        unit.findAll(RecordDeclaration.class).forEach(d -> names.add(d.getNameAsString()));
        unit.findAll(AnnotationDeclaration.class).forEach(d -> names.add(d.getNameAsString()));
        return names;
    }

    private static boolean isScopeOfAnotherType(ClassOrInterfaceType type) {
        return type.getParentNode()
            .filter(parent -> parent instanceof ClassOrInterfaceType parentType
                && parentType.getScope().orElse(null) == type)
            .isPresent();
    }

    private static String qualifiedTypeName(ClassOrInterfaceType type) {
        return type.getScope()
            .map(scope -> qualifiedTypeName(scope) + "." + type.getNameAsString())
            .orElseGet(type::getNameAsString);
    }

    private static boolean isStaticClassReceiver(NameExpr name) {
        return name.getParentNode().map(parent ->
            (parent instanceof MethodCallExpr call && call.getScope().orElse(null) == name)
            || (parent instanceof FieldAccessExpr access && access.getScope() == name)
            || (parent instanceof MethodReferenceExpr ref && ref.getScope() == name)
        ).orElse(false);
    }

    private static boolean isTypeReferenced(CompilationUnit unit, String simpleTypeName) {
        for (ClassOrInterfaceType type : unit.findAll(ClassOrInterfaceType.class)) {
            if (type.getNameAsString().equals(simpleTypeName)) {
                return true;
            }
        }
        for (ClassExpr expr : unit.findAll(ClassExpr.class)) {
            if (expr.getType().asString().equals(simpleTypeName)) {
                return true;
            }
        }
        for (FieldAccessExpr access : unit.findAll(FieldAccessExpr.class)) {
            if (access.getScope().isNameExpr()
                    && access.getScope().asNameExpr().getNameAsString().equals(simpleTypeName)) {
                return true;
            }
        }
        for (MethodCallExpr call : unit.findAll(MethodCallExpr.class)) {
            if (call.getScope().isPresent() && call.getScope().get().isNameExpr()
                    && call.getScope().get().asNameExpr().getNameAsString().equals(simpleTypeName)) {
                return true;
            }
        }
        for (MethodReferenceExpr ref : unit.findAll(MethodReferenceExpr.class)) {
            Expression scope = ref.getScope();
            if ((scope.isNameExpr() && scope.asNameExpr().getNameAsString().equals(simpleTypeName))
                    || (scope.isTypeExpr() && scope.asTypeExpr().getType().asString().equals(simpleTypeName))) {
                return true;
            }
        }
        return false;
    }

    private static boolean overlapsAny(List<int[]> ranges, int start, int end) {
        for (int[] existing : ranges) {
            if (start < existing[1] && existing[0] < end) {
                return true;
            }
        }
        return false;
    }

    public void remapJsonFiles(Map<String, String> keyMappings,
                               Map<String, String> pathSegmentMappings) throws IOException {
        remapJsonFiles(keyMappings, pathSegmentMappings, Map.of());
    }

    @Override
    public void remapJsonFiles(Map<String, String> keyMappings,
                               Map<String, String> pathSegmentMappings,
                               Map<Integer, Integer> packFormatMappings) throws IOException {
        Map<Path, Boolean> virtualFiles = collectVirtualFiles();
        for (Map.Entry<Path, Boolean> entry : virtualFiles.entrySet()) {
            Path file = entry.getKey();
            boolean fromStagedAssets = entry.getValue();
            String name = file.getFileName().toString();
            if (!name.endsWith(".json") && !name.equals("pack.mcmeta")) {
                continue;
            }
            String source = fromStagedAssets
                ? new String(proposedAssets.get(file), StandardCharsets.UTF_8)
                : proposedChanges.getOrDefault(file, Files.readString(file, StandardCharsets.UTF_8));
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
                if (fromStagedAssets) {
                    proposedAssets.put(file, updated.getBytes(StandardCharsets.UTF_8));
                } else {
                    proposedChanges.put(file, updated);
                }
                record("json-symbol-mapping", file, 1,
                    "Remapped structured JSON keys and values", 0.9);
            }
        }
        migrateResourcePaths(pathSegmentMappings, "resource-path-mapping", 100);
    }

    public int migrateResourcePaths(Map<String, String> segmentMappings, String ruleId, int priority)
            throws IOException {
        if (segmentMappings == null || segmentMappings.isEmpty()) {
            return 0;
        }
        Map<Path, Boolean> virtualFiles = collectVirtualFiles();
        int moved = 0;
        for (Map.Entry<Path, Boolean> entry : virtualFiles.entrySet()) {
            Path source = entry.getKey();
            boolean fromStagedAssets = entry.getValue();
            String originalRelative = relative(source);
            if (originalRelative.endsWith(".java")) {
                continue;
            }
            String updatedRelative = rewritePathSegments(originalRelative, segmentMappings);
            if (updatedRelative.equals(originalRelative)) {
                continue;
            }
            Path target = projectRoot.resolve(updatedRelative).normalize();
            if (!target.startsWith(projectRoot)) {
                throw new IOException("Resource path migration escaped project root: " + updatedRelative);
            }
            if ((Files.exists(target) && !deletions.contains(target))
                    || proposedAssets.containsKey(target)) {
                conflicts.add(new ConflictRecord(originalRelative, 1, 1, "existing-resource",
                    ruleId, "existing-resource", target.toString(), source.toString()));
                continue;
            }
            byte[] content;
            if (fromStagedAssets) {
                content = proposedAssets.remove(source);
            } else if (proposedChanges.containsKey(source)) {
                content = proposedChanges.remove(source).getBytes(StandardCharsets.UTF_8);
            } else {
                content = Files.readAllBytes(source);
            }
            proposedAssets.put(target, content);
            deletions.remove(target);
            if (Files.exists(source)) {
                deletions.add(source);
            }
            record(ruleId, source, 1, "Move resource to " + updatedRelative, 0.95);
            moved++;
        }
        return moved;
    }

    private Map<Path, Boolean> collectVirtualFiles() throws IOException {
        Map<Path, Boolean> files = new LinkedHashMap<>();
        List<Path> diskFiles;
        try (Stream<Path> paths = Files.walk(projectRoot)) {
            diskFiles = paths.filter(path -> !Files.isSymbolicLink(path))
                .filter(Files::isRegularFile)
                .filter(path -> !excluded(path))
                .filter(this::isRealPathInsideRoot)
                .sorted()
                .toList();
        }
        for (Path diskFile : diskFiles) {
            if (!deletions.contains(diskFile)) {
                files.put(diskFile, Boolean.FALSE);
            }
        }
        List<Path> stagedPaths = new ArrayList<>(proposedAssets.keySet());
        stagedPaths.sort(Comparator.naturalOrder());
        for (Path staged : stagedPaths) {
            if (!excluded(staged)) {
                files.put(staged, Boolean.TRUE);
            }
        }
        return files;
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
        todoMarkers.clear();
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
        unit.findAll(MethodReferenceExpr.class).forEach(reference ->
            reference.getRange().ifPresent(range -> {
                int start = sourceOffset(original, range.begin.line, range.begin.column);
                int end = sourceOffset(original, range.end.line, range.end.column + 1);
                if (start >= 0 && end <= original.length() && start <= end) {
                    int colonIndex = original.lastIndexOf("::", end);
                    if (colonIndex >= start) {
                        int identStart = colonIndex + 2;
                        while (identStart < end && Character.isWhitespace(original.charAt(identStart))) {
                            identStart++;
                        }
                        if (identStart < end
                                && !original.substring(identStart, end).equals(reference.getIdentifier())) {
                            edits.add(new SourceEdit(identStart, end, reference.getIdentifier()));
                        }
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

    private static final Set<String> MIXIN_METHOD_ANNOTATIONS = Set.of(
        "Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable",
        "ModifyConstant", "ModifyReturnValue", "WrapOperation", "ModifyExpressionValue");

    private int mapMixinTargets(SymbolMappingTable table, MappingNamespace from,
                                MappingNamespace to, Path file, String source,
                                CompilationUnit unit, Map<String, String> importedTypes,
                                int mixinPriority)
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
                                "mixin-target", mixinPriority, 0.9) ? 1 : 0;
                        }
                    }
                } else if (MIXIN_METHOD_ANNOTATIONS.contains(annotationName) && member.equals("method")
                        && mixinOwner != null) {
                    for (StringLiteralExpr literal : pair.getValue().findAll(StringLiteralExpr.class)) {
                        String mapped = mapMixinMethodString(literal.asString(), mixinOwner,
                            table, from, to);
                        if (!mapped.equals(literal.asString())) {
                            changed += proposeRange(file, source, literal.getRange().orElse(null),
                                literal.toString(), new StringLiteralExpr(mapped).toString(),
                                "mixin-method-target", mixinPriority, 0.9) ? 1 : 0;
                        }
                    }
                } else if (annotationName.equals("At") && member.equals("target")) {
                    for (StringLiteralExpr literal : pair.getValue().findAll(StringLiteralExpr.class)) {
                        String mapped = mapMixinTargetString(literal.asString(), table, from, to);
                        if (!mapped.equals(literal.asString())) {
                            changed += proposeRange(file, source, literal.getRange().orElse(null),
                                literal.toString(), new StringLiteralExpr(mapped).toString(),
                                "mixin-at-target", mixinPriority, 0.9) ? 1 : 0;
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
        ClassOrInterfaceDeclaration mixin = findAncestor(annotation, ClassOrInterfaceDeclaration.class)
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
        while (scope.isEnclosedExpr()) {
            scope = scope.asEnclosedExpr().getInner();
        }
        if (scope.isCastExpr()) {
            return resolveTypeName(scope.asCastExpr().getType().asString(), unit, importedTypes);
        }
        if (scope.isObjectCreationExpr()) {
            return resolveTypeName(scope.asObjectCreationExpr().getType().asString(), unit, importedTypes);
        }
        if (scope.isMethodCallExpr()) {
            Optional<String> returnType = resolveLocalMethodReturnType(scope.asMethodCallExpr(), unit);
            if (returnType.isPresent()) {
                return resolveTypeName(returnType.get(), unit, importedTypes);
            }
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
            FieldAccessExpr fieldAccess = scope.asFieldAccessExpr();
            if (fieldAccess.getScope().isThisExpr() || fieldAccess.getScope().isSuperExpr()) {
                Optional<String> fieldType = variableType(fieldAccess.getNameAsString(), location, unit);
                if (fieldType.isPresent()) {
                    return resolveTypeName(fieldType.get(), unit, importedTypes);
                }
            }
            String rootIdentifier = rootFieldAccessName(fieldAccess);
            if (rootIdentifier != null && variableType(rootIdentifier, location, unit).isEmpty()) {
                return resolveTypeName(fieldAccess.toString(), unit, importedTypes);
            }
            return resolveOwner(fieldAccess.getScope(), location, unit, importedTypes);
        }
        if (scope.isClassExpr()) {
            return resolveTypeName(scope.asClassExpr().getType().asString(), unit, importedTypes);
        }
        return resolveTypeName(name, unit, importedTypes);
    }

    private static String rootFieldAccessName(FieldAccessExpr expr) {
        Expression current = expr.getScope();
        while (current.isFieldAccessExpr()) {
            current = current.asFieldAccessExpr().getScope();
        }
        return current.isNameExpr() ? current.asNameExpr().getNameAsString() : null;
    }

    private Optional<String> variableType(String name, Node location, CompilationUnit unit) {
        MethodDeclaration method = findAncestor(location, MethodDeclaration.class).orElse(null);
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
                String declared = nearest.getType().asString();
                if (declared.equals("var") && nearest.getInitializer().isPresent()) {
                    return inferExpressionType(nearest.getInitializer().get(), unit);
                }
                return Optional.of(declared);
            }
        }
        ClassOrInterfaceDeclaration owner = findAncestor(location, ClassOrInterfaceDeclaration.class)
            .orElse(null);
        if (owner != null) {
            for (VariableDeclarator variable : owner.findAll(VariableDeclarator.class)) {
                if (variable.getNameAsString().equals(name)
                        && findAncestor(variable, ClassOrInterfaceDeclaration.class).orElse(null) == owner
                        && findAncestor(variable, MethodDeclaration.class).isEmpty()) {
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

    private Optional<String> inferExpressionType(Expression expression, CompilationUnit unit) {
        Expression current = expression;
        while (current.isEnclosedExpr()) {
            current = current.asEnclosedExpr().getInner();
        }
        if (current.isObjectCreationExpr()) {
            return Optional.of(current.asObjectCreationExpr().getType().asString());
        }
        if (current.isCastExpr()) {
            return Optional.of(current.asCastExpr().getType().asString());
        }
        if (current.isMethodCallExpr()) {
            return resolveLocalMethodReturnType(current.asMethodCallExpr(), unit);
        }
        return Optional.empty();
    }

    private Optional<String> resolveLocalMethodReturnType(MethodCallExpr call, CompilationUnit unit) {
        if (call.getScope().isPresent() && !call.getScope().get().isThisExpr()) {
            return Optional.empty();
        }
        String name = call.getNameAsString();
        int arity = call.getArguments().size();
        for (MethodDeclaration method : unit.findAll(MethodDeclaration.class)) {
            if (method.getNameAsString().equals(name) && method.getParameters().size() == arity) {
                String returnType = method.getType().asString();
                if (!returnType.equals("void")) {
                    return Optional.of(returnType);
                }
            }
        }
        return Optional.empty();
    }

    private List<String> enclosingOwners(Node location, CompilationUnit unit,
                                         Map<String, String> importedTypes) {
        ClassOrInterfaceDeclaration declaration = findAncestor(location, ClassOrInterfaceDeclaration.class)
            .orElse(null);
        if (declaration == null) {
            return List.of();
        }
        List<String> owners = new ArrayList<>();
        owners.add(resolveTypeName(declaration.getNameAsString(), unit, importedTypes));
        for (ClassOrInterfaceType extended : declaration.getExtendedTypes()) {
            owners.add(resolveTypeName(extended.asString(), unit, importedTypes));
        }
        for (ClassOrInterfaceType implemented : declaration.getImplementedTypes()) {
            owners.add(resolveTypeName(implemented.asString(), unit, importedTypes));
        }
        return owners;
    }

    private String enclosingOwner(Node location, CompilationUnit unit,
                                  Map<String, String> importedTypes) {
        ClassOrInterfaceDeclaration declaration = findAncestor(location, ClassOrInterfaceDeclaration.class)
            .orElse(null);
        if (declaration == null) {
            return null;
        }
        return resolveTypeName(declaration.getNameAsString(), unit, importedTypes);
    }

    private static <T extends Node> Optional<T> findAncestor(Node node, Class<T> type) {
        Optional<Node> current = node.getParentNode();
        while (current.isPresent()) {
            Node candidate = current.get();
            if (type.isInstance(candidate)) {
                return Optional.of(type.cast(candidate));
            }
            current = candidate.getParentNode();
        }
        return Optional.empty();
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
                } else if (packMetadata && key.equals("supported_formats") && !packFormatMappings.isEmpty()) {
                    value = remapSupportedFormats(value, packFormatMappings, fileName);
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

    private JsonNode remapSupportedFormats(JsonNode value, Map<Integer, Integer> packFormatMappings,
                                           String fileName) {
        if (value.canConvertToInt()) {
            int oldVal = value.intValue();
            int newVal = packFormatMappings.getOrDefault(oldVal, oldVal);
            if (oldVal != newVal) {
                translations.add(new SymbolTranslation(fileName, 1,
                    "supported_formats:" + oldVal, "supported_formats:" + newVal,
                    "pack-format-mapping", 1.0));
            }
            return JSON.getNodeFactory().numberNode(newVal);
        }
        if (value.isArray() && value.size() == 2 && value.get(0).canConvertToInt() && value.get(1).canConvertToInt()) {
            int min = value.get(0).intValue();
            int max = value.get(1).intValue();
            int newMin = packFormatMappings.getOrDefault(min, min);
            int newMax = packFormatMappings.getOrDefault(max, max);
            if (newMax < newMin) {
                newMin = Math.min(min, newMax);
            }
            var arr = JSON.createArrayNode();
            arr.add(newMin);
            arr.add(newMax);
            if (newMin != min || newMax != max) {
                translations.add(new SymbolTranslation(fileName, 1,
                    "supported_formats:[" + min + "," + max + "]",
                    "supported_formats:[" + newMin + "," + newMax + "]",
                    "pack-format-mapping", 1.0));
            }
            return arr;
        }
        if (value.isObject()) {
            ObjectNode copy = ((ObjectNode) value).deepCopy();
            boolean hasMin = copy.path("min_inclusive").canConvertToInt();
            boolean hasMax = copy.path("max_inclusive").canConvertToInt();
            if (hasMin || hasMax) {
                int min = hasMin ? copy.path("min_inclusive").intValue() : 0;
                int max = hasMax ? copy.path("max_inclusive").intValue() : min;
                int newMin = hasMin ? packFormatMappings.getOrDefault(min, min) : min;
                int newMax = hasMax ? packFormatMappings.getOrDefault(max, max) : max;
                if (hasMin && hasMax && newMax < newMin) {
                    newMin = Math.min(min, newMax);
                }
                if (hasMin) copy.put("min_inclusive", newMin);
                if (hasMax) copy.put("max_inclusive", newMax);
                if ((hasMin && newMin != min) || (hasMax && newMax != max)) {
                    translations.add(new SymbolTranslation(fileName, 1,
                        "supported_formats:{" + min + ".." + max + "}",
                        "supported_formats:{" + newMin + ".." + newMax + "}",
                        "pack-format-mapping", 1.0));
                }
            }
            return copy;
        }
        return value;
    }

    private static final Set<String> DATA_PACK_SEGMENTS = Set.of(
        "tags/items", "tags/item",
        "tags/blocks", "tags/block",
        "tags/entity_types", "tags/entity_type",
        "tags/fluids", "tags/fluid",
        "tags/game_events", "tags/game_event",
        "recipes", "recipe",
        "loot_tables", "loot_table",
        "advancements", "advancement",
        "functions", "function",
        "predicates", "predicate",
        "item_modifiers", "item_modifier",
        "structures", "structure"
    );

    private static String rewritePathSegments(String path, Map<String, String> mappings) {
        String[] segments = path.split("/");
        int dataNamespaceIndex = findDataNamespaceContentStart(segments);
        List<Map.Entry<String, String>> entries = mappings.entrySet().stream()
            .sorted(Comparator.<Map.Entry<String, String>>comparingInt(entry ->
                entry.getKey().split("/").length).reversed()
                .thenComparing(Map.Entry::getKey))
            .toList();
        for (Map.Entry<String, String> entry : entries) {
            int minStart = DATA_PACK_SEGMENTS.contains(entry.getKey())
                || DATA_PACK_SEGMENTS.contains(entry.getValue())
                ? dataNamespaceIndex : 0;
            if (minStart < 0) {
                continue;
            }
            String[] from = entry.getKey().split("/");
            String[] to = entry.getValue().split("/");
            for (int start = minStart; start <= segments.length - from.length; start++) {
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

    private static int findDataNamespaceContentStart(String[] segments) {
        for (int i = 0; i <= segments.length - 3; i++) {
            if (segments[i].equals("data") && !segments[i + 1].isEmpty()) {
                return i + 2;
            }
        }
        return -1;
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
