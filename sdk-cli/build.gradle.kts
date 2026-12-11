plugins {
    application
}

dependencies {
    implementation(project(":sdk-core"))
    implementation(project(":sdk-rules-builtins"))
    implementation(project(":sdk-template-plugin"))
    implementation("info.picocli:picocli:4.7.6")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.0")
}

application {
    mainClass.set("dev.moddersdream.port.cli.PortCli")
}

distributions {
    main {
        contents {
            exclude(
                "**/.gradle/**",
                "**/.idea/**",
                "**/.vscode/**",
                "**/build/**",
                "**/test-results/**",
                "**/reports/tests/**",
                "**/gradle/wrapper/**",
                "**/gradlew",
                "**/gradlew.bat",
                "**/*.iml"
            )
        }
    }
}
