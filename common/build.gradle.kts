plugins {
    id("terrasketch-base")
    id("net.neoforged.moddev")
}

dependencies {
    api(project(":core"))
}

neoForge {
    // Plain Minecraft without a mod loader, so nothing in here can depend on NeoForge by accident.
    neoFormVersion = BuildConfig.NEOFORM_VERSION
}
