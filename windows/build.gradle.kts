plugins {
    kotlin("jvm") version "2.4.21"
    kotlin("plugin.compose") version "2.4.21"
    id("org.jetbrains.compose") version "1.13.0"
}

version = "1.0.10"
val onWindows = System.getProperty("os.name").startsWith("Windows")
// A second place for the results, so that trying something out doesn't disturb tests that are running.
findProperty("surgeOut")?.let { layout.buildDirectory = file(it) }

dependencies {
    implementation(compose.desktop.common)
    implementation("org.jetbrains.compose.material3:material3:1.13.0")
    implementation("org.jetbrains.compose.material:material-icons-extended:1.7.3")
    implementation("com.materialkolor:material-kolor:5.0.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("org.json:json:20261213")
    implementation("org.jsoup:jsoup:1.24.1")
    implementation("org.libtorrent4j:libtorrent4j:2.1.0-39")
    implementation("com.google.zxing:core:3.6.0")
    runtimeOnly(if (project.hasProperty("windows") || onWindows) compose.desktop.windows_x64 else compose.desktop.linux_x64)

    testImplementation(kotlin("test-junit"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    testImplementation("org.jetbrains.compose.ui:ui-test-junit4:1.13.0")
}

kotlin {
    jvmToolchain(21)
    compilerOptions { freeCompilerArgs.addAll("-Xannotation-default-target=param-property"); optIn.addAll("androidx.compose.material3.ExperimentalMaterial3Api", "androidx.compose.material3.ExperimentalMaterial3ExpressiveApi", "androidx.compose.ui.ExperimentalComposeUiApi", "androidx.compose.foundation.ExperimentalFoundationApi") }
}

tasks.processResources {
    val v = version.toString()
    inputs.property("version", v)
    filesMatching("version.txt") { expand("version" to v) }
}

tasks.test {
    maxHeapSize = "1200m"
    // Each class of tests has a Java of its own.
    forkEvery = 1
    maxParallelForks = 3
    systemProperty("surge.native", file(if (onWindows) "native/windows" else "native/linux").path)
    systemProperty("sun.net.http.allowRestrictedHeaders", "true")
    systemProperty("java.awt.headless", "true")
    environment("JAVA_TOOL_OPTIONS", "")
    testLogging { events("failed", "skipped"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL; showStandardStreams = project.hasProperty("talk") }
}

/** Runs Surge from here, for trying it out. */
tasks.register<JavaExec>("start") {
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "com.surge.dm.MainKt"
    systemProperty("surge.native", file(if (onWindows) "native/windows" else "native/linux").path)
}

/** Everything the program needs, in one folder. */
tasks.register("collect") {
    dependsOn("jar")
    val out = layout.buildDirectory.dir("app").get().asFile
    val own = tasks.named<Jar>("jar").flatMap { it.archiveFile }
    val libs = configurations.runtimeClasspath.get().incoming.artifacts
    doLast {
        out.deleteRecursively(); out.mkdirs()
        own.get().asFile.copyTo(out.resolve("surge.jar"))
        libs.artifacts.forEach { a ->
            val g = (a.id.componentIdentifier as? org.gradle.api.artifacts.component.ModuleComponentIdentifier)?.group ?: "local"
            a.file.copyTo(out.resolve(g + "." + a.file.name), overwrite = false)
        }
    }
}

/** Where all parts for the tests are, to run a single one without Gradle. */
tasks.register("testPath") { val p = sourceSets.test.get().runtimeClasspath; doLast { println(p.asPath) } }
