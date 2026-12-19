package dev.moddersdream.port.report;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.difflib.UnifiedDiffUtils;
import dev.moddersdream.port.api.RuleResult;
import dev.moddersdream.port.engine.DefaultMigrationContext;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;

public final class MigrationReportWriter {
    private static final ObjectMapper JSON = new ObjectMapper();

    public void write(DefaultMigrationContext context, Path outputDirectory) throws IOException {
        Files.createDirectories(outputDirectory);
        copyProject(context, outputDirectory);
        Path patches = outputDirectory.resolve("patches");
        Files.createDirectories(patches);
        for (Map.Entry<Path, String> change : context.proposedChanges().entrySet()) {
            Path originalPath = change.getKey();
            Path relative = context.projectRoot().relativize(originalPath.toAbsolutePath().normalize());
            String original = Files.isRegularFile(originalPath)
                ? Files.readString(originalPath, StandardCharsets.UTF_8) : "";
            Path outputFile = outputDirectory.resolve(relative).normalize();
            if (!outputFile.startsWith(outputDirectory.normalize())) {
                throw new IOException("Generated output escaped destination: " + relative);
            }
            Files.createDirectories(outputFile.getParent());
            Files.writeString(outputFile, change.getValue(), StandardCharsets.UTF_8);
            List<String> oldLines = lines(original);
            List<String> newLines = lines(change.getValue());
            String relativePatchPath = relative.toString().replace('\\', '/');
            var diff = UnifiedDiffUtils.generateUnifiedDiff(
                "a/" + relativePatchPath, "b/" + relativePatchPath, oldLines,
                com.github.difflib.DiffUtils.diff(oldLines, newLines), 3);
            Path patchFile = patches.resolve(relative.toString() + ".patch").normalize();
            Files.createDirectories(patchFile.getParent());
            Files.write(patchFile, diff, StandardCharsets.UTF_8);
        }
        for (Map.Entry<Path, byte[]> asset : context.proposedAssets().entrySet()) {
            Path relative = context.projectRoot().relativize(asset.getKey().toAbsolutePath().normalize());
            Path outputFile = outputDirectory.resolve(relative).normalize();
            ensureOutputPath(outputDirectory, outputFile);
            Files.createDirectories(outputFile.getParent());
            Files.write(outputFile, asset.getValue());
            Path oldPath = context.projectRoot().resolve(relative);
            Path patchFile = patches.resolve(relative.toString() + ".patch").normalize();
            Files.createDirectories(patchFile.getParent());
            if (Files.isRegularFile(oldPath) && !containsBinary(Files.readAllBytes(oldPath))
                    && !containsBinary(asset.getValue())) {
                List<String> oldLines = lines(Files.readString(oldPath, StandardCharsets.UTF_8));
                List<String> newLines = lines(new String(asset.getValue(), StandardCharsets.UTF_8));
                String relativePatchPath = relative.toString().replace('\\', '/');
                var diff = UnifiedDiffUtils.generateUnifiedDiff(
                    "a/" + relativePatchPath, "b/" + relativePatchPath,
                    oldLines, com.github.difflib.DiffUtils.diff(oldLines, newLines), 3);
                Files.write(patchFile, diff, StandardCharsets.UTF_8);
            } else {
                Files.writeString(patchFile, "Binary file changed: " + relative + "\n", StandardCharsets.UTF_8);
            }
        }
        for (Path deleted : context.deletions()) {
            Path relative = context.projectRoot().relativize(deleted.toAbsolutePath().normalize());
            Path outputFile = outputDirectory.resolve(relative).normalize();
            ensureOutputPath(outputDirectory, outputFile);
            Files.deleteIfExists(outputFile);
            Path patchFile = patches.resolve(relative.toString() + ".patch").normalize();
            Files.createDirectories(patchFile.getParent());
            if (Files.isRegularFile(deleted) && !containsBinary(Files.readAllBytes(deleted))) {
                List<String> oldLines = lines(Files.readString(deleted, StandardCharsets.UTF_8));
                String relativePatchPath = relative.toString().replace('\\', '/');
                var diff = UnifiedDiffUtils.generateUnifiedDiff("a/" + relativePatchPath, "/dev/null", oldLines,
                    com.github.difflib.DiffUtils.diff(oldLines, List.of()), 3);
                Files.write(patchFile, diff, StandardCharsets.UTF_8);
            } else {
                Files.writeString(patchFile, "Binary file deleted: " + relative + "\n", StandardCharsets.UTF_8);
            }
        }
        writeHtml(context, outputDirectory.resolve("migration-report.html"));
        writeTodo(context, outputDirectory.resolve("MIGRATION_TODO.md"));
        writeMarkdown(context, outputDirectory.resolve("migration-report.md"));
        writeJson(context, outputDirectory.resolve("migration-report.json"));
    }

    private static void copyProject(DefaultMigrationContext context, Path output) throws IOException {
        try (var paths = Files.walk(context.projectRoot())) {
            for (Path source : paths.filter(path -> !Files.isSymbolicLink(path))
                    .filter(Files::isRegularFile)
                    .toList()) {
                if (!source.toRealPath().startsWith(context.projectRoot())) {
                    continue;
                }
                Path relative = context.projectRoot().relativize(source);
                if (excluded(relative) || source.toAbsolutePath().normalize()
                        .startsWith(output.toAbsolutePath().normalize())) {
                    continue;
                }
                Path destination = output.resolve(relative).normalize();
                ensureOutputPath(output, destination);
                Files.createDirectories(destination.getParent());
                Files.copy(source, destination, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private static boolean excluded(Path relative) {
        for (Path part : relative) {
            String name = part.toString();
            if (name.equals(".git") || name.equals(".gradle") || name.equals("build")
                    || name.equals("ported-output")) {
                return true;
            }
        }
        return false;
    }

    private static void ensureOutputPath(Path output, Path file) throws IOException {
        if (!file.normalize().startsWith(output.normalize())) {
            throw new IOException("Generated output escaped destination: " + file);
        }
    }

    private static boolean containsBinary(byte[] data) {
        for (byte value : data) {
            if (value == 0) return true;
        }
        return false;
    }

    private static List<String> lines(String content) {
        return new ArrayList<>(List.of(content.split("\\R", -1)));
    }

    private static void writeHtml(DefaultMigrationContext context, Path file) throws IOException {
        StringBuilder html = new StringBuilder("""
            <!doctype html>
            <html lang="en"><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <title>Minecraft migration report</title>
            <style>
            body{font:15px system-ui,sans-serif;max-width:1000px;margin:2rem auto;padding:0 1rem;color:#20242a}
            table{border-collapse:collapse;width:100%}th,td{text-align:left;padding:.6rem;border-bottom:1px solid #ddd}
            .score{font-variant-numeric:tabular-nums}code{background:#f1f3f5;padding:.15rem .3rem}
            </style></head><body>
            """);
        html.append("<h1>Minecraft migration: ").append(escape(context.fromVersion()))
            .append(" → ").append(escape(context.toVersion())).append("</h1>");
        int totalChanged = totalChangedFiles(context);
        html.append("<p>").append(totalChanged).append(" proposed file changes; ")
            .append(context.todos().size()).append(" manual review item(s).</p>");
        html.append("<h2>Applied changes</h2><table><thead><tr><th>Rule</th><th>Location</th>")
            .append("<th>Summary</th><th>Confidence</th></tr></thead><tbody>");
        for (RuleResult result : context.results()) {
            html.append("<tr><td><code>").append(escape(result.ruleId())).append("</code></td><td>")
                .append(fileLink(result)).append("</td><td>").append(escape(result.summary()))
                .append("</td><td class=\"score\">").append(Math.round(result.confidence() * 100))
                .append("%</td></tr>");
        }
        html.append("</tbody></table><h2>Manual review</h2><ul>");
        for (RuleResult todo : context.todos()) {
            html.append("<li>").append(fileLink(todo)).append(": ").append(escape(todo.summary()))
                .append(" (").append(Math.round(todo.confidence() * 100)).append("% confidence)</li>");
        }
        html.append("</ul></body></html>\n");
        Files.writeString(file, html, StandardCharsets.UTF_8);
    }

    private static void writeTodo(DefaultMigrationContext context, Path file) throws IOException {
        StringBuilder markdown = new StringBuilder("# Manual migration tasks\n\n");
        markdown.append("Generated for `").append(context.fromVersion()).append("` → `")
            .append(context.toVersion()).append("`.\n\n");
        if (context.todos().isEmpty()) {
            markdown.append("No manual migration markers were generated.\n");
        } else {
            for (RuleResult todo : context.todos()) {
                markdown.append("- [ ] `").append(todo.file()).append(':').append(todo.line())
                    .append("` — ").append(todo.summary()).append(" (")
                    .append(Math.round(todo.confidence() * 100)).append("% confidence)\n");
            }
        }
        Files.writeString(file, markdown, StandardCharsets.UTF_8);
    }

    private static void writeMarkdown(DefaultMigrationContext context, Path file) throws IOException {
        StringBuilder markdown = new StringBuilder("# Migration report\n\n");
        markdown.append("**From:** `").append(context.fromVersion()).append("`  \n")
            .append("**To:** `").append(context.toVersion()).append("`  \n")
            .append("**Proposed files:** ").append(totalChangedFiles(context))
            .append("  \n**Manual review items:** ").append(context.todos().size()).append("\n\n");
        markdown.append("## Version hops\n\n");
        if (context.versionHops().isEmpty()) {
            markdown.append("No version hops recorded.\n\n");
        } else {
            for (var hop : context.versionHops()) {
                markdown.append("- `").append(hop.from()).append("` → `")
                    .append(hop.to()).append("`\n");
            }
            markdown.append('\n');
        }
        if (!context.namespaceHops().isEmpty()) {
            markdown.append("## Namespace hops\n\n");
            for (var hop : context.namespaceHops()) {
                markdown.append("- `").append(hop.from().version()).append(" (")
                    .append(hop.from().namespace()).append(")` → `")
                    .append(hop.to().version()).append(" (")
                    .append(hop.to().namespace()).append(")`\n");
            }
            markdown.append('\n');
        }
        markdown.append("## Symbol translations\n\n");
        if (context.translations().isEmpty()) {
            markdown.append("No symbol translations recorded.\n\n");
        } else {
            markdown.append("| File | Line | Translation | Rule | Confidence |\n")
                .append("|---|---:|---|---|---:|\n");
            for (var translation : context.translations()) {
                markdown.append("| `").append(markdownCell(translation.file())).append("` | ")
                    .append(translation.line()).append(" | `")
                    .append(markdownCell(translation.fromSymbol())).append("` → `")
                    .append(markdownCell(translation.toSymbol())).append("` | `")
                    .append(markdownCell(translation.ruleId())).append("` | ")
                    .append(Math.round(translation.confidence() * 100)).append("% |\n");
            }
            markdown.append('\n');
        }
        markdown.append("## Conflicts\n\n");
        if (context.conflicts().isEmpty()) {
            markdown.append("No conflicting edits detected.\n\n");
        } else {
            markdown.append("| File | Lines | Winner | Retained | Rejected |\n")
                .append("|---|---:|---|---|---|\n");
            for (var conflict : context.conflicts()) {
                markdown.append("| `").append(markdownCell(conflict.file())).append("` | ")
                    .append(conflict.startLine()).append("-").append(conflict.endLine())
                    .append(" | `").append(markdownCell(conflict.winningRule())).append("` | `")
                    .append(markdownCell(conflict.retainedEdit())).append("` | `")
                    .append(markdownCell(conflict.rejectedEdit())).append("` |\n");
            }
            markdown.append('\n');
        }
        markdown.append("## TODO warnings\n\n");
        if (context.todos().isEmpty()) {
            markdown.append("No manual review warnings.\n");
        } else {
            for (RuleResult todo : context.todos()) {
                markdown.append("- `").append(markdownCell(todo.file())).append(':')
                    .append(todo.line()).append("` — ").append(todo.summary()).append('\n');
            }
        }
        Files.writeString(file, markdown, StandardCharsets.UTF_8);
    }

    private static void writeJson(DefaultMigrationContext context, Path file) throws IOException {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("fromVersion", context.fromVersion());
        report.put("toVersion", context.toVersion());
        report.put("proposedFileChanges", totalChangedFiles(context));
        report.put("versionHops", context.versionHops());
        report.put("namespaceHops", context.namespaceHops().stream()
            .map(hop -> Map.of(
                "fromVersion", hop.from().version().toString(),
                "fromNamespace", hop.from().namespace().name(),
                "toVersion", hop.to().version().toString(),
                "toNamespace", hop.to().namespace().name()))
            .toList());
        report.put("translations", context.translations());
        report.put("conflicts", context.conflicts());
        report.put("todos", context.todos());
        report.put("results", context.results());
        JSON.writerWithDefaultPrettyPrinter().writeValue(file.toFile(), report);
    }

    private static int totalChangedFiles(DefaultMigrationContext context) {
        return context.proposedChanges().size()
            + context.proposedAssets().size()
            + context.deletions().size();
    }

    private static String markdownCell(String value) {
        return value.replace("|", "\\|").replace("\r", " ").replace("\n", " ");
    }

    private static String fileLink(RuleResult result) {
        String href = escape(result.file().replace(" ", "%20")) + "#L" + result.line();
        return "<a href=\"" + href + "\"><code>" + escape(result.file()) + ":"
            + result.line() + "</code></a>";
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("\"", "&quot;").replace("'", "&#39;");
    }
}
