sourceSets {
    named("main") {
        java.srcDirs("src/main/java")
        resources.srcDirs("src/main/resources")
    }
}

dependencies {
    implementation(project(":sdk-core"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.0")
}
