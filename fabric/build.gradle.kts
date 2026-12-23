import net.fabricmc.loom.api.LoomGradleExtensionAPI

/** Files of the 1.21.1 version that only need other names to work here. */
val reused = listOf(
    "TerraSketch",
    "client/ScreenButtons",
    "client/Settings",
    "client/graphics/GraphicsScout",
    "client/gui/TerraSketchScreen",
    "client/gui/WorldPreview",
    "preview/ChunkSnapshot",
    "preview/PreviewWorld",
    "preview/Rings",
    "worldgen/BiomeSurfaces",
    "worldgen/GeneratorTerrain",
    "worldgen/PointFormula",
    "worldgen/SearchWorlds",
    "worldgen/SeededBiomes",
    "worldgen/StructurePlaces",
)

/** The same for the version before Mojang rewrote world generation. */
val reusedUntil262 = listOf(
    "client/graphics/GraphicsCard",
    "worldgen/FastClimate",
    "worldgen/FastNoises",
    "worldgen/FormulaExport",
    "worldgen/Formulas",
    "worldgen/Lithostitched",
    "worldgen/NoiseWiring",
    "worldgen/OriginalFormulas",
    "worldgen/PointReading",
    "worldgen/SeedBiomeSource",
    "worldgen/SeededCells",
    "worldgen/SeededInjectors",
)

/** What Mojang renamed between 1.21.1 and 26.2. */
val renames = listOf(
    "net.minecraft.resources.ResourceLocation" to "net.minecraft.resources.Identifier",
    "ResourceLocation." to "Identifier.",
    "ResourceLocation " to "Identifier ",
    "key.location()" to "key.identifier()",
    ".orElseThrow().location()" to ".orElseThrow().identifier()",
    "net.minecraft.Util;" to "net.minecraft.util.Util;",
    "registryOrThrow(" to "lookupOrThrow(",
    "getMinBuildHeight()" to "getMinY()",
    "getMaxBuildHeight()" to "getMaxY() + 1",
    "I18n.exists(" to "net.minecraft.locale.Language.getInstance().has(",
    "DensityFunction.HOLDER_HELPER_CODEC" to "DensityFunction.CODEC",
    "initialDensityWithoutJaggedness()" to "preliminarySurfaceLevel()",
    ".dimensions().getOrThrow(" to ".dimensions().getValueOrThrow(",
    // Only decides from which height on the map shows snow.
    "coldEnoughToSnow(pos)" to "coldEnoughToSnow(pos, 63)",
    "ChunkPos.asLong(" to "ChunkPos.pack(",
    ".toLong()" to ".pack()",
    "chunk.getMinSection()" to "chunk.getMinSectionY()",
    "net.minecraft.client.gui.GuiGraphics;" to "net.minecraft.client.gui.GuiGraphicsExtractor;",
    "GuiGraphics graphics" to "GuiGraphicsExtractor graphics",
    "minecraft.setScreen(" to "minecraft.gui.setScreen(",
    "Minecraft.getInstance().setScreen(" to "Minecraft.getInstance().gui.setScreen(",
    "Minecraft.getInstance().tell(" to "Minecraft.getInstance().schedule(",
    "openFresh(Minecraft.getInstance(), title)" to "openFresh(Minecraft.getInstance(), () -> Minecraft.getInstance().gui.setScreen(title))",
)

/** The place of a chunk became a record. */
val chunkPlace = Regex("""\b(pos|center|chunk)(\(\))?\.([xz])\b(?!\()""")

/** The drawing library moved out of the game in 26.3. The shared files use the new places. */
val movedIn263 = file("moved-in-26.3.txt").readLines().map { it.split(" ") }.map { it[0] to it[1] }

/** Smaller things that the shared files write in the newer way. */
val renamesFor262 = movedIn263 + listOf(
    "datapackWorldRegistries()" to "datapackWorldgen()",
    "com.mojang.authlib.services.ServicesKeySet" to "com.mojang.authlib.yggdrasil.ServicesKeySet",
)

/** What the files of 1.21.1 need in addition since 26.3. */
val renamesSince263 = renames + listOf(
    "getServer().getStructureManager()" to "getServer().getStructureTemplateManager()",
    "ChunkStatus.NOISE" to "ChunkStatus.TERRAIN",
)

/** What only the smoke test needs in 26.4, where chunks remember the biomes that noise chose for a while next to the final ones. */
val testRenamesFor264 = listOf(
    "var biome = level.getChunk(chunkX, chunkZ, ChunkStatus.BIOMES).getNoiseBiome(x >> 2, 100 >> 2, z >> 2);" to
"""var source = level.getChunkSource();
            var part = level.getChunk(chunkX, chunkZ, ChunkStatus.NOISE_BIOMES);
            // Finished chunks only have the final ones.
            var noiseBiomes = part instanceof net.minecraft.world.level.chunk.ProtoChunk proto && proto.getNoiseBiomeChunk() != null ? proto.getNoiseBiomeChunk()
                    : source.getGenerator().getBiomeSource().createResolver(source.randomState().createClimateSampler(
                            net.minecraft.world.level.levelgen.densityfunction.SamplerContext.EMPTY_UNCACHED));
            var biome = noiseBiomes.getNoiseBiome(x >> 2, 100 >> 2, z >> 2);""",
    "entry.getValue().isValid()" to "entry.getValue() != null",
    ", 0, 0))" to ", 0, 0, false))",
)

/** The same for what changed in 26.4. */
val renamesFor264 = listOf(
    "com.mojang.renderpearl.api.pipeline.RenderPipeline;" to "com.mojang.blaze3d.pipeline.RenderPipeline;",
    "com.mojang.renderpearl.api.vertex.VertexFormat;" to "com.mojang.blaze3d.vertex.VertexFormat;",
    "world.level.biome.BiomeResolver;" to "world.level.biome.NoiseBiomeResolver;",
    "BiomeResolver createResolver(" to "NoiseBiomeResolver createResolver(",
    "new NotificationManager())" to "new NotificationManager(), DEFAULT_MIN_REKEY_TIME_MS)",
)

fun rename(line: String, names: List<Pair<String, String>>): String = names.fold(line) { text, (from, to) -> text.replace(from, to) }

subprojects {
    apply(plugin = "terrasketch-base")
    apply(plugin = "net.fabricmc.fabric-loom")

    val minecraft = name
    val isOld = minecraft == "26.2"
    val isNewest = minecraft == "26.4"
    version = BuildConfig.createVersionString(project, minecraft)

    extensions.configure<BasePluginExtension> {
        archivesName = "terrasketch-fabric"
    }

    extensions.configure<JavaPluginExtension> {
        toolchain.languageVersion = JavaLanguageVersion.of(25)
    }

    val bundled: Configuration by configurations.creating {
        isCanBeConsumed = false
        isTransitive = false

        attributes {
            attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
            attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
        }
    }

    dependencies {
        "minecraft"("com.mojang:minecraft:$minecraft")
        "implementation"("net.fabricmc:fabric-loader:${BuildConfig.FABRIC_LOADER_VERSION}")
        "implementation"("net.fabricmc.fabric-api:fabric-api:${BuildConfig.FABRIC_API_VERSIONS[minecraft]}")
        "implementation"(project(":core"))
        bundled(project(":core"))
    }

    val sources = tasks.register<Sync>("renameSources") {
        into(layout.buildDirectory.dir("renamed"))
        inputs.property("names", (renamesSince263 + renamesFor262 + renamesFor264).toString())

        val files = if (isOld) reused + reusedUntil262 else reused
        val names = if (isOld) renames else renamesSince263
        from(rootProject.file("common/src/main/java")) {
            val place = chunkPlace
            include(files.map { "io/github/clonnix/terrasketch/$it.java" })
            filter { line -> rename(line, names).replace(place, "$1$2.$3()") }
        }

        val moved = if (isOld) renamesFor262 else if (isNewest) renamesFor264 else listOf()
        from(listOfNotNull("shared", if (isNewest) null else "until-26.3", if (isOld) null else "since-26.3").map { rootProject.file("fabric/$it/src/main/java") }) {
            filter { line -> rename(line, moved) }
        }
    }

    val smokeTestSources = tasks.register<Sync>("renameSmokeTestSources") {
        into(layout.buildDirectory.dir("renamedSmokeTest"))
        inputs.property("names", (renamesSince263 + renamesFor262 + renamesFor264 + testRenamesFor264).toString())

        val names = (if (isOld) renames else renamesSince263) + (if (isNewest) testRenamesFor264 else listOf())
        val place = chunkPlace
        from(rootProject.file("neoforge/src/smokeTest/java")) {
            include("**/SmokeTest.java", "**/TestPack.java")
            filter { line -> rename(line, names).replace(place, "$1$2.$3()") }
        }

        val moved = if (isOld) renamesFor262 else if (isNewest) renamesFor264 + testRenamesFor264 else listOf()
        from(rootProject.file("fabric/shared/src/smokeTest/java")) {
            filter { line -> rename(line, moved) }
        }
    }

    val sets = extensions.getByType<SourceSetContainer>()
    val main = sets["main"]
    main.java.srcDir(sources)
    main.resources.srcDir("../shared/src/main/resources")
    main.resources.srcDir(rootProject.file("common/src/main/resources"))

    // A second mod that plays through the first one. Never released.
    val smokeTest = sets.create("smokeTest") {
        java.srcDir(smokeTestSources)
        resources.srcDir("../shared/src/smokeTest/resources")
        compileClasspath += main.output + main.compileClasspath
        runtimeClasspath += main.output + main.runtimeClasspath
    }

    extensions.configure<LoomGradleExtensionAPI> {
        accessWidenerPath = file("src/main/resources/terrasketch.classtweaker")

        mods {
            create("terrasketch") {
                sourceSet(main)
                sourceSet(project(":core").extensions.getByType<SourceSetContainer>()["main"])
            }
            create("terrasketch_smoketest") {
                sourceSet(smokeTest)
            }
        }

        runs {
            create("smokeTest") {
                client()
                source(smokeTest)
                runDir("run/smoketest")
                property("terrasketch.allowSlowGraphics", System.getenv("SMOKE_TEST_GRAPHICS") ?: "false")
            }
        }
    }

    tasks.withType<JavaCompile>().configureEach {
        options.release = 25
        options.compilerArgs.add("-Xmaxerrs")
        options.compilerArgs.add("1000")
    }

    tasks.named<ProcessResources>("processResources") {
        // Only for NeoForge.
        exclude("META-INF/accesstransformer.cfg", "assets/minecraft/shaders/**")
        val properties = mapOf("version" to project.version.toString(), "minecraft" to minecraft)
        inputs.properties(properties)

        filesMatching("fabric.mod.json") {
            expand(properties)
        }
    }

    tasks.named<Jar>("jar") {
        duplicatesStrategy = DuplicatesStrategy.FAIL
        destinationDirectory = rootProject.layout.buildDirectory.dir("mods")
        dependsOn(bundled)

        from(provider { bundled.map { zipTree(it) } }) {
            exclude("META-INF/MANIFEST.MF")
        }
    }
}
