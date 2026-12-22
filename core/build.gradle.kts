plugins {
    id("terrasketch-base")
}

// Built by Cargo, see the native folder. Without it, the slower search in Java is used.
sourceSets.main {
    resources.srcDir(rootProject.file("native/libs"))
}
