rootProject.name = "terrasketch"

pluginManagement {
    repositories {
        maven("https://maven.neoforged.net/releases/")
        maven("https://maven.fabricmc.net/")
        mavenCentral()
        gradlePluginPortal()
    }
}

// Preparing a version of Minecraft takes a while. With -Pminecraft=26.2, for example, only that one is used.
val wanted = providers.gradleProperty("minecraft").orNull

include("core")

if (wanted == null || wanted == "1.21.1") {
    include("common")
    include("neoforge")
}

for (version in listOf("26.2", "26.3", "26.4")) {
    if (wanted == null || wanted == version) {
        include("fabric:$version")
    }
}
