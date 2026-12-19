# Modders Dream Port SDK

A Java 17+ SDK and command-line runner for safe, chained Minecraft mod migrations.
The default run is non-destructive: it writes a full project copy, unified patches,
`migration-report.html`, and `MIGRATION_TODO.md` under `ported-output/`.

## Five-minute quickstart

1. Install a JDK 17 or newer. No system Gradle installation is needed.
2. Set `from` and `to` in [`porting.yml`](porting.yml), or pass them directly.
3. Run the wrapper from the repository root:

   ```sh
   ./gradlew port --from 1.12.2 --to 1.21.1 --project /path/to/mod
   ```

   On Windows, use `.\gradlew.bat port --from 1.12.2 --to 1.21.1 --project C:\mods\Example`.
   The wrapper translates these convenient options into Gradle project properties.
   For a normal Gradle invocation that bypasses the wrapper's option adapter, use:

   ```sh
   ./gradlew port -Pfrom=1.12.2 -Pto=1.21.1 -PprojectPath=/path/to/mod
   ```

4. Inspect the generated project under `ported-output/`, its `.patch` files, and
   `ported-output/migration-report.html`.

Use `--apply` to write the proposed changes into the project after the output copy and
reports have been generated. `--dry-run` is the default.

## Modules

```text
.
├── sdk-core/                 Rule API, graph, discovery, offline mapping tables, reports
├── sdk-cli/                  Picocli runner and Gradle `port` entry point
├── sdk-rules-builtins/       Declarative era-hop resources
├── sdk-template-plugin/      Example annotation-discovered Java rule
├── gradle/wrapper/           Pinned Gradle 8.10.2 wrapper
├── porting.yml               Project defaults
└── build.gradle.kts
```

The core uses JavaParser with `LexicalPreservingPrinter` for type, identifier, and
method renames. Comments and Java string literals are not searched by global text
replacement. Resource `textReplacements` use token boundaries and do not process
Java files. Asset moves are staged separately from source edits, preserve binary
files, reject destination collisions, and appear in generated output and patches.

## Declarative rules

Put a file at
`sdk-rules-builtins/src/main/resources/rules/<from>-to-<to>.yml`.
Supported keys are `classRenames`, `methodRenames`, `identifierRenames`,
`textReplacements`, `assetMoves`, `jsonKeyMappings`, `resourcePathMappings`,
`packFormatMappings`, and `manualFlags`. AST rename maps operate on Java
syntax; text replacements operate on non-binary, non-Java resources. `assetMoves`
accept project-relative paths or suffix patterns such as `**/textures/blocks`.
An asset move can use `format: properties-to-json` to convert a legacy language
properties file while moving it. `manualFlags` adds a TODO comment and report entry
when the `contains` text is found.

The 1.12.2 → 1.13.2 file demonstrates AST type renames, flattened-ID hooks, texture
and model folder moves, language-file conversion, and manual metadata/TileEntity
review flags. Other bundled hops provide cautious
manual review flags for mapping, rendering, chat/registry, random, and data-component
changes; they intentionally do not claim unsafe semantic conversions are automatic.

## Java rule plugins

Implement `PortingRule`, add `@PortRule(from = "1.20.4", to = "1.20.5")`, and make the
plugin available on the SDK runtime classpath. ClassGraph scans the runtime classpath
for annotated implementations; no core registration list or service descriptor is
required. Annotated classes need an accessible no-argument constructor.
[`NbtToDataComponentRule.java`](sdk-template-plugin/src/main/java/dev/moddersdream/port/template/NbtToDataComponentRule.java)
shows the intentionally conservative AST-based TODO approach for ItemStack NBT.

## Offline mapping tables

The core mapping engine performs no network access. Load a local compact YAML,
TSRG, or Tiny mapping table with `SymbolMappingTable.load(Path)` or
`SymbolMappingTable.load(InputStream, resourceName)`. Tables resolve
classes, methods (including owners and JVM descriptors), fields, and package
prefixes in both directions. The configured namespace names include MCP, SRG/SEARGE,
Yarn, Intermediary, Mojang, and obfuscated symbols.

Built-in mapping tables are bundled under
`sdk-rules-builtins/src/main/resources/mappings/` and discovered locally for each
version hop. They cover Flattening block/item identifiers and SRG symbols, the 1.17
package split, component/registry changes, ResourceLocation factories, and
DataComponents. Reversible declarative rules also support downgrade hops where the
inverse is unambiguous. Keep mapping data local and version-controlled for
deterministic, offline migrations.

## Adding a Minecraft hop

From the repository root:

```sh
./gradlew createPortModule --from 1.21.1 --to 1.21.4
```

This creates a ready-to-edit YAML rule resource in `sdk-rules-builtins`. To activate
a brand-new edge, the newly generated declarative rule is discovered from the runtime
classpath and registered in the graph automatically. An annotated Java rule also
registers its edge automatically. Existing rules require no core registration changes.

## Safety and reports

- Dry-run is the default; source files are never changed without `--apply`.
- The generated output is a complete project copy (excluding `.git`, Gradle build
  directories, and prior `ported-output` trees).
- Patches are emitted under `ported-output/patches/`; binary moves are identified
  explicitly in their patch notes.
- Manual findings include confidence, source line, and TODO comments of the form
  `// TODO(ModdersDream): ...`.
- Unreachable version pairs fail with a message describing how to scaffold a hop.

## Build and tests

```sh
./gradlew build
./gradlew :sdk-core:test
```
