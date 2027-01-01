import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.compose.compiler)
}

kotlin {
    jvm {}
    sourceSets {
        all {
            // Same opt-ins as :shared (RepositoryManager and friends are @InternalAPI).
            languageSettings.optIn("com.lagradost.cloudstream3.InternalAPI")
            languageSettings.optIn("com.lagradost.cloudstream3.Prerelease")
        }
        jvmTest.dependencies {
            implementation(libs.kotlin.test)
        }
        jvmMain.dependencies {
            implementation(libs.bundles.compose)
            implementation(libs.bundles.coil) // coil + OkHttp fetcher, so posters load on desktop
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.coroutines.swing)
            implementation(libs.kotlinx.collections.immutable)
            implementation(compose.desktop.currentOs) {
                // compose.desktop.currentOs imports the wrong material 2, so we exclude it
                exclude(group = "org.jetbrains.compose.material", module = "material")
            }
            implementation(project(":shared"))
            implementation(project(":library"))
            implementation(libs.nicehttp) // downloads stream through the library's shared OkHttp client
            implementation(project(":androidShim"))
            implementation(libs.dex2jar.tools)
            implementation(libs.vlcj) // in-app player on libVLC (GPL-3.0); uses the VLC installed on the machine
            implementation(libs.jackson.module.kotlin)
            implementation(libs.newpipeextractor) // YouTube extraction; initialised at startup like Android's CommonActivity
        }
    }
}

// java.lang.System::load has been called by org.jetbrains.skiko.LibraryLoader in an unnamed module
tasks.withType<JavaExec> {
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

// Phase 1 check: load .cs3 extensions on the JVM and run search/load/loadLinks.
// ./gradlew :desktopApp:pluginSmokeTest -Pcs3=/abs/path/A.cs3,/abs/path/B.cs3 -Pquery="..."
tasks.register<JavaExec>("pluginSmokeTest") {
    group = "verification"
    val jvm = kotlin.jvm().compilations.getByName("main")
    dependsOn(jvm.compileTaskProvider)
    classpath = files(jvm.output.allOutputs, jvm.runtimeDependencyFiles)
    mainClass.set("com.lagradost.cloudstream4.plugins.PluginSmokeTestKt")
    // Keep extension SharedPreferences written during tests out of the user's real store.
    systemProperty("cloudstream.prefs.dir", layout.buildDirectory.dir("smoke-prefs").get().asFile.absolutePath)
    args(
        (project.findProperty("cs3") as String?) ?: "",
        (project.findProperty("query") as String?) ?: "night of the living dead",
        if (project.hasProperty("loadOnly")) "load-only" else "full",
    )
}

compose.desktop {
    application {
        mainClass = "com.lagradost.cloudstream4.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "CloudStream"
            // Set by the release workflow from the tag (v1.2.3 -> 1.2.3); MAJOR.MINOR.BUILD with MAJOR > 0 for .msi.
            packageVersion = (project.findProperty("appVersion") as String?) ?: "1.0.0"

            // Java modules bundled into the trimmed runtime. The first six come from
            // `./gradlew :desktopApp:suggestRuntimeModules`; the rest are used only by
            // extensions loaded at runtime, which that static check can't see:
            // jdk.zipfs (dex2jar writes converted jars via the zip FileSystem),
            // jdk.crypto.ec (elliptic-curve TLS for HTTPS sites), java.naming (DNS lookups).
            modules(
                "java.instrument", "java.management", "java.net.http", "java.sql",
                "jdk.dynalink", "jdk.unsupported",
                "jdk.zipfs", "jdk.crypto.ec", "java.naming",
                "jdk.httpserver", // StreamProxy: local read-ahead server for the player
            )

            // libVLC for the in-app player, when port/tools/fetch-vlc.sh has prepared it for this
            // platform; installers then need no separately installed VLC. Ends up in
            // compose.application.resources.dir/vlc.
            val vlcResources = layout.buildDirectory.dir("vlc-resources").get().asFile
            if (vlcResources.resolve("common/vlc").isDirectory) appResourcesRootDir.set(vlcResources)

            val iconsRoot = project.file("desktop-icons")
            macOS {
                // Same artwork as the Android launcher icon; see desktop-icons/README.md.
                iconFile.set(iconsRoot.resolve("icon-mac.icns"))
            }
            windows {
                iconFile.set(iconsRoot.resolve("icon-windows.ico"))
                // Register in Windows Start Menu (so Windows Search finds CloudStream) and create
                // a Desktop shortcut on install, plus allow choosing the install directory.
                menu = true
                menuGroup = "CloudStream"
                shortcut = true
                dirChooser = true
                // Stable GUID so newer .msi builds upgrade the existing install in place.
                upgradeUuid = "8a4e9f52-3c7b-4d1e-9b2a-6f0c1d8e4a73"
            }
            linux {
                iconFile.set(iconsRoot.resolve("icon-linux.png"))
            }
        }

        //buildTypes.release.proguard {
        //    configurationFiles.from(project.file("rules.pro"))
        //}
    }
}
// Headless check of the Extensions screen's install path: ./gradlew :desktopApp:repoSmokeTest
tasks.register<JavaExec>("repoSmokeTest") {
    group = "verification"
    description = "Fetch a repository, install one extension, search with it, then delete it."
    val jvm = kotlin.jvm().compilations.getByName("main")
    dependsOn(jvm.compileTaskProvider)
    classpath = files(jvm.output.allOutputs, jvm.runtimeDependencyFiles)
    mainClass.set("com.lagradost.cloudstream4.plugins.RepoSmokeTestKt")
    args = (project.findProperty("repoArgs") as String?)?.split("|") ?: emptyList()
    // Keep the test's plugin files away from the user's real data folder.
    systemProperty("user.home", layout.buildDirectory.dir("repo-smoke-home").get().asFile.absolutePath)
    systemProperty("cloudstream.prefs.dir", layout.buildDirectory.dir("repo-smoke-home/prefs").get().asFile.absolutePath)
}

// Writes libVLC's plugin cache (plugins.dat) into the bundled copy; run after port/tools/fetch-vlc.sh.
tasks.register<JavaExec>("vlcPluginCache") {
    group = "distribution"
    description = "Start the bundled libVLC once so it writes plugins.dat, for fast app starts."
    val jvm = kotlin.jvm().compilations.getByName("main")
    dependsOn(jvm.compileTaskProvider)
    classpath = files(jvm.output.allOutputs, jvm.runtimeDependencyFiles)
    mainClass.set("com.lagradost.cloudstream4.player.VlcCacheGenKt")
    systemProperty("compose.application.resources.dir", layout.buildDirectory.dir("vlc-resources/common").get().asFile.absolutePath)
}

// Headless check of the in-app player engine: ./gradlew :desktopApp:playerSmokeTest -Pcs3=<file> -Pquery=<text>
tasks.register<JavaExec>("playerSmokeTest") {
    group = "verification"
    description = "Play one real extension link through libVLC and check frames, seeking, speed and subtitle delay."
    val jvm = kotlin.jvm().compilations.getByName("main")
    dependsOn(jvm.compileTaskProvider)
    classpath = files(jvm.output.allOutputs, jvm.runtimeDependencyFiles)
    mainClass.set("com.lagradost.cloudstream4.player.PlayerSmokeTestKt")
    args = listOf(project.findProperty("cs3") as String? ?: "", project.findProperty("query") as String? ?: "apollo 11")
    systemProperty("user.home", layout.buildDirectory.dir("player-smoke-home").get().asFile.absolutePath)
}
