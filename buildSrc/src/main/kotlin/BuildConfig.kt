import org.gradle.api.Project

object BuildConfig {
    const val MINECRAFT_VERSION = "1.21.1"
    const val NEOFORM_VERSION = "1.21.1-20240808.144430"
    const val NEOFORGE_VERSION = "21.1.267"

    const val FABRIC_LOADER_VERSION = "0.20.1"
    val FABRIC_API_VERSIONS = mapOf(
        "26.2" to "0.161.2+26.2",
        "26.3" to "0.170.0+26.3",
        "26.4" to "0.169.4+26.4",
    )

    // https://semver.org/
    const val MOD_VERSION = "0.1.0"

    /** For example 0.1.0+mc1.21.1-build.12, or 0.1.0+mc1.21.1 for a release. */
    fun createVersionString(project: Project, minecraft: String = MINECRAFT_VERSION): String {
        val version = "$MOD_VERSION+mc$minecraft"

        if (project.hasProperty("build.release")) {
            return version
        }

        return "$version-" + (System.getenv("GITHUB_RUN_NUMBER")?.let { "build.$it" } ?: "local")
    }
}
