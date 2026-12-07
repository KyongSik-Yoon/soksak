import java.io.File
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.util.Base64
import java.util.zip.GZIPOutputStream
import javax.inject.Inject
import org.gradle.process.ExecOperations

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.voicerewriter"
    // Compose 1.12 refuses to build below 37. Compile-time only: targetSdk stays 36.
    compileSdk = 37
    // Phone builds are release builds (not debuggable, so adb `run-as` can't read the app's files:
    // PC link code, recordings, voiceprint). Unit tests run against the same variant, so CI compiles once.
    testBuildType = "release"

    defaultConfig {
        // Was com.voicerewriter(.dev) under the upstream name; changed with the signing key on the
        // way to a public repo, so the phone installs this as a new app once (2026-11-10).
        applicationId = "io.github.kyongsikyoon.soksak"
        minSdk = 24
        // Play requires targetSdk 36 for every update from 31 Aug 2026. See the API 36
        // behaviour changes handled in this migration (edge-to-edge, predictive back,
        // 16 KB native page alignment) noted at each site.
        targetSdk = 36
        // Personal fork: CI stamps each build with its run number so every build is a newer
        // version than the last — what the in-app updater keys on. Local builds stay at 10.
        val ciRun = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()
        val appVersion = (project.findProperty("soksak.version") as? String)?.trim().orEmpty().ifEmpty { "1.0.0" }
        versionCode = if (ciRun != null) 1000 + ciRun else 10
        versionName = if (ciRun != null) "$appVersion+$ciRun" else appVersion
        // 시험용: `-Psoksak.idSuffix=.lab` 로 지으면 폰에 쓰는 앱 옆에 따로 깔린다(설정·모델·권한이 별개).
        (project.findProperty("soksak.idSuffix") as? String)?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { applicationIdSuffix = it }
        ndk {
            // Device is arm64; whisper.cpp and onnxruntime (Silero VAD) ship arm64-v8a.
            // Restricting here keeps the APK from bundling unused ABIs.
            abiFilters += "arm64-v8a"
        }
    }

    // The builds the phone installs are signed with one fixed key so each installs over the last.
    // The key never lives in the repo: CI decodes it from the SOKSAK_KEYSTORE_BASE64 secret and
    // exports these. Locally (vars unset) builds use the machine's standard debug key, which the
    // phone won't accept as an update — install phone builds from CI.
    val soksakKeystore = System.getenv("SOKSAK_KEYSTORE_FILE")
    signingConfigs {
        if (soksakKeystore != null) {
            create("soksak") {
                storeFile = file(soksakKeystore)
                storePassword = System.getenv("SOKSAK_KEYSTORE_PASSWORD")
                keyAlias = "soksak"
                keyPassword = System.getenv("SOKSAK_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            if (soksakKeystore != null) signingConfig = signingConfigs.getByName("soksak")
        }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Embed native (whisper) debug symbols in the AAB so Play Console can
            // symbolicate native crash/ANR stack traces. Stripped from the delivered APKs.
            ndk {
                debugSymbolLevel = "SYMBOL_TABLE"
            }
            if (soksakKeystore != null) signingConfig = signingConfigs.getByName("soksak")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
    }
    packaging {
        // Native libs are extracted on install (matches extractNativeLibs=true).
        jniLibs {
            useLegacyPackaging = true
            // The sherpa static-link AAR still ships an x86 libonnxruntime.so, which collides
            // with com.microsoft.onnxruntime's at merge time (before abiFilters strips x86).
            // arm64 has only the Microsoft copy, so either pick is correct.
            pickFirsts += "**/libonnxruntime.so"
            // The QNN runtime AAR carries every Qualcomm backend and Hexagon version. The app runs
            // only HTP with precompiled context binaries on v79 (SM8750) and v81 (SM8850): drop the
            // CPU/GPU/DSP backends, the on-device graph compiler (HtpPrepare, 74 MB) and older chips.
            excludes += listOf(
                "**/libQnnDsp*.so", "**/libQnnGpu.so", "**/libQnnHtpPrepare.so",
                "**/libQnnHtpV6*.so", "**/libQnnHtpV73*.so", "**/libQnnHtpV75*.so",
            )
        }
    }
    testOptions {
        unitTests {
            // Code under test logs via android.util.Log; return defaults so pure JVM unit
            // tests don't need Robolectric just to no-op logging.
            isReturnDefaultValues = true
        }
    }
}

val qnnRuntime = "com.qualcomm.qti:qnn-runtime:2.40.0"
val qnnNoticeAar: Configuration by configurations.creating { isTransitive = false }

/**
 * Copies NOTICE.txt out of the QNN runtime AAR into the app's assets (as qualcomm_qnn_notice.txt,
 * shown under Settings → Open source licenses). Qualcomm's licence forbids removing that file, and
 * AGP drops an AAR's root files, so without this the APK would ship the libraries without it.
 */
abstract class QnnNoticeTask : DefaultTask() {
    @get:InputFiles abstract val aar: ConfigurableFileCollection
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @get:Inject abstract val fs: FileSystemOperations
    @get:Inject abstract val archives: ArchiveOperations

    @TaskAction fun extract() {
        fs.sync {
            from(archives.zipTree(aar.singleFile)) {
                include("NOTICE.txt")
                rename { "qualcomm_qnn_notice.txt" }
            }
            into(outputDir)
        }
        check(outputDir.file("qualcomm_qnn_notice.txt").get().asFile.length() > 0) {
            "NOTICE.txt missing from ${aar.singleFile.name}; the QNN runtime must not ship without it"
        }
    }
}

val qnnNotice = tasks.register<QnnNoticeTask>("qnnNotice") {
    aar.from(qnnNoticeAar)
    outputDir.set(layout.buildDirectory.dir("generated/qnnNotice"))
}

/**
 * APK 고정 영역(매니페스트·리소스·에셋·네이티브·의존성·JNI·패치 부트스트랩)의 SHA-256 지문과
 * 서명 인증서 공개키를 `com.voicerewriter.patch.PatchBase`로 생성한다.
 * 순수 Kotlin 로직만 바뀐 빌드는 같은 지문을 유지해 동적 DEX 패치로 즉시 반영할 수 있다.
 */
abstract class GeneratePatchBaseTask : DefaultTask() {
    @get:InputFiles abstract val baseFiles: ConfigurableFileCollection
    @get:Input abstract val repoRootPath: Property<String>
    @get:Input abstract val apkRun: Property<Int>
    @get:Input @get:Optional abstract val keystorePath: Property<String>
    @get:Input @get:Optional abstract val keystorePassword: Property<String>
    @get:OutputDirectory abstract val outputJavaDir: DirectoryProperty
    @get:OutputFile abstract val fingerprintFile: RegularFileProperty

    @TaskAction fun generate() {
        val root = File(repoRootPath.get()).canonicalFile
        val digest = MessageDigest.getInstance("SHA-256")
        val files = baseFiles.files.filter { it.isFile }.sortedBy { f ->
            f.canonicalFile.relativeToOrSelf(root).path.replace(File.separatorChar, '/')
        }
        for (f in files) {
            val rel = f.canonicalFile.relativeToOrSelf(root).path.replace(File.separatorChar, '/')
            digest.update(rel.toByteArray(StandardCharsets.UTF_8))
            digest.update(0)
            digest.update(f.readBytes())
            digest.update(0)
        }
        val fp = digest.digest().joinToString("") { "%02x".format(it) }

        var pubKeyB64 = ""
        var pubKeyAlg = ""
        val ksPath = keystorePath.orNull
        val ksPass = keystorePassword.orNull
        if (!ksPath.isNullOrBlank() && File(ksPath).isFile && ksPass != null) {
            val ks = KeyStore.getInstance(File(ksPath), ksPass.toCharArray())
            val cert = ks.getCertificate("soksak")
                ?: error("Keystore $ksPath has no 'soksak' certificate")
            pubKeyB64 = Base64.getEncoder().encodeToString(cert.publicKey.encoded)
            pubKeyAlg = cert.publicKey.algorithm
        }

        val outFile = outputJavaDir.file("com/voicerewriter/patch/PatchBase.java").get().asFile
        outFile.parentFile.mkdirs()
        outFile.writeText(
            """
            package com.voicerewriter.patch;

            public final class PatchBase {
                public static final String FINGERPRINT = "$fp";
                public static final int APK_RUN = ${apkRun.get()};
                public static final String SIGNING_PUBLIC_KEY_BASE64 = "$pubKeyB64";
                public static final String SIGNING_KEY_ALGORITHM = "$pubKeyAlg";
                private PatchBase() {}
            }
            """.trimIndent() + "\n"
        )

        val fpFile = fingerprintFile.get().asFile
        fpFile.parentFile.mkdirs()
        fpFile.writeText(fp)
    }
}

/**
 * Release 빌드의 `com.voicerewriter.*` 앱 코드 DEX만 묶어(부트스트랩·R 제외) 단일 `patch.dex.gz`와
 * 서명된 메타데이터(`soksak-patch-<run>.json`)를 생성한다.
 */
abstract class PackageCodePatchTask : DefaultTask() {
    @get:InputDirectory abstract val projectDexDir: DirectoryProperty
    @get:InputFile abstract val fingerprintFile: RegularFileProperty
    @get:Input abstract val sdkDirPath: Property<String>
    @get:Input abstract val buildToolsVersion: Property<String>
    @get:Input abstract val runNumber: Property<Int>
    @get:Input @get:Optional abstract val keystorePath: Property<String>
    @get:Input @get:Optional abstract val keystorePassword: Property<String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @get:Inject abstract val execOps: ExecOperations

    @TaskAction fun pack() {
        val dexRoot = projectDexDir.get().asFile
        check(dexRoot.isDirectory) { "Missing project dex dir: $dexRoot (run :app:assembleRelease first)" }
        val inputs = dexRoot.walkTopDown()
            .filter { it.isFile && it.extension == "dex" }
            .filter { f ->
                val rel = f.relativeTo(dexRoot).path.replace(File.separatorChar, '/')
                !rel.startsWith("patch/") &&
                    f.name != "R.dex" &&
                    !f.name.startsWith("R$") &&
                    f.name != "BuildConfig.dex"
            }
            .sortedBy { it.relativeTo(dexRoot).path }
            .toList()
        check(inputs.isNotEmpty()) { "No patchable .dex inputs found under $dexRoot" }

        val btRoot = File(sdkDirPath.get(), "build-tools")
        val d8 = listOf(File(btRoot, "${buildToolsVersion.get()}/d8"))
            .plus(btRoot.listFiles()?.sortedByDescending { it.name }?.map { File(it, "d8") }.orEmpty())
            .firstOrNull { it.isFile && it.canExecute() }
            ?: error("Android SDK d8 not found under $btRoot")

        val outRoot = outputDir.get().asFile.apply { mkdirs() }
        // 이전 빌드 잔여 패치 파일을 제거해 구 버전 패치가 함께 패키징·업로드되지 않게 막는다.
        outRoot.listFiles()
            ?.filter {
                it.isFile &&
                    it.name.startsWith("soksak-patch-") &&
                    (it.name.endsWith(".dex.gz") || it.name.endsWith(".json"))
            }
            ?.forEach { it.delete() }
        val tmpOut = File(outRoot, ".tmp-d8").apply {
            deleteRecursively()
            mkdirs()
        }
        execOps.exec {
            commandLine(
                listOf(d8.absolutePath, "--release", "--min-api", "24", "--output", tmpOut.absolutePath) +
                    inputs.map { it.absolutePath }
            )
        }
        val mergedDex = File(tmpOut, "classes.dex")
        check(mergedDex.isFile) { "d8 did not produce classes.dex" }
        check(!File(tmpOut, "classes2.dex").exists()) { "Code patch exceeded single DEX limit" }

        val dexBytes = mergedDex.readBytes()
        tmpOut.deleteRecursively()

        val run = runNumber.get()
        val fp = fingerprintFile.get().asFile.readText().trim()
        val dexSha = MessageDigest.getInstance("SHA-256").digest(dexBytes)
            .joinToString("") { "%02x".format(it) }

        var sigB64 = ""
        val ksPath = keystorePath.orNull
        val ksPass = keystorePassword.orNull
        if (!ksPath.isNullOrBlank() && File(ksPath).isFile && ksPass != null) {
            val ks = KeyStore.getInstance(File(ksPath), ksPass.toCharArray())
            val key = ks.getKey("soksak", ksPass.toCharArray()) as? PrivateKey
                ?: error("Keystore $ksPath has no 'soksak' private key")
            val alg = when (key.algorithm.uppercase()) {
                "RSA" -> "SHA256withRSA"
                "EC", "ECDSA" -> "SHA256withECDSA"
                "ED25519", "EDDSA" -> "Ed25519"
                "DSA" -> "SHA256withDSA"
                else -> error("Unsupported signing key algorithm: ${key.algorithm}")
            }
            val payload = "soksak-code-patch-v1\nbase=$fp\nrun=$run\nsha256=$dexSha\n"
                .toByteArray(StandardCharsets.UTF_8)
            val signer = Signature.getInstance(alg)
            signer.initSign(key)
            signer.update(payload)
            sigB64 = Base64.getEncoder().encodeToString(signer.sign())
        }

        val gzFile = File(outRoot, "soksak-patch-$run.dex.gz")
        GZIPOutputStream(gzFile.outputStream()).use { it.write(dexBytes) }

        val manifestFile = File(outRoot, "soksak-patch-$run.json")
        manifestFile.writeText(
            """
            {
              "format": 1,
              "run": $run,
              "versionCode": ${1000 + run},
              "baseFingerprint": "$fp",
              "dexSha256": "$dexSha",
              "dexSize": ${dexBytes.size},
              "gzSize": ${gzFile.length()},
              "signature": "$sigB64"
            }
            """.trimIndent() + "\n"
        )
        logger.lifecycle("Code patch built: ${gzFile.name} (${gzFile.length() / 1024} KB gz / ${dexBytes.size / 1024} KB dex, signed=${sigB64.isNotEmpty()})")
    }
}

val patchCiRun = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0
val repoRootDir = rootProject.projectDir.parentFile

val generatePatchBase = tasks.register<GeneratePatchBaseTask>("generatePatchBase") {
    repoRootPath.set(repoRootDir.absolutePath)
    apkRun.set(patchCiRun)
    keystorePath.set(providers.environmentVariable("SOKSAK_KEYSTORE_FILE"))
    keystorePassword.set(providers.environmentVariable("SOKSAK_KEYSTORE_PASSWORD"))
    outputJavaDir.set(layout.buildDirectory.dir("generated/patchBase/java"))
    fingerprintFile.set(layout.buildDirectory.file("generated/patchBase/fingerprint.txt"))
    baseFiles.from(
        file("src/main/AndroidManifest.xml"),
        file("build.gradle.kts"),
        file("../build.gradle.kts"),
        file("../gradle.properties"),
        fileTree("src/main/res"),
        fileTree("src/main/assets"),
        fileTree("src/main/cpp"),
        fileTree("src/main/java/com/voicerewriter/patch"),
        fileTree("src/main/java/com/k2fsa"),
        fileTree("../lib/src"),
        file("../lib/build.gradle.kts"),
        File(repoRootDir, ".github/patches/sherpa-qnn.patch").takeIf { it.isFile },
    )
}

tasks.register<PackageCodePatchTask>("packageCodePatch") {
    dependsOn("dexBuilderRelease", generatePatchBase)
    projectDexDir.set(layout.buildDirectory.dir("intermediates/project_dex_archive/release/dexBuilderRelease/out/com/voicerewriter"))
    fingerprintFile.set(generatePatchBase.flatMap { it.fingerprintFile })
    sdkDirPath.set(androidComponents.sdkComponents.sdkDirectory.map { it.asFile.absolutePath })
    buildToolsVersion.set(android.buildToolsVersion)
    runNumber.set(patchCiRun)
    keystorePath.set(providers.environmentVariable("SOKSAK_KEYSTORE_FILE"))
    keystorePassword.set(providers.environmentVariable("SOKSAK_KEYSTORE_PASSWORD"))
    outputDir.set(layout.buildDirectory.dir("outputs/code-patch/release"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(qnnNotice, QnnNoticeTask::outputDir)
        variant.sources.java?.addGeneratedSourceDirectory(generatePatchBase, GeneratePatchBaseTask::outputJavaDir)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")

    val composeBom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    testImplementation("junit:junit:4.13.2")
    // Real org.json on the unit-test classpath: `isReturnDefaultValues` turns the stubbed
    // android.jar version into silent nulls, which would make a JSON round-trip test pass
    // while proving nothing.
    testImplementation("org.json:json:20240303")

    implementation(project(":lib")) // on-device whisper.cpp
    // Silero VAD (ai.onnxruntime Java API). 1.22.0 is the first release whose arm64 .so files —
    // both libonnxruntime.so and libonnxruntime4j_jni.so — are 16 KB page aligned; 1.19.2 shipped
    // 4 KB, which Android 16 devices with 16 KB pages can only run in compatibility mode.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
    // sherpa-onnx (SenseVoice, Whisper on the Qualcomm NPU): Kotlin API vendored under
    // com/k2fsa/sherpa/onnx, libsherpa-onnx-jni.so (onnxruntime linked in statically, so no clash with
    // the VAD's libonnxruntime.so) and the QNN runtime dropped into jniLibs by CI's sherpa-qnn job.
    // tar.bz2 extraction of the sherpa model bundles.
    implementation("org.apache.commons:commons-compress:1.27.1")
    // Qualcomm's QNN runtime for the NPU models (libQnnHtp, libQnnSystem, the v79/v81 stub and skel;
    // the rest is excluded under packaging). Taken from Qualcomm's own Maven package rather than a
    // third-party copy: its licence (AI Stack License, POM: "Qualcomm AI Hub Model License") allows
    // shipping it in object code inside an app, on condition its NOTICE file is kept (qnnNotice
    // below). Same QAIRT build (2.40.0.251030) as the headers libsherpa-onnx-jni.so is compiled with.
    implementation(qnnRuntime)
    qnnNoticeAar("$qnnRuntime@aar")
}
