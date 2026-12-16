plugins {
    kotlin("jvm") version "2.4.21"
    kotlin("plugin.serialization") version "2.4.21"
}
dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    implementation("javax.inject:javax.inject:1")
    testImplementation("junit:junit:4.13.2")
}
val production = tasks.register<Sync>("copyProductionShaderSources") {
    from("../../app/src/main/java") {
        include("com/ambient/tv/games/GameShaderPackStore.kt")
        // Host-owned shader model (frontend-independent since the module split).
        include("com/ambient/tv/games/RetroShaderConfig.kt")
        include("com/ambient/tv/games/GameShaderNativeGraph.kt")
        include("com/ambient/tv/games/GameShaderPackMigration.kt")
        include("com/ambient/tv/ui/games/GameUpscaleShaderSources.kt")
    }
    into(layout.buildDirectory.dir("generated/production"))
}
kotlin.sourceSets.named("main") {
    kotlin.srcDir(production)
}
tasks.test {
    maxHeapSize = "1536m"
    testLogging { events("passed", "failed", "skipped"); showStandardStreams = true }
}
