// ZOUKAN -->
// Zoukan's installers (Phase 7 of the desktop port): an MSI for Windows x64 and a DMG for macOS on
// Apple Silicon, each with its own Java runtime. Applied from build.gradle.kts. RELEASING.md has
// the steps, the signing setup and the clean-install checks.
//
//   ./gradlew :desktop:createDistributable   the app folder (Zoukan/, Zoukan.app) for this OS
//   ./gradlew :desktop:packageMsi            Windows: build/packaging/installers/Zoukan-<v>-windows-x64.msi
//   ./gradlew :desktop:packageDmg            macOS: build/packaging/installers/Zoukan-<v>-macos-arm64.dmg
//   ./gradlew :desktop:notarizeDmg           macOS: notarize and staple the DMG
//   ./gradlew :desktop:packageInstaller      the installer for this OS
//
// The runtime comes from -Pzoukan.packageJdk=<JDK home> or ZOUKAN_PACKAGE_JDK (JetBrains Runtime 21
// for releases), else the JDK running Gradle. It must be a full JDK 21 with jmods/, jlink and
// jpackage.
//
// Signing (all optional; without it the build is unsigned and says so):
//   Windows  ZOUKAN_WINDOWS_SIGN_PFX + ZOUKAN_WINDOWS_SIGN_PASSWORD, or ZOUKAN_WINDOWS_SIGN_THUMBPRINT
//            (a certificate in the user's store, also tokens and cloud HSMs); ZOUKAN_WINDOWS_SIGNTOOL
//            when signtool.exe is not in the Windows SDK or on the PATH; ZOUKAN_WINDOWS_TIMESTAMP_URL
//   macOS    ZOUKAN_MAC_SIGN_IDENTITY ("Developer ID Application: Name (TEAMID)"), optional
//            ZOUKAN_MAC_KEYCHAIN; notarization: ZOUKAN_NOTARY_PROFILE (a notarytool keychain
//            profile) or ZOUKAN_NOTARY_APPLE_ID + ZOUKAN_NOTARY_PASSWORD + ZOUKAN_NOTARY_TEAM_ID
// Each also works as a Gradle property: zoukan.windows.signPfx, zoukan.mac.signIdentity, and so on.

import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import java.net.URI
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

val zoukanVersion = extra["zoukanVersion"] as String
val zoukanHostVersion = extra["zoukanHostVersion"] as Int

@Suppress("UNCHECKED_CAST")
val zoukanJvmFlags = extra["zoukanJvmFlags"] as List<String>

val appName = "Zoukan"
val bundleId = "app.zoukan.desktop"

// Never change: it lets a newer MSI replace an installed one
val upgradeUuid = "6762535d-afc5-4a16-a385-a163ff7585fb"

val osName = System.getProperty("os.name").lowercase()
val isWindows = osName.startsWith("windows")
val isMac = osName.startsWith("mac")
val archId = when (val a = System.getProperty("os.arch").lowercase()) {
    "amd64", "x86_64" -> "x64"
    "aarch64", "arm64" -> "arm64"
    else -> a
}
val platformId = "${if (isWindows) {
    "windows"
} else if (isMac) {
    "macos"
} else {
    "linux"
}}-$archId"

fun setting(property: String, env: String): String? =
    (providers.gradleProperty(property).orNull ?: System.getenv(env))?.takeIf { it.isNotBlank() }

val packageJdk: File = File(setting("zoukan.packageJdk", "ZOUKAN_PACKAGE_JDK") ?: System.getProperty("java.home"))
fun jdkTool(name: String) = File(packageJdk, "bin/$name${if (isWindows) ".exe" else ""}").absolutePath

val packagingDir = layout.buildDirectory.dir("packaging")
val launcherPropsDir = packagingDir.map { it.dir("launcher-props") }
val launcherInputDir = packagingDir.map { it.dir("launcher-input") }
val bundledDir = packagingDir.map { it.dir("bundled") }
val updatesOutDir = packagingDir.map { it.dir("updates") }
val runtimeDir = packagingDir.map { it.dir("runtime") }
val appImageDir = packagingDir.map { it.dir("app") }
val installersDir = packagingDir.map { it.dir("installers") }

/** Runs a tool, failing the build with its output (secrets masked) when it fails. */
fun run(
    args: List<String>,
    secrets: List<String?> = emptyList(),
    env: Map<String, String> = emptyMap(),
    workingDir: File? = null,
): String {
    val process = ProcessBuilder(args).redirectErrorStream(true).apply {
        environment().putAll(env)
        workingDir?.let { directory(it) }
    }.start()
    val output = process.inputStream.bufferedReader().readText()
    val code = process.waitFor()
    fun mask(text: String) = secrets.filterNotNull().filter { it.isNotEmpty() }.fold(text) { t, s -> t.replace(s, "***") }
    if (code != 0) {
        throw GradleException("${File(args.first()).name} failed ($code): ${mask(args.joinToString(" "))}\n${mask(output)}")
    }
    return output
}

// --- macOS signing ---------------------------------------------------------------------------

val macIdentity = setting("zoukan.mac.signIdentity", "ZOUKAN_MAC_SIGN_IDENTITY")
val macKeychain = setting("zoukan.mac.keychain", "ZOUKAN_MAC_KEYCHAIN")
val entitlements = file("packaging/macos/entitlements.plist")

fun codesign(target: File, options: Boolean = true) {
    val args = mutableListOf("/usr/bin/codesign", "--force", "--timestamp", "--sign", macIdentity!!)
    if (options) args += listOf("--options", "runtime", "--entitlements", entitlements.absolutePath)
    macKeychain?.let { args += listOf("--keychain", it) }
    args += target.absolutePath
    run(args)
}

/**
 * Notarization rejects unsigned native code anywhere in the app, also inside jars: sign every
 * Mach-O file (.dylib, .jnilib, and binaries without an extension) in a jar and put it back.
 */
fun signNativeCodeInJar(jar: File, workDir: File) {
    val natives = ZipFile(jar).use { zip ->
        zip.entries().toList().filter { entry ->
            !entry.isDirectory && !entry.name.endsWith(".class") &&
                zip.getInputStream(entry).use { isMachO(it.readNBytes(8)) }
        }.map { it.name }
    }
    if (natives.isEmpty()) return
    val dir = File(workDir, jar.nameWithoutExtension).apply {
        deleteRecursively()
        mkdirs()
    }
    ZipFile(jar).use { zip ->
        natives.forEach { name ->
            val out = File(dir, name).apply { parentFile.mkdirs() }
            zip.getInputStream(zip.getEntry(name)).use { input -> out.outputStream().use { input.copyTo(it) } }
        }
    }
    natives.forEach { codesign(File(dir, it)) }
    // Put the signed files back at the same paths
    run(listOf("/usr/bin/zip", "-q", jar.absolutePath) + natives, workingDir = dir)
    logger.lifecycle("Zoukan: signed ${natives.size} native files in ${jar.name}")
}

/** Mach-O magic numbers; 0xcafebabe is also a class file, told apart by its small architecture count. */
fun isMachO(header: ByteArray): Boolean {
    if (header.size < 8) return false
    val magic = header.copyOfRange(0, 4).joinToString("") { "%02x".format(it) }
    val next = ((header[4].toInt() and 0xff) shl 24) or ((header[5].toInt() and 0xff) shl 16) or
        ((header[6].toInt() and 0xff) shl 8) or (header[7].toInt() and 0xff)
    return when (magic) {
        "feedface", "feedfacf", "cefaedfe", "cffaedfe" -> true
        "cafebabe" -> next in 1..20
        else -> false
    }
}

// --- Windows signing -------------------------------------------------------------------------

val winPfx = setting("zoukan.windows.signPfx", "ZOUKAN_WINDOWS_SIGN_PFX")
val winPassword = setting("zoukan.windows.signPassword", "ZOUKAN_WINDOWS_SIGN_PASSWORD")
val winThumbprint = setting("zoukan.windows.signThumbprint", "ZOUKAN_WINDOWS_SIGN_THUMBPRINT")
val winTimestamp = setting("zoukan.windows.timestampUrl", "ZOUKAN_WINDOWS_TIMESTAMP_URL") ?: "http://timestamp.digicert.com"

// Whether this build's app ships signed: zoukanBuildInfo records it in the app's jar, so an
// installed build that has lost its signature can be told from one built without a certificate
// (zoukan.desktop.update.InstallerSignature). An ad hoc signed Mac app (no identity) is unsigned.
extra["zoukanSignedRelease"] = when {
    isWindows -> winPfx != null || winThumbprint != null
    isMac -> macIdentity != null
    else -> false
}

fun signtool(): String {
    setting("zoukan.windows.signtool", "ZOUKAN_WINDOWS_SIGNTOOL")?.let { return it }
    // The newest x64 signtool of an installed Windows SDK, else the PATH
    val kits = File(System.getenv("ProgramFiles(x86)") ?: "C:\\Program Files (x86)", "Windows Kits/10/bin")
    return kits.listFiles()
        ?.filter { it.isDirectory && it.name.startsWith("10.") }
        ?.sortedByDescending { it.name }
        ?.map { File(it, "x64/signtool.exe") }
        ?.firstOrNull { it.isFile }
        ?.absolutePath
        ?: "signtool.exe"
}

fun signWindows(file: File) {
    if (winPfx == null && winThumbprint == null) {
        logger.warn("Zoukan: ${file.name} is not signed (no Windows code signing certificate configured; see RELEASING.md)")
        return
    }
    val args = mutableListOf(signtool(), "sign", "/fd", "SHA256", "/tr", winTimestamp, "/td", "SHA256", "/d", appName)
    if (winPfx != null) {
        args += listOf("/f", winPfx)
        winPassword?.let { args += listOf("/p", it) }
    } else {
        args += listOf("/sha1", winThumbprint!!)
    }
    args += file.absolutePath
    run(args, secrets = listOf(winPassword))
    logger.lifecycle("Zoukan: signed ${file.name}")
}

// --- Tasks -----------------------------------------------------------------------------------

/** Stages bundled JARs, builds deterministic hot-update ZIPs, and writes manifest.json. */
val prepareHotUpdatePayload = tasks.register("prepareHotUpdatePayload") {
    group = "zoukan packaging"
    description = "Collects app/deps jars, builds deterministic update zips, and writes manifest.json"
    val appJarTask = tasks.named<Jar>("jar")
    val runtimeCfg = configurations.named("runtimeClasspath")
    dependsOn(appJarTask, runtimeCfg)

    val appJarFile = appJarTask.flatMap { it.archiveFile }
    val runtimeFiles: FileCollection = files(runtimeCfg)
    val projectFiles: FileCollection = runtimeCfg.get()
        .incoming
        .artifactView { componentFilter { it is ProjectComponentIdentifier } }
        .files
    val apacheLicense = rootProject.file("LICENSE")
    val mplLicense = rootProject.file("android-compat/LICENSE")
    val version = zoukanVersion
    val hostVersion = zoukanHostVersion
    val platform = platformId
    val macSignWork = isMac && macIdentity != null
    val identityProp = macIdentity.orEmpty()
    val bundledOut = bundledDir
    val updatesOut = updatesOutDir

    inputs.files(appJarFile)
    inputs.files(runtimeFiles)
    inputs.files(projectFiles)
    inputs.file(apacheLicense)
    inputs.file(mplLicense)
    inputs.property("version", version)
    inputs.property("hostVersion", hostVersion)
    inputs.property("platform", platform)
    inputs.property("identity", identityProp)
    outputs.dir(bundledOut)
    outputs.dir(updatesOut)

    doLast {
        fun jsonEscape(value: String): String = buildString(value.length + 8) {
            for (ch in value) {
                when (ch) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\b' -> append("\\b")
                    '\u000C' -> append("\\f")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (ch.code < 0x20) append("\\u%04x".format(ch.code)) else append(ch)
                }
            }
        }

        fun sha256Hex(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            file.inputStream().use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read > 0) digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        fun writeDeterministicZip(destZip: File, jars: List<Pair<String, File>>) {
            destZip.parentFile.mkdirs()
            ZipOutputStream(destZip.outputStream().buffered()).use { zos ->
                val buffer = ByteArray(64 * 1024)
                for ((name, file) in jars.sortedBy { it.first }) {
                    val entry = ZipEntry(name).apply { time = 0L }
                    zos.putNextEntry(entry)
                    file.inputStream().use { input ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            if (read > 0) zos.write(buffer, 0, read)
                        }
                    }
                    zos.closeEntry()
                }
            }
        }

        val bundled = bundledOut.get().asFile.apply {
            deleteRecursively()
            mkdirs()
        }
        val updates = updatesOut.get().asFile.apply {
            deleteRecursively()
            mkdirs()
        }
        val licensesDir = File(bundled, "licenses").apply { mkdirs() }
        apacheLicense.copyTo(File(licensesDir, "LICENSE-Apache-2.0.txt"), overwrite = true)
        mplLicense.copyTo(File(licensesDir, "LICENSE-android-compat-MPL-2.0.txt"), overwrite = true)

        val projectSet = projectFiles.files
        val orderedSourceJars = mutableListOf<Pair<File, String>>()
        val seenFiles = HashSet<File>()
        val seenNames = HashSet<String>()

        fun addJar(file: File, archive: String) {
            if (!seenFiles.add(file)) return
            if (file.isFile && file.extension.equals("pom", ignoreCase = true)) return
            require(file.isFile && file.extension.equals("jar", ignoreCase = true)) {
                "Expected JAR artifact on runtimeClasspath, got: $file"
            }
            val name = file.name
            require(name.isNotEmpty() && '/' !in name && '\\' !in name && ".." !in name) {
                "Unsafe jar name: $name"
            }
            require(seenNames.add(name)) { "Duplicate jar name on runtimeClasspath: $name" }
            orderedSourceJars += file to archive
        }

        addJar(appJarFile.get().asFile, "app")
        for (file in runtimeFiles.files) {
            addJar(file, if (file in projectSet) "app" else "deps")
        }

        val work = File(temporaryDir, "codesign").apply {
            deleteRecursively()
            mkdirs()
        }
        val stagedJars = orderedSourceJars.map { (src, archive) ->
            val dest = File(bundled, src.name)
            src.copyTo(dest, overwrite = true)
            if (macSignWork) {
                signNativeCodeInJar(dest, work)
            }
            Triple(dest.name, dest, archive)
        }

        val manifestJars = stagedJars.map { (name, file, archive) ->
            listOf(name, sha256Hex(file), file.length().toString(), archive)
        }

        val appJars = stagedJars.filter { it.third == "app" }.map { it.first to it.second }
        val depsJars = stagedJars.filter { it.third == "deps" }.map { it.first to it.second }
        val appArchiveName = "Zoukan-$version-$platform-app.zip"
        val depsArchiveName = if (depsJars.isNotEmpty()) "Zoukan-$version-$platform-deps.zip" else null

        writeDeterministicZip(File(updates, appArchiveName), appJars)
        if (depsArchiveName != null) {
            writeDeterministicZip(File(updates, depsArchiveName), depsJars)
        }

        val manifestJson = buildString {
            append("{\n")
            append("  \"formatVersion\": 1,\n")
            append("  \"version\": \"${jsonEscape(version)}\",\n")
            append("  \"platform\": \"${jsonEscape(platform)}\",\n")
            append("  \"minHostVersion\": $hostVersion,\n")
            append("  \"mainClass\": \"zoukan.desktop.MainKt\",\n")
            append("  \"appArchive\": \"${jsonEscape(appArchiveName)}\",\n")
            if (depsArchiveName != null) {
                append("  \"depsArchive\": \"${jsonEscape(depsArchiveName)}\",\n")
            } else {
                append("  \"depsArchive\": null,\n")
            }
            append("  \"jars\": [\n")
            manifestJars.forEachIndexed { idx, entry ->
                append("    {\n")
                append("      \"name\": \"${jsonEscape(entry[0])}\",\n")
                append("      \"sha256\": \"${entry[1]}\",\n")
                append("      \"size\": ${entry[2]},\n")
                append("      \"archive\": \"${jsonEscape(entry[3])}\"\n")
                append("    }")
                if (idx + 1 < manifestJars.size) append(',')
                append('\n')
            }
            append("  ]\n")
            append("}\n")
        }

        File(updates, "Zoukan-$version-$platform-manifest.json").writeText(manifestJson, Charsets.UTF_8)
        File(bundled, "manifest.json").writeText(manifestJson, Charsets.UTF_8)
        logger.lifecycle("Zoukan: prepared ${manifestJars.size} jars (${appJars.size} app, ${depsJars.size} deps) in $updates")
    }
}

/** Writes the pure-Java launcher's embedded configuration properties. */
val generateLauncherProperties = tasks.register("generateLauncherProperties") {
    group = "zoukan packaging"
    description = "Generates zoukan-launcher.properties for the split bootstrapper JAR"
    val out = launcherPropsDir
    val version = zoukanVersion
    val hostVersion = zoukanHostVersion
    val platform = platformId
    inputs.property("version", version)
    inputs.property("hostVersion", hostVersion)
    inputs.property("platform", platform)
    outputs.dir(out)
    doLast {
        val dir = out.get().asFile.apply {
            deleteRecursively()
            mkdirs()
        }
        File(dir, "zoukan-launcher.properties").writeText(
            "bundledVersion=$version\nhostVersion=$hostVersion\nplatform=$platform\nmainClass=zoukan.desktop.MainKt\n",
            Charsets.UTF_8,
        )
    }
}

/** Packages the zero-dependency bootstrapper JAR that jpackage launches. */
val launcherJar = tasks.register<Jar>("launcherJar") {
    group = "zoukan packaging"
    description = "Builds zoukan-launcher.jar for jpackage --input"
    val compileLauncher = tasks.named<JavaCompile>("compileLauncherJava")
    dependsOn(compileLauncher, generateLauncherProperties)
    archiveFileName.set("zoukan-launcher.jar")
    destinationDirectory.set(launcherInputDir)
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    from(compileLauncher.flatMap { it.destinationDirectory })
    from(layout.projectDirectory.file("src/main/resources/zoukan-release-key.pem"))
    from(generateLauncherProperties.map { it.outputs.files })
    manifest {
        attributes("Main-Class" to "zoukan.desktop.launcher.LauncherMain")
    }
    doFirst {
        val dir = destinationDirectory.get().asFile
        if (dir.exists()) {
            dir.listFiles()?.filter { it.name != "zoukan-launcher.jar" }?.forEach { it.deleteRecursively() }
        }
    }
    doLast {
        val entries = destinationDirectory.get().asFile.listFiles()?.map { it.name }.orEmpty()
        check(entries == listOf("zoukan-launcher.jar")) {
            "launcher-input must contain only zoukan-launcher.jar, found $entries"
        }
    }
}

/** The bundled Java runtime: every module of the packaging JDK, since extensions may use any. */
val jlinkRuntime = tasks.register("jlinkRuntime") {
    group = "zoukan packaging"
    description = "Builds the bundled Java runtime with jlink"
    val output = runtimeDir
    inputs.property("jdk", packageJdk.absolutePath)
    outputs.dir(output)
    doLast {
        val jmods = File(packageJdk, "jmods")
        if (!jmods.isDirectory) {
            throw GradleException("$packageJdk has no jmods folder; set -Pzoukan.packageJdk to a full JDK 21 (JetBrains Runtime 21 SDK, Temurin 21)")
        }
        val modules = jmods.listFiles { f -> f.name.endsWith(".jmod") }!!.map { it.name.removeSuffix(".jmod") }.sorted()
        val dir = output.get().asFile
        dir.deleteRecursively()
        run(
            listOf(
                jdkTool("jlink"), "--module-path", jmods.absolutePath, "--add-modules", modules.joinToString(","),
                "--strip-debug", "--no-header-files", "--no-man-pages", "--output", dir.absolutePath,
            ),
        )
        logger.lifecycle("Zoukan: runtime with ${modules.size} modules from $packageJdk")
    }
}

/** The app folder: Zoukan/ with Zoukan.exe on Windows, Zoukan.app on macOS, Zoukan/bin/Zoukan on Linux. */
val createDistributable = tasks.register("createDistributable") {
    group = "zoukan packaging"
    description = "Builds the app folder with jpackage"
    dependsOn(launcherJar, prepareHotUpdatePayload, jlinkRuntime)
    inputs.dir(launcherInputDir)
    inputs.dir(bundledDir)
    inputs.dir(runtimeDir)
    inputs.files("packaging")
    inputs.property("version", zoukanVersion)
    inputs.property("identity", macIdentity.orEmpty())
    outputs.dir(appImageDir)
    doLast {
        val dest = appImageDir.get().asFile.apply {
            deleteRecursively()
            mkdirs()
        }
        val args = mutableListOf(
            jdkTool("jpackage"), "--type", "app-image",
            "--dest", dest.absolutePath,
            "--input", launcherInputDir.get().asFile.absolutePath,
            "--main-jar", "zoukan-launcher.jar",
            "--main-class", "zoukan.desktop.launcher.LauncherMain",
            "--app-content", bundledDir.get().asFile.absolutePath,
            "--name", appName,
            "--app-version", zoukanVersion,
            "--vendor", appName,
            "--description", "Manga reader",
            "--copyright", "Komikku contributors, Apache License 2.0",
            "--runtime-image", runtimeDir.get().asFile.absolutePath,
        )
        (zoukanJvmFlags + listOf("-Dzoukan.packaged=true")).forEach { args += listOf("--java-options", it) }
        when {
            isWindows -> args += listOf("--icon", file("packaging/icons/zoukan.ico").absolutePath)
            isMac -> {
                args += listOf(
                    "--icon", file("packaging/icons/zoukan.icns").absolutePath,
                    "--mac-package-identifier", bundleId,
                    "--mac-package-name", appName,
                    "--mac-app-category", "public.app-category.books",
                    // Dark title bars follow the system setting
                    "--java-options", "-Dapple.awt.application.appearance=system",
                )
                if (macIdentity != null) {
                    // jpackage puts "Developer ID Application: " in front itself
                    args += listOf(
                        "--mac-sign",
                        "--mac-signing-key-user-name",
                        macIdentity.removePrefix("Developer ID Application: "),
                        "--mac-entitlements",
                        entitlements.absolutePath,
                    )
                    macKeychain?.let { args += listOf("--mac-signing-keychain", it) }
                }
            }
            else -> args += listOf("--icon", file("packaging/icons/zoukan.png").absolutePath)
        }
        run(args)
        when {
            isWindows -> signWindows(File(dest, "$appName/$appName.exe"))
            isMac && macIdentity == null ->
                logger.warn("Zoukan: $appName.app is not signed with a Developer ID (ZOUKAN_MAC_SIGN_IDENTITY not set); Gatekeeper will warn")
        }
        val (bundledManifest, cfgFile) = when {
            isWindows -> File(dest, "$appName/bundled/manifest.json") to File(dest, "$appName/app/$appName.cfg")
            isMac -> File(dest, "$appName.app/Contents/bundled/manifest.json") to File(dest, "$appName.app/Contents/app/$appName.cfg")
            else -> File(dest, "$appName/lib/bundled/manifest.json") to File(dest, "$appName/lib/app/$appName.cfg")
        }
        check(bundledManifest.isFile) { "Missing bundled manifest at ${bundledManifest.absolutePath}" }
        check(cfgFile.isFile) { "Missing jpackage config at ${cfgFile.absolutePath}" }
        val cfgLines = cfgFile.readLines()
        val launcherJars = cfgLines
            .filter { it.startsWith("app.classpath=") || it.startsWith("app.mainjar=") }
            .flatMap { it.substringAfter('=').split(File.pathSeparatorChar, ',').map(String::trim) }
            .filter { it.isNotEmpty() }
        check(launcherJars.size == 1 && launcherJars.single().endsWith("zoukan-launcher.jar")) {
            "Expected ${cfgFile.name} to reference only zoukan-launcher.jar, found $launcherJars"
        }
        val mainClassLine = cfgLines.firstOrNull { it.startsWith("app.mainclass=") }?.substringAfter('=')?.trim()
        check(mainClassLine == "zoukan.desktop.launcher.LauncherMain") {
            "Expected ${cfgFile.name} app.mainclass to be zoukan.desktop.launcher.LauncherMain, found $mainClassLine"
        }
        logger.lifecycle("Zoukan: app in $dest")
    }
}

/** WiX Toolset 3, which jpackage needs for MSIs: from the PATH, else downloaded once. */
val wixDir = layout.buildDirectory.dir("packaging/wix")
/**
 * SHA-256 of wix314-binaries.zip from the wix3141rtm release; change it together with the URL.
 * WiX publishes no digest: the value was pinned from two downloads on 2026-11-16.
 */
val wixSha256 = "6ac824e1642d6f7277d0ed7ea09411a508f6116ba6fae0aa5f2c7daa2ff43d31"
val downloadWix = tasks.register("downloadWix") {
    group = "zoukan packaging"
    description = "Downloads WiX Toolset 3.14 for jpackage, unless it is on the PATH"
    onlyIf { isWindows }
    inputs.property("sha256", wixSha256)
    outputs.dir(wixDir)
    doLast {
        val dir = wixDir.get().asFile
        if (File(dir, "candle.exe").isFile) return@doLast
        dir.mkdirs()
        val zip = File(temporaryDir, "wix314-binaries.zip")
        URI("https://github.com/wixtoolset/wix3/releases/download/wix3141rtm/wix314-binaries.zip").toURL().openStream().use { input ->
            zip.outputStream().use { input.copyTo(it) }
        }
        val actual = java.security.MessageDigest.getInstance("SHA-256").digest(zip.readBytes())
            .joinToString("") { "%02x".format(it) }
        if (actual != wixSha256) {
            zip.delete()
            throw GradleException("wix314-binaries.zip has SHA-256 $actual, expected $wixSha256; it was not unpacked")
        }
        copy {
            from(zipTree(zip))
            into(dir)
        }
    }
}

val packageMsi = tasks.register("packageMsi") {
    group = "zoukan packaging"
    description = "Builds the Windows installer (MSI) with jpackage and WiX"
    onlyIf("Windows only") { isWindows }
    dependsOn(createDistributable, downloadWix)
    inputs.dir(appImageDir)
    outputs.dir(installersDir)
    doLast {
        val dest = installersDir.get().asFile.apply { mkdirs() }
        dest.listFiles { f -> f.extension == "msi" }?.forEach { it.delete() }
        val pathWithWix = wixDir.get().asFile.absolutePath + File.pathSeparator + System.getenv("PATH").orEmpty()
        run(
            listOf(
                jdkTool("jpackage"), "--type", "msi",
                "--app-image", File(appImageDir.get().asFile, appName).absolutePath,
                "--dest", dest.absolutePath,
                "--name", appName,
                "--app-version", zoukanVersion,
                "--vendor", appName,
                "--description", "Manga reader",
                "--icon", file("packaging/icons/zoukan.ico").absolutePath,
                // Installs for the current user under %LOCALAPPDATA%, with no administrator
                // prompt; the data folder stays %APPDATA%\Zoukan
                "--win-per-user-install",
                "--win-menu", "--win-menu-group", appName,
                "--win-shortcut",
                "--win-upgrade-uuid", upgradeUuid,
            ),
            env = mapOf("PATH" to pathWithWix, "Path" to pathWithWix),
        )
        val msi = File(dest, "$appName-$zoukanVersion-$platformId.msi")
        File(dest, "$appName-$zoukanVersion.msi").renameTo(msi)
        signWindows(msi)
        logger.lifecycle("Zoukan: $msi")
    }
}

val packageDmg = tasks.register("packageDmg") {
    group = "zoukan packaging"
    description = "Builds the macOS disk image (DMG) with jpackage"
    onlyIf("macOS only") { isMac }
    dependsOn(createDistributable)
    inputs.dir(appImageDir)
    outputs.dir(installersDir)
    doLast {
        val dest = installersDir.get().asFile.apply { mkdirs() }
        dest.listFiles { f -> f.extension == "dmg" }?.forEach { it.delete() }
        // jpackage takes the mounted disk's icon from <name>-volume.icns in the resource folder,
        // not from the app's --icon; without it the volume shows Java's generic icon
        val resources = layout.buildDirectory.dir("packaging/dmg-resources").get().asFile.apply {
            deleteRecursively()
            mkdirs()
        }
        file("packaging/icons/zoukan.icns").copyTo(File(resources, "$appName-volume.icns"))
        val args = mutableListOf(
            jdkTool("jpackage"), "--type", "dmg",
            "--resource-dir", resources.absolutePath,
            "--app-image", File(appImageDir.get().asFile, "$appName.app").absolutePath,
            "--dest", dest.absolutePath,
            "--name", appName,
            "--app-version", zoukanVersion,
            "--vendor", appName,
            "--mac-package-identifier", bundleId,
        )
        if (macIdentity != null) {
            args += listOf("--mac-sign", "--mac-signing-key-user-name", macIdentity.removePrefix("Developer ID Application: "))
            macKeychain?.let { args += listOf("--mac-signing-keychain", it) }
        }
        run(args)
        val dmg = File(dest, "$appName-$zoukanVersion-$platformId.dmg")
        File(dest, "$appName-$zoukanVersion.dmg").renameTo(dmg)
        if (macIdentity != null) codesign(dmg, options = false)
        logger.lifecycle("Zoukan: $dmg")
    }
}

val notarizeDmg = tasks.register("notarizeDmg") {
    group = "zoukan packaging"
    description = "Notarizes the DMG with Apple and staples the ticket"
    onlyIf("macOS only") { isMac }
    dependsOn(packageDmg)
    doLast {
        val profile = setting("zoukan.mac.notaryProfile", "ZOUKAN_NOTARY_PROFILE")
        val appleId = setting("zoukan.mac.notaryAppleId", "ZOUKAN_NOTARY_APPLE_ID")
        val password = setting("zoukan.mac.notaryPassword", "ZOUKAN_NOTARY_PASSWORD")
        val teamId = setting("zoukan.mac.notaryTeamId", "ZOUKAN_NOTARY_TEAM_ID")
        if (macIdentity == null) {
            throw GradleException("Notarization needs a signed build: set ZOUKAN_MAC_SIGN_IDENTITY")
        }
        val credentials = when {
            profile != null -> listOf("--keychain-profile", profile)
            appleId != null && password != null && teamId != null ->
                listOf("--apple-id", appleId, "--password", password, "--team-id", teamId)
            else -> throw GradleException("Set ZOUKAN_NOTARY_PROFILE, or ZOUKAN_NOTARY_APPLE_ID, ZOUKAN_NOTARY_PASSWORD and ZOUKAN_NOTARY_TEAM_ID")
        }
        val dmg = installersDir.get().asFile.listFiles { f -> f.extension == "dmg" }!!.single()
        val output = run(
            listOf("/usr/bin/xcrun", "notarytool", "submit", dmg.absolutePath, "--wait") + credentials,
            secrets = listOf(password),
        )
        logger.lifecycle(output)
        if (!output.contains("status: Accepted")) {
            val id = Regex("id: ([0-9a-f-]{36})").find(output)?.groupValues?.get(1)
            throw GradleException("Notarization was not accepted. Details: xcrun notarytool log $id <credentials>")
        }
        run(listOf("/usr/bin/xcrun", "stapler", "staple", dmg.absolutePath))
        logger.lifecycle(run(listOf("/usr/sbin/spctl", "--assess", "--type", "open", "--context", "context:primary-signature", "--verbose", dmg.absolutePath)))
        logger.lifecycle("Zoukan: notarized and stapled $dmg")
    }
}

tasks.register("packageInstaller") {
    group = "zoukan packaging"
    description = "Builds the installer for this OS: the MSI on Windows, the DMG on macOS"
    dependsOn(
        if (isWindows) {
            packageMsi
        } else if (isMac) {
            packageDmg
        } else {
            createDistributable
        },
    )
}
// ZOUKAN <--
