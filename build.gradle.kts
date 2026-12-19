plugins {
    base
}

allprojects {
    group = "dev.moddersdream.port"
    version = "0.1.0"

    repositories {
        mavenCentral()
    }
}

subprojects {
    apply(plugin = "java-library")

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.release.set(17)
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
    }
}

tasks.register<JavaExec>("port") {
    group = "porting"
    description = "Run a Minecraft mod migration"
    dependsOn(":sdk-cli:classes")
    classpath = project(":sdk-cli").extensions
        .getByType<org.gradle.api.plugins.JavaPluginExtension>()
        .sourceSets.getByName("main").runtimeClasspath
    mainClass.set("dev.moddersdream.port.cli.PortCli")

    doFirst {
        val cliArgs = mutableListOf<String>()
        providers.gradleProperty("from").orNull?.let { cliArgs.addAll(listOf("--from", it)) }
        providers.gradleProperty("to").orNull?.let { cliArgs.addAll(listOf("--to", it)) }
        providers.gradleProperty("fromNamespace").orNull?.let { cliArgs.addAll(listOf("--from-namespace", it)) }
        providers.gradleProperty("toNamespace").orNull?.let { cliArgs.addAll(listOf("--to-namespace", it)) }
        providers.gradleProperty("projectPath").orNull?.let { cliArgs.addAll(listOf("--project", it)) }
        providers.gradleProperty("output").orNull?.let { cliArgs.addAll(listOf("--output", it)) }
        if (providers.gradleProperty("dryRun").orNull == "true") cliArgs.add("--dry-run")
        if (providers.gradleProperty("apply").orNull == "true") cliArgs.add("--apply")
        if (providers.gradleProperty("help").orNull == "true") cliArgs.add("--help")
        args = cliArgs
    }
}

tasks.register<Zip>("packageCleanSource") {
    group = "distribution"
    description = "Package workspace sources and Gradle wrapper without generated output"
    archiveFileName.set("moddersdream-sdk-source.zip")
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))
    from(rootDir) {
        include(
            "**/src/**",
            "gradle/**",
            "gradlew*",
            "settings.gradle*",
            "**/build.gradle*",
            "gradle.properties",
            "porting.yml",
            "README*",
            ".gitignore"
        )
        exclude(
            "**/.gradle/**",
            "**/build/**",
            "**/.git/**",
            "**/*.zip",
            "**/*.tar"
        )
    }
}

tasks.register("createPortModule") {
    group = "porting"
    description = "Scaffold a declarative rule module for a Minecraft version hop"
    doLast {
        val from = providers.gradleProperty("from").orNull
            ?: throw GradleException("Provide -Pfrom=<version>, for example -Pfrom=1.21.1")
        val to = providers.gradleProperty("to").orNull
            ?: throw GradleException("Provide -Pto=<version>, for example -Pto=1.21.4")
        val versionPattern = Regex("\\d+\\.\\d+(?:\\.\\d+)?")
        require(versionPattern.matches(from) && versionPattern.matches(to)) {
            "Versions must use numeric Minecraft version notation (for example 1.21.1)"
        }

        val file = project(":sdk-rules-builtins").file(
            "src/main/resources/rules/$from-to-$to.yml"
        )
        if (file.exists()) {
            throw GradleException("Rule file already exists: ${file.relativeTo(rootDir)}")
        }
        file.parentFile.mkdirs()
        file.writeText(
            """
            # Declarative rules for Minecraft $from -> $to.
            # Add only transformations that are safe to apply mechanically.
            version:
              from: "$from"
              to: "$to"
            classRenames: {}
            methodRenames: {}
            identifierRenames: {}
            jsonKeyMappings: {}
            resourcePathMappings: {}
            packFormatMappings: {}
            textReplacements: []
            assetMoves: []
            manualFlags: []
            """.trimIndent() + "\n",
            Charsets.UTF_8
        )
        println("Created ${file.relativeTo(rootDir)}")
    }
}
