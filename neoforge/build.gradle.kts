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

neoForge {
    version = BuildConfig.NEOFORGE_VERSION
    accessTransformers.from(project(":common").file("src/main/resources/META-INF/accesstransformer.cfg"))

    runs {
        create("client") {
            client()
        }
    }

    mods {
        create("terrasketch") {
            sourceSet(sourceSets.main.get())
            sourceSet(project(":core").sourceSets.main.get())
            sourceSet(project(":common").sourceSets.main.get())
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
