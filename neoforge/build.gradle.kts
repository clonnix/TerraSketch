plugins {
    id("terrasketch-base")
    id("net.neoforged.moddev")
}

// The modules that are packed into the mod file.
val bundled: Configuration by configurations.creating {
    isCanBeConsumed = false
    isTransitive = false

    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
    }
}

dependencies {
    compileOnly(project(":core"))
    compileOnly(project(":common"))
    bundled(project(":core"))
    bundled(project(":common"))
}

// A second mod that plays through the first one. Only used by the smokeTest run, never released.
val smokeTest: SourceSet by sourceSets.creating

dependencies {
    "smokeTestCompileOnly"(project(":core"))
    "smokeTestCompileOnly"(project(":common"))
}

neoForge {
    version = BuildConfig.NEOFORGE_VERSION
    accessTransformers.from(project(":common").file("src/main/resources/META-INF/accesstransformer.cfg"))
    addModdingDependenciesTo(smokeTest)

    val terrasketch = mods.create("terrasketch") {
        sourceSet(sourceSets.main.get())
        sourceSet(project(":core").sourceSets.main.get())
        sourceSet(project(":common").sourceSets.main.get())
    }
    val terrasketchSmokeTest = mods.create("terrasketch_smoketest") {
        sourceSet(smokeTest)
    }

    runs {
        create("client") {
            client()
            loadedMods = setOf(terrasketch)
        }

        create("smokeTest") {
            client()
            sourceSet = smokeTest
            loadedMods = setOf(terrasketch, terrasketchSmokeTest)
            gameDirectory = layout.projectDirectory.dir("run/smoketest")
            // Runners have no graphics card, but a slow imitation is good enough to test with.
            systemProperty("terrasketch.allowSlowGraphics", System.getenv("SMOKE_TEST_GRAPHICS") ?: "false")
        }
    }
}

tasks {
    processResources {
        val properties = mapOf(
            "version" to project.version.toString(),
            "minecraft" to BuildConfig.MINECRAFT_VERSION,
        )
        inputs.properties(properties)

        filesMatching("META-INF/neoforge.mods.toml") {
            expand(properties)
        }
    }

    jar {
        duplicatesStrategy = DuplicatesStrategy.FAIL
        destinationDirectory = rootProject.layout.buildDirectory.dir("mods")
        dependsOn(bundled)

        from(provider { bundled.map { zipTree(it) } }) {
            exclude("META-INF/MANIFEST.MF")
        }
    }
}
