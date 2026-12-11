val requiredGradleVersion = "8.10.2"
if (gradle.gradleVersion != requiredGradleVersion) {
    throw GradleException(
        "This workspace requires Gradle $requiredGradleVersion. Run it with the Gradle wrapper."
    )
}

rootProject.name = "modders-dream-port-sdk"

include(
    "sdk-core",
    "sdk-cli",
    "sdk-rules-builtins",
    "sdk-template-plugin",
)
