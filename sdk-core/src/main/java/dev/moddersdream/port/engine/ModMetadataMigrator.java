package dev.moddersdream.port.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public final class ModMetadataMigrator {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final MinecraftVersion V1_17 = MinecraftVersion.parse("1.17");
    private static final MinecraftVersion V1_18 = MinecraftVersion.parse("1.18");
    private static final MinecraftVersion V1_20_5 = MinecraftVersion.parse("1.20.5");

    private static final Set<String> MC_VERSION_PROPS = Set.of("minecraft_version", "mc_version");
    private static final Set<String> LOADER_COORD_PROPS = Set.of(
        "fabric_version", "loader_version", "yarn_mappings",
        "forge_version", "neoforge_version", "neo_version", "parchment_version");

    private static final Pattern PROP_LINE = Pattern.compile("^([A-Za-z0-9_.-]+)(\\s*=\\s*)(.+?)$");
    private static final Pattern JAVA_TOOLCHAIN = Pattern.compile(
        "JavaLanguageVersion\\.of\\(\\s*(\\d+)\\s*\\)");
    private static final Pattern JAVA_VERSION_ENUM = Pattern.compile(
        "JavaVersion\\.(VERSION_1_8|VERSION_16|VERSION_17|VERSION_21)\\b");
    private static final Pattern OPTIONS_RELEASE_EQ = Pattern.compile(
        "(options\\.release\\s*=\\s*)(\\d+)");
    private static final Pattern OPTIONS_RELEASE_SET = Pattern.compile(
        "(options\\.release\\.set\\(\\s*)(\\d+)(\\s*\\))");
    private static final Pattern FABRIC_JAVA_RANGE = Pattern.compile("^(>=|<=|>|<|~|\\^)?(\\d+)$");
    private static final Pattern TOML_MANDATORY_TRUE = Pattern.compile(
        "(?m)^(\\s*)mandatory(\\s*=\\s*)true(\\s*(?:#.*)?)$");
    private static final Pattern TOML_MANDATORY_FALSE = Pattern.compile(
        "(?m)^(\\s*)mandatory(\\s*=\\s*)false(\\s*(?:#.*)?)$");
    private static final Pattern TOML_TYPE_REQUIRED = Pattern.compile(
        "(?m)^(\\s*)type(\\s*=\\s*)\"required\"(\\s*(?:#.*)?)$");
    private static final Pattern TOML_TYPE_OPTIONAL = Pattern.compile(
        "(?m)^(\\s*)type(\\s*=\\s*)\"optional\"(\\s*(?:#.*)?)$");

    public void migrate(DefaultMigrationContext context) throws IOException {
        if (context.fromVersion().equals(context.toVersion())) {
            return;
        }
        MinecraftVersion from = MinecraftVersion.parse(context.fromVersion());
        MinecraftVersion to = MinecraftVersion.parse(context.toVersion());
        int fromJava = requiredJavaVersion(from);
        int toJava = requiredJavaVersion(to);

        List<Path> candidates;
        try (Stream<Path> paths = Files.walk(context.projectRoot())) {
            candidates = paths.filter(path -> !Files.isSymbolicLink(path))
                .filter(Files::isRegularFile)
                .filter(path -> !context.excluded(path))
                .filter(path -> isInsideRoot(context.projectRoot(), path))
                .sorted()
                .toList();
        }

        for (Path file : candidates) {
            if (context.deletions().contains(file.toAbsolutePath().normalize())) {
                continue;
            }
            String fileName = file.getFileName().toString();
            if (fileName.equals("fabric.mod.json")) {
                migrateFabricModJson(context, file, fromJava, toJava);
            } else if (fileName.equals("mods.toml") && isUnderMetaInf(file)) {
                migrateModsToml(context, file, from, to);
            } else if (fileName.equals("neoforge.mods.toml") && isUnderMetaInf(file)) {
                migrateNeoForgeModsToml(context, file, from, to);
            } else if (fileName.equals("gradle.properties")) {
                migrateGradleProperties(context, file);
            } else if (fileName.equals("build.gradle") || fileName.equals("build.gradle.kts")) {
                migrateGradleBuild(context, file, from, to, fromJava, toJava);
            }
        }
    }

    public static int requiredJavaVersion(MinecraftVersion version) {
        if (version.compareTo(V1_20_5) >= 0) {
            return 21;
        }
        if (version.compareTo(V1_18) >= 0) {
            return 17;
        }
        if (version.compareTo(V1_17) >= 0) {
            return 16;
        }
        return 8;
    }

    private static String javaVersionEnum(int javaVersion) {
        return switch (javaVersion) {
            case 8 -> "VERSION_1_8";
            case 16 -> "VERSION_16";
            case 17 -> "VERSION_17";
            case 21 -> "VERSION_21";
            default -> "VERSION_" + javaVersion;
        };
    }

    private void migrateFabricModJson(DefaultMigrationContext context, Path file,
                                      int fromJava, int toJava) throws IOException {
        String source = readCurrentText(context, file);
        JsonNode root;
        try {
            root = JSON.readTree(source);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            context.flag(file, 1, "Could not parse fabric.mod.json; update Minecraft/Java dependencies manually.", 0.3);
            return;
        }
        if (!root.isObject()) {
            return;
        }
        ObjectNode obj = (ObjectNode) root.deepCopy();
        boolean changed = false;
        JsonNode dependsNode = obj.get("depends");
        if (dependsNode != null && dependsNode.isObject()) {
            ObjectNode depends = (ObjectNode) dependsNode;
            JsonNode mcNode = depends.get("minecraft");
            if (mcNode != null && mcNode.isTextual()) {
                String current = mcNode.asText();
                String updated = updateVersionToken(current, context.fromVersion(), context.toVersion());
                if (!updated.equals(current)) {
                    depends.put("minecraft", updated);
                    changed = true;
                }
            }
            JsonNode javaNode = depends.get("java");
            if (javaNode != null && javaNode.isTextual() && fromJava != toJava) {
                Matcher matcher = FABRIC_JAVA_RANGE.matcher(javaNode.asText().trim());
                if (matcher.matches() && Integer.parseInt(matcher.group(2)) == fromJava) {
                    String prefix = matcher.group(1) == null ? "" : matcher.group(1);
                    depends.put("java", prefix + toJava);
                    changed = true;
                }
            }
            if (depends.has("fabric-api") || depends.has("fabricloader")) {
                context.flag(file, 1,
                    "Review fabricloader / fabric-api version ranges in fabric.mod.json for Minecraft "
                        + context.toVersion() + ".", 0.5);
            }
        }
        if (changed) {
            String rendered = JSON.writerWithDefaultPrettyPrinter().writeValueAsString(obj)
                + (source.endsWith("\n") ? "\n" : "");
            context.proposedChanges().put(file.toAbsolutePath().normalize(), rendered);
            context.record("loader-fabric-metadata", file, 1,
                "Updated fabric.mod.json Minecraft/Java dependency versions", 0.9);
        }
    }

    private void migrateModsToml(DefaultMigrationContext context, Path file,
                                 MinecraftVersion from, MinecraftVersion to) throws IOException {
        String original = readCurrentText(context, file);
        String updated = updateTomlMinecraftRange(original, context.fromVersion(), context.toVersion());
        boolean isNeoForge = isNeoForgeDescriptor(original);
        boolean crossingToModernNeoForge = from.compareTo(V1_20_5) < 0 && to.compareTo(V1_20_5) >= 0;

        if (crossingToModernNeoForge && isNeoForge) {
            updated = TOML_MANDATORY_TRUE.matcher(updated).replaceAll("$1type$2\"required\"$3");
            updated = TOML_MANDATORY_FALSE.matcher(updated).replaceAll("$1type$2\"optional\"$3");
            Path target = file.getParent().resolve("neoforge.mods.toml").normalize();
            if (!Files.exists(target) && !context.proposedAssets().containsKey(target)) {
                Path normalizedSource = file.toAbsolutePath().normalize();
                context.proposedAssets().put(target, updated.getBytes(StandardCharsets.UTF_8));
                context.proposedChanges().remove(normalizedSource);
                context.delete(normalizedSource);
                context.record("loader-neoforge-metadata", target, 1,
                    "Migrated META-INF/mods.toml to META-INF/neoforge.mods.toml for 1.20.5+", 0.9);
                return;
            }
        }

        if (!updated.equals(original)) {
            context.proposedChanges().put(file.toAbsolutePath().normalize(), updated);
            context.record("loader-forge-metadata", file, 1,
                "Updated Minecraft versionRange in META-INF/mods.toml", 0.85);
        }
        if (crossingToModernNeoForge && !isNeoForge) {
            context.flag(file, 1,
                "If migrating this Forge mod to NeoForge 1.20.5+, rename META-INF/mods.toml to META-INF/neoforge.mods.toml and replace mandatory=true/false with type=\"required\"/\"optional\".",
                0.45);
        }
    }

    private void migrateNeoForgeModsToml(DefaultMigrationContext context, Path file,
                                         MinecraftVersion from, MinecraftVersion to) throws IOException {
        String original = readCurrentText(context, file);
        String updated = updateTomlMinecraftRange(original, context.fromVersion(), context.toVersion());
        boolean downgradingBelow1205 = from.compareTo(V1_20_5) >= 0 && to.compareTo(V1_20_5) < 0;

        if (downgradingBelow1205) {
            updated = TOML_TYPE_REQUIRED.matcher(updated).replaceAll("$1mandatory$2true$3");
            updated = TOML_TYPE_OPTIONAL.matcher(updated).replaceAll("$1mandatory$2false$3");
            Path target = file.getParent().resolve("mods.toml").normalize();
            if (!Files.exists(target) && !context.proposedAssets().containsKey(target)) {
                Path normalizedSource = file.toAbsolutePath().normalize();
                context.proposedAssets().put(target, updated.getBytes(StandardCharsets.UTF_8));
                context.proposedChanges().remove(normalizedSource);
                context.delete(normalizedSource);
                context.record("loader-neoforge-metadata", target, 1,
                    "Downgraded META-INF/neoforge.mods.toml back to META-INF/mods.toml", 0.9);
                return;
            }
        }

        if (!updated.equals(original)) {
            context.proposedChanges().put(file.toAbsolutePath().normalize(), updated);
            context.record("loader-neoforge-metadata", file, 1,
                "Updated Minecraft versionRange in META-INF/neoforge.mods.toml", 0.85);
        }
    }

    private void migrateGradleProperties(DefaultMigrationContext context, Path file) throws IOException {
        String original = readCurrentText(context, file);
        String separator = original.contains("\r\n") ? "\r\n" : "\n";
        String[] lines = original.split("\\R", -1);
        boolean changed = false;
        for (int i = 0; i < lines.length; i++) {
            String trimmed = lines[i].trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) {
                continue;
            }
            Matcher matcher = PROP_LINE.matcher(lines[i]);
            if (!matcher.matches()) {
                continue;
            }
            String key = matcher.group(1);
            String sep = matcher.group(2);
            String value = matcher.group(3).trim();
            if (MC_VERSION_PROPS.contains(key) && value.equals(context.fromVersion())) {
                lines[i] = key + sep + context.toVersion();
                changed = true;
            }
        }
        if (changed) {
            context.proposedChanges().put(file.toAbsolutePath().normalize(), String.join(separator, lines));
            context.record("build-gradle-properties", file, 1,
                "Updated Minecraft version property in gradle.properties", 0.95);
        }
        for (int i = 0; i < lines.length; i++) {
            Matcher matcher = PROP_LINE.matcher(lines[i]);
            if (matcher.matches() && LOADER_COORD_PROPS.contains(matcher.group(1))) {
                context.flag(file, i + 1,
                    "Update " + matcher.group(1) + " for Minecraft " + context.toVersion() + ".", 0.5);
            }
        }
    }

    private void migrateGradleBuild(DefaultMigrationContext context, Path file,
                                    MinecraftVersion from, MinecraftVersion to,
                                    int fromJava, int toJava) throws IOException {
        String original = readCurrentText(context, file);
        String updated = original;
        if (fromJava != toJava) {
            updated = replaceJavaToolchain(updated, fromJava, toJava);
            String fromEnum = javaVersionEnum(fromJava);
            String toEnum = javaVersionEnum(toJava);
            updated = JAVA_VERSION_ENUM.matcher(updated).replaceAll(match ->
                match.group(1).equals(fromEnum)
                    ? Matcher.quoteReplacement("JavaVersion." + toEnum)
                    : Matcher.quoteReplacement(match.group(0)));
            updated = replaceOptionsRelease(updated, OPTIONS_RELEASE_EQ, fromJava, toJava, false);
            updated = replaceOptionsRelease(updated, OPTIONS_RELEASE_SET, fromJava, toJava, true);
        }
        if (!updated.equals(original)) {
            context.proposedChanges().put(file.toAbsolutePath().normalize(), updated);
            context.record("build-gradle-java-version", file, 1,
                "Updated Gradle Java target from " + fromJava + " to " + toJava, 0.9);
        }
        if (from.compareTo(V1_20_5) < 0 && to.compareTo(V1_20_5) >= 0) {
            String[] lines = updated.split("\\R", -1);
            for (int i = 0; i < lines.length; i++) {
                if (lines[i].contains("net.minecraftforge.gradle")) {
                    context.flag(file, i + 1,
                        "Review ForgeGradle plugin: if targeting NeoForge 1.20.5+, migrate to net.neoforged.moddev.",
                        0.45);
                }
            }
        }
    }

    private static String replaceJavaToolchain(String source, int fromJava, int toJava) {
        Matcher matcher = JAVA_TOOLCHAIN.matcher(source);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            int found = Integer.parseInt(matcher.group(1));
            String replacement = found == fromJava
                ? "JavaLanguageVersion.of(" + toJava + ")"
                : matcher.group(0);
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static String replaceOptionsRelease(String source, Pattern pattern,
                                                int fromJava, int toJava, boolean hasSuffix) {
        Matcher matcher = pattern.matcher(source);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            int found = Integer.parseInt(matcher.group(2));
            String replacement = found == fromJava
                ? matcher.group(1) + toJava + (hasSuffix ? matcher.group(3) : "")
                : matcher.group(0);
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static String updateTomlMinecraftRange(String source, String fromVersion, String toVersion) {
        String separator = source.contains("\r\n") ? "\r\n" : "\n";
        String[] lines = source.split("\\R", -1);
        boolean inMinecraftDep = false;
        for (int i = 0; i < lines.length; i++) {
            String trimmed = lines[i].trim();
            if (trimmed.startsWith("[[") || trimmed.startsWith("[")) {
                inMinecraftDep = false;
                continue;
            }
            if (trimmed.matches("modId\\s*=\\s*\"minecraft\".*")) {
                inMinecraftDep = true;
                continue;
            }
            if (inMinecraftDep && trimmed.startsWith("versionRange")) {
                int firstQuote = lines[i].indexOf('"');
                int lastQuote = lines[i].lastIndexOf('"');
                if (firstQuote >= 0 && lastQuote > firstQuote) {
                    String range = lines[i].substring(firstQuote + 1, lastQuote);
                    String updatedRange = updateVersionToken(range, fromVersion, toVersion);
                    if (!updatedRange.equals(range)) {
                        lines[i] = lines[i].substring(0, firstQuote + 1) + updatedRange
                            + lines[i].substring(lastQuote);
                    }
                }
            }
        }
        return String.join(separator, lines);
    }

    private static String updateVersionToken(String text, String fromVersion, String toVersion) {
        Pattern exactToken = Pattern.compile(
            "(?<![\\d.])" + Pattern.quote(fromVersion) + "(?![\\d.])");
        return exactToken.matcher(text).replaceAll(Matcher.quoteReplacement(toVersion));
    }

    private static boolean isNeoForgeDescriptor(String content) {
        String lower = content.toLowerCase(Locale.ROOT);
        return lower.contains("modid=\"neoforge\"") || lower.contains("modid = \"neoforge\"")
            || lower.contains("neoforge");
    }

    private static boolean isUnderMetaInf(Path file) {
        Path parent = file.getParent();
        return parent != null && parent.getFileName() != null
            && parent.getFileName().toString().equalsIgnoreCase("META-INF");
    }

    private static String readCurrentText(DefaultMigrationContext context, Path file) throws IOException {
        Path normalized = file.toAbsolutePath().normalize();
        if (context.proposedChanges().containsKey(normalized)) {
            return context.proposedChanges().get(normalized);
        }
        if (context.proposedAssets().containsKey(normalized)) {
            return new String(context.proposedAssets().get(normalized), StandardCharsets.UTF_8);
        }
        return Files.readString(normalized, StandardCharsets.UTF_8);
    }

    private static boolean isInsideRoot(Path root, Path path) {
        try {
            return path.toRealPath().startsWith(root);
        } catch (IOException e) {
            return false;
        }
    }
}
