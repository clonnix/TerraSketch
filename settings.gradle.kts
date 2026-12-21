rootProject.name = "terrasketch"

pluginManagement {
    repositories {
        maven("https://maven.neoforged.net/releases/")
        gradlePluginPortal()
    }
}

include("core")
include("common")
include("neoforge")
