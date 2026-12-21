import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.*
import java.util.zip.Deflater
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

val latchVersion = providers.gradleProperty("latchVersion").get()

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose.desktop.native.bridge)
}

// Native desktop app (SDL3 + Skia) on Linux and Windows, plus the JVM desktop
// target used to build and package the macOS app bundle (.dmg).
kotlin {
    jvm("desktop") {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }

    linuxX64 {
        binaries.all {
            // platform.posix asks for libcrypt.so.1, which this binary never
            // calls. --as-needed drops the DT_NEEDED so it starts on hosts with
            // only libcrypt.so.2.
            freeCompilerArgs += listOf("-linker-option", "--as-needed")
        }
    }

    mingwX64 {
        binaries.all {
            // GUI subsystem: no black console window behind the app.
            freeCompilerArgs += listOf("-linker-option", "-Wl,--subsystem,windows")
        }
    }

    sourceSets {
        val desktopMain by getting
        val desktopTest by getting

        commonMain.dependencies {
            implementation(project(":core"))

            // Official coordinates. The bridge plugin substitutes the port's
            // Kotlin/Native klibs on native targets.
            implementation("org.jetbrains.compose.runtime:runtime:${composeDesktopNative.composeRuntime}")
            implementation("org.jetbrains.compose.ui:ui:${composeDesktopNative.compose}")
            implementation("org.jetbrains.compose.foundation:foundation:${composeDesktopNative.compose}")
            implementation("org.jetbrains.compose.animation:animation:${composeDesktopNative.compose}")
            implementation("org.jetbrains.compose.material3:material3:${composeDesktopNative.composeMaterial3}")
            implementation("org.jetbrains.compose.components:components-resources:${composeDesktopNative.compose}")

            // material-kolor ships no native klib; the native source sets
            // provide the symbols Latch's theme calls, while desktopMain uses
            // material-kolor on JVM.
            implementation(libs.lifecycle.viewmodel.mp)
            implementation(libs.lifecycle.viewmodel.compose.mp)
            implementation(libs.lifecycle.runtime.compose.mp)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.kotlinx.coroutines.core)
        }

        desktopMain.dependencies {
            implementation(compose.desktop.currentOs)
            implementation(libs.kotlinx.coroutines.swing)
            implementation(libs.material.kolor)
            implementation(libs.jna)
            implementation(libs.jna.platform)
        }

        desktopTest.dependencies {
            implementation(kotlin("test"))
            implementation(compose.desktop.currentOs)
            implementation(compose.desktop.uiTestJUnit4)
        }

        linuxX64Main.dependencies {
            implementation("com.bitsycore.compose:desktop-native-window:${composeDesktopNative.version}")
        }

        mingwX64Main.dependencies {
            implementation("com.bitsycore.compose:desktop-native-window:${composeDesktopNative.version}")
        }
    }
}

// Compose Desktop renders through Skia offscreen here; without this the AWT
// toolkit tries to reach a display server and the tests fail on a CI runner.
tasks.named<Test>("desktopTest") {
    systemProperty("java.awt.headless", "true")
}

val smoke by tasks.registering(JavaExec::class) {
    group = "verification"
    description = "Runs the headless platform smoke test."
    mainClass.set("com.vinnovateit.latch.desktop.SmokeMainKt")
    classpath = files(
        layout.buildDirectory.dir("classes/kotlin/desktop/main"),
        layout.buildDirectory.dir("processedResources/desktop/main"),
        configurations.named("desktopRuntimeClasspath"),
    )
    dependsOn("desktopMainClasses", "assembleDesktopMainResources")
}

val generateComposePropertiesBin by tasks.registering {
    val outputFile = project.layout.buildDirectory.file("compose/tmp/checkRuntime/properties.bin")
    outputs.file(outputFile)
    doLast {
        val file = outputFile.get().asFile
        file.parentFile.mkdirs()
        val clazz = Class.forName("org.jetbrains.compose.desktop.application.internal.JvmRuntimeProperties")
        val ctor = clazz.getDeclaredConstructor(Int::class.javaPrimitiveType, Class.forName("java.util.List"))
        ctor.isAccessible = true
        val modules = listOf("java.base", "java.desktop", "java.logging", "jdk.crypto.ec", "java.management", "java.naming", "jdk.unsupported", "java.instrument")
        val instance = ctor.newInstance(21, modules)
        val fos = FileOutputStream(file)
        val oos = ObjectOutputStream(fos)
        try {
            oos.writeObject(instance)
        } finally {
            oos.close()
            fos.close()
        }
    }
}

tasks.matching { it.name == "checkRuntime" }.configureEach {
    enabled = false
}

tasks.matching { it.name == "createRuntimeImage" || it.name == "createReleaseRuntimeImage" }.configureEach {
    dependsOn(generateComposePropertiesBin)
}

configurations.matching { it.name.contains("mingwX64", ignoreCase = true) }.configureEach {
    resolutionStrategy.dependencySubstitution {
        substitute(module("androidx.room:room-runtime")).using(project(":roomstub"))
    }
    exclude(group = "androidx.sqlite", module = "sqlite-bundled")
}

compose.resources {
    publicResClass = false
    packageOfResClass = "com.vinnovateit.latch.desktop.resources"
    generateResClass = always
}

// One source of truth for the app icon: icons/latch.svg. GenerateIcon.java
// rasterises it with the build JDK alone -- Windows has no rsvg/ImageMagick.
val generatedIconDir = layout.buildDirectory.dir("generated/desktop-icons")
val generateDesktopIcons = tasks.register("generateDesktopIcons") {
    val svg = layout.projectDirectory.file("icons/latch.svg")
    val generator = layout.projectDirectory.file("icons/GenerateIcon.java")
    inputs.files(svg, generator)
    outputs.dir(generatedIconDir)
    doLast {
        val java = listOf(System.getProperty("java.home"), "bin", "java").joinToString(File.separator)
        val command = listOf(
            java, generator.asFile.absolutePath,
            svg.asFile.absolutePath, generatedIconDir.get().asFile.absolutePath,
        )
        val process = ProcessBuilder(command).inheritIO().start()
        if (process.waitFor() != 0) error("Failed to generate desktop icons from latch.svg")
    }
}
tasks.configureEach {
    if (name in setOf(
            "generateComposeNativeIconBlobs",
            "generateComposeNativeIco",
            "compileComposeNativeIconResource",
            "packageDmg",
            "packageReleaseDmg",
            "createDistributable",
            "createReleaseDistributable",
        )
    ) dependsOn(generateDesktopIcons)
}
tasks.withType<org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask>().configureEach {
    dependsOn(generateDesktopIcons)
}

compose.desktop {
    application {
        mainClass = "com.vinnovateit.latch.desktop.MainKt"

        jvmArgs += listOf(
            "-Xms32m",
            "-Xmx256m",
            "-XX:MetaspaceSize=96m",
            "-XX:MaxMetaspaceSize=256m",
            "-Dfile.encoding=UTF-8",
        )

        // ProGuard is disabled for Desktop builds to prevent JVM stackmap
        // verification errors (VerifyError) and keep SmokeMainKt available for
        // release image qualification.
        buildTypes.release.proguard {
            isEnabled.set(false)
        }

        nativeDistributions {
            targetFormats(TargetFormat.Dmg)
            packageName = "Latch"
            packageVersion = latchVersion
            description = "Auto-login for VIT hostel Wi-Fi"
            vendor = "VinnovateIT"
            copyright = "(c) 2026 VinnovateIT"

            modules("java.management", "java.naming", "jdk.unsupported", "java.instrument")

            macOS {
                bundleID = "com.vinnovateit.latch"
                dockName = "Latch"
                appCategory = "public.app-category.utilities"
                iconFile.set(generatedIconDir.map { it.file("latch.icns") })
                minimumSystemVersion = "12.0"
                infoPlist {
                    extraKeysRawXml = """
                        <key>NSLocationUsageDescription</key>
                        <string>Latch reads the name of your Wi-Fi network so that it only signs in on VIT Wi-Fi. macOS treats the network name as location information.</string>
                        <key>NSLocationWhenInUseUsageDescription</key>
                        <string>Latch reads the name of your Wi-Fi network so that it only signs in on VIT Wi-Fi. macOS treats the network name as location information.</string>
                    """.trimIndent()
                }
            }
        }
    }

    native {
        entryPoint = "com.vinnovateit.latch.desktop.main"
        icon {
            light.from(
                generatedIconDir.map { it.file("latch-32.png").asFile.absolutePath }.get(),
                generatedIconDir.map { it.file("latch-128.png").asFile.absolutePath }.get(),
            )
        }
        // The app sets Satoshi/MODERNIZ explicitly on every Text style. Skip the
        // port's ~6MB bundled Noto fonts; any unspecified family falls back to
        // the OS sans-serif via Skia's system font manager.
        fonts {
            bundleNotoSans.set(false)
            bundleNotoSansItalic.set(false)
            bundleNotoSansMono.set(false)
        }
    }
}

/**
 * Packages the native executable plus its data.kres resource bundle into a
 * single .tar.gz, mirroring the old JVM release's "latch-<version>-linux-x64"
 * wrapper layout so install.sh keeps working.
 */
tasks.register<Tar>("packageNativeReleaseTarGz") {
    group = "compose desktop"
    description = "Packages the native Linux distributable into a .tar.gz archive"
    dependsOn("linkReleaseExecutableLinuxX64", "packageReleaseComposeResourcesLinuxX64", "generateDesktopIcons")

    archiveFileName.set("latch-$latchVersion-linux-x64.tar.gz")
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))
    compression = Compression.GZIP

    from(layout.buildDirectory.file("bin/linuxX64/releaseExecutable/desktop.kexe")) {
        into("latch-$latchVersion/bin")
        rename { "Latch" }
        filePermissions { unix(0b111101101) } // 0755
    }
    from(layout.buildDirectory.file("bin/linuxX64/releaseExecutable/data.kres")) {
        into("latch-$latchVersion/bin")
    }
    // install.sh writes a desktop entry pointing at lib/Latch.png; ship it.
    from(generatedIconDir.map { it.file("latch-128.png") }) {
        into("latch-$latchVersion/lib")
        rename { "Latch.png" }
    }

    // Gradle's Tar always uses the default gzip level. Recompress at the
    // strongest level so the download is as small as possible; the archive
    // name and layout stay identical, so install.sh and CI need no changes.
    doLast {
        val archive = destinationDirectory.get().asFile.resolve(archiveFileName.get())
        val recompressed = File.createTempFile("latch-gzip-", ".tar.gz", archive.parentFile)
        GZIPInputStream(archive.inputStream()).use { input ->
            GZIPOutputStream(recompressed.outputStream(), Deflater.BEST_COMPRESSION).use { output ->
                input.copyTo(output, 64 * 1024)
            }
        }
        check(archive.delete() && recompressed.renameTo(archive)) { "Cannot recompress $archive" }
        println("Linux archive: ${archive.name} (${archive.length()} bytes, gzip level 9)")
    }
}

/**
 * Compressed per-user MSI for the native Windows executable. WiX embeds a
 * high-compression cabinet in the package, so the installer is a single file.
 */
tasks.register("packageNativeMsiMingwX64") {
    group = "compose desktop"
    description = "Builds a compressed native Windows MSI with WiX"
    dependsOn(
        "linkReleaseExecutableMingwX64",
        "provisionSkikoDllReleaseMingwX64",
        "provisionSkikoIcuReleaseMingwX64",
        "packageReleaseComposeResourcesMingwX64",
        "generateDesktopIcons",
    )

    val stageDir = layout.buildDirectory.dir("msi-stage")
    val nativeDir = layout.buildDirectory.dir("bin/mingwX64/releaseExecutable")
    val wxs = layout.projectDirectory.file("packaging/windows/LatchNative.wxs")
    val output = layout.buildDirectory.file("distributions/latch-native-$latchVersion-windows-x64.msi")
    inputs.files(wxs, nativeDir, generatedIconDir)
    outputs.file(output)

    doLast {
        val stage = stageDir.get().asFile
        stage.mkdirs()
        listOf("data.kres", "icudtl.dat", "skiko-windows-x64.dll").forEach { name ->
            nativeDir.get().asFile.resolve(name).copyTo(stage.resolve(name), overwrite = true)
        }
        nativeDir.get().asFile.resolve("desktop.exe").copyTo(stage.resolve("Latch.exe"), overwrite = true)
        generatedIconDir.get().asFile.resolve("latch.ico").copyTo(stage.resolve("latch.ico"), overwrite = true)

        output.get().asFile.parentFile.mkdirs()
        val command = listOf(
            "wix", "build", "-arch", "x64", "-dcl", "high", "-ext", "WixToolset.UI.wixext",
            "-d", "Version=$latchVersion",
            "-d", "SourceDir=${stage.absolutePath}",
            "-o", output.get().asFile.absolutePath,
            wxs.asFile.absolutePath,
        )
        val process = ProcessBuilder(command).inheritIO().start()
        if (process.waitFor() != 0) error("WiX failed to build the native MSI")
        println("Windows MSI: ${output.get().asFile.name} (${output.get().asFile.length()} bytes, high compression)")
    }
}
