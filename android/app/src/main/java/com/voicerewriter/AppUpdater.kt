package com.voicerewriter

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import com.voicerewriter.patch.CodePatchRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/**
 * In-app updates for this personal fork. CI publishes every main build as a GitHub Release
 * `build-<run>` carrying the APK (versionCode `1000 + run`) plus a signed Kotlin code patch
 * (`soksak-patch-<run>.json` + `.dex.gz`).
 *
 * When the release's `baseFingerprint` matches the installed APK, only the small signed DEX patch
 * is downloaded, verified against the APK's signing public key and activated via process restart
 * (no Android installer / Play Protect / fingerprint prompts). When native libs, manifest,
 * resources, dependencies or the bootstrap changed, updates fall back to the full APK through the
 * system package installer.
 */
object AppUpdater {

    private const val TAG = "AppUpdater"
    const val REPO = "KyongSik-Yoon/soksak"
    private const val TAG_PREFIX = "build-"
    private const val VERSION_BASE = 1000L
    internal const val MAX_PATCH_DEX_BYTES = 20 * 1024 * 1024

    data class PatchOffer(
        val manifestAssetId: Long,
        val manifestUrl: String,
        val dexGzAssetId: Long,
        val dexGzUrl: String,
        val gzSize: Long,
    )

    data class PatchManifest(
        val run: Int,
        val baseFingerprint: String,
        val dexSha256: String,
        val dexSize: Long,
        val gzSize: Long,
        val signatureBase64: String,
    )

    data class Release(
        val run: Int,
        val versionCode: Long,
        val assetId: Long,
        val assetName: String,
        val size: Long,
        val notes: String,
        val patch: PatchOffer? = null,
        val compatiblePatch: PatchManifest? = null,
        val downloadUrl: String = "",
    ) {
        /** 현재 설치된 APK 위에 서명된 코드 패치만으로 즉시 반영 가능한지 여부. */
        val canApplyCodePatch: Boolean get() = patch != null && compatiblePatch != null
    }

    // 공용 OkHttp 커넥션 풀·디스패처 스레드풀을 공유한다.
    private val http: OkHttpClient by lazy {
        HttpClients.shared.newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    /** The message for a failed API call. */
    internal fun failure(code: Int, what: String): String = when (code) {
        403 -> tr("GitHub's hourly limit for anonymous checks is used up. Try again later.")
        404 -> trf("Couldn't find %s.", what)
        else -> trf("GitHub returned %s.", code)
    }

    internal fun formatSize(bytes: Long): String = when {
        bytes <= 0L -> ""
        bytes < 1024L * 1024L -> "${maxOf(1L, (bytes + 512L) / 1024L)} KB"
        else -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    }

    internal fun parsePatchManifest(body: String): PatchManifest? = try {
        val o = JSONObject(body)
        if (o.optInt("format", 0) != 1) null
        else {
            val run = o.optInt("run", 0)
            val base = o.optString("baseFingerprint")
            val sha = o.optString("dexSha256")
            val dexSize = o.optLong("dexSize", 0L)
            val gzSize = o.optLong("gzSize", 0L)
            val sig = o.optString("signature")
            if (run <= 0 || base.isBlank() || sha.isBlank() || dexSize <= 0L || sig.isBlank()) null
            else PatchManifest(run, base, sha, dexSize, gzSize, sig)
        }
    } catch (_: Throwable) {
        null
    }

    private val noRedirect: OkHttpClient by lazy {
        http.newBuilder().followRedirects(false).followSslRedirects(false).build()
    }

    /**
     * A short-lived download URL for asset [name] of release [tag] — what the
     * API's asset endpoint redirects to. Handing that to [ModelDownloader] keeps its resume and
     * size checks.
     */
    suspend fun releaseAssetUrl(tag: String, name: String): String = withContext(Dispatchers.IO) {
        val rel = Request.Builder()
            .url("https://api.github.com/repos/$REPO/releases/tags/$tag")
            .header("Accept", "application/vnd.github+json")
            .build()
        val assetId = http.newCall(rel).execute().use { res ->
            if (!res.isSuccessful) throw IllegalStateException(failure(res.code, trf("release %s", tag)))
            val assets = JSONObject(res.body?.string().orEmpty()).optJSONArray("assets")
            (0 until (assets?.length() ?: 0)).map { assets!!.getJSONObject(it) }
                .firstOrNull { it.optString("name") == name }?.getLong("id")
                ?: throw IllegalStateException(trf("Release %s has no %s.", tag, name))
        }
        val dl = Request.Builder()
            .url("https://api.github.com/repos/$REPO/releases/assets/$assetId")
            .header("Accept", "application/octet-stream")
            .build()
        noRedirect.newCall(dl).execute().use { res ->
            res.header("Location")?.takeIf { res.isRedirect }
                ?: throw IllegalStateException(trf("GitHub didn't return a download link (%s).", res.code))
        }
    }

    fun installedVersionCode(context: Context): Long {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val apkCode = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
        return CodePatchRuntime.effectiveVersionCode(apkCode)
    }

    /** The newest build release, or throws with a message fit for a toast. */
    suspend fun latest(): Release = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("https://api.github.com/repos/$REPO/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .build()
        http.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (res.code != 200) throw IllegalStateException(failure(res.code, tr("the releases")))
            val o = JSONObject(body)
            val tag = o.optString("tag_name")
            val run = tag.removePrefix(TAG_PREFIX).toIntOrNull()
                ?: throw IllegalStateException(trf("Latest release '%s' is not an app build.", tag))
            val assets = o.optJSONArray("assets")
            var asset: JSONObject? = null
            var manifestAsset: JSONObject? = null
            var dexGzAsset: JSONObject? = null
            for (i in 0 until (assets?.length() ?: 0)) {
                val a = assets!!.getJSONObject(i)
                val name = a.optString("name")
                when {
                    asset == null && name.endsWith(".apk") -> asset = a
                    manifestAsset == null && name.startsWith("soksak-patch-") && name.endsWith(".json") -> manifestAsset = a
                    dexGzAsset == null && name.startsWith("soksak-patch-") && name.endsWith(".dex.gz") -> dexGzAsset = a
                }
            }
            asset ?: throw IllegalStateException(trf("Build %s has no APK attached.", run))
            val patchOffer = if (manifestAsset != null && dexGzAsset != null) {
                PatchOffer(
                    manifestAssetId = manifestAsset.getLong("id"),
                    manifestUrl = manifestAsset.optString("browser_download_url"),
                    dexGzAssetId = dexGzAsset.getLong("id"),
                    dexGzUrl = dexGzAsset.optString("browser_download_url"),
                    gzSize = dexGzAsset.optLong("size", -1L),
                )
            } else null

            val compatiblePatch = if (
                patchOffer != null &&
                CodePatchRuntime.isSupported &&
                CodePatchRuntime.isSigningConfigured
            ) {
                runCatching { fetchCompatibleManifest(patchOffer, run) }.getOrNull()
            } else null

            Release(
                run = run,
                versionCode = VERSION_BASE + run,
                assetId = asset.getLong("id"),
                assetName = asset.optString("name"),
                size = asset.optLong("size", -1),
                notes = o.optString("body"),
                patch = patchOffer,
                compatiblePatch = compatiblePatch,
                downloadUrl = asset.optString("browser_download_url"),
            )
        }
    }

    private fun fetchCompatibleManifest(offer: PatchOffer, expectedRun: Int): PatchManifest? {
        val req = if (offer.manifestUrl.isNotBlank()) {
            Request.Builder().url(offer.manifestUrl).build()
        } else {
            Request.Builder()
                .url("https://api.github.com/repos/$REPO/releases/assets/${offer.manifestAssetId}")
                .header("Accept", "application/octet-stream")
                .build()
        }
        val manifest = http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return null
            parsePatchManifest(res.body?.string().orEmpty())
        } ?: return null
        if (manifest.run != expectedRun) return null
        if (manifest.baseFingerprint != CodePatchRuntime.baseFingerprint) return null
        return manifest
    }

    /** Last update step result, shown in Settings > Updates and the update dialog. */
    val lastResult = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    fun canInstall(context: Context, release: Release): Boolean =
        release.canApplyCodePatch || canInstall(context)

    /** The system screen where the user allows this app to install updates. */
    fun installPermissionIntent(context: Context): Intent =
        Intent(AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /**
     * 호환 코드 패치가 있으면 서명 검증된 DEX만 내려받아 프로세스 재시작으로 즉시 반영한다.
     * 엔진·리소스·권한 변경으로 baseFingerprint가 다르거나 패치 적용이 불가하면 기존대로
     * 전체 APK를 받아 시스템 패키지 설치 관리자(ACTION_VIEW)를 연다.
     *
     * Why not a PackageInstaller session of our own: on the user's Galaxy that path is a "self
     * update" (the app installing a new version of itself) and is refused with
     * `INSTALL_FAILED_ABORTED: Self update is blocked by unknown source package` whenever the
     * installed copy's installer of record is this app — i.e. every second in-app update, after
     * the first one made us the installer. Explicit USER_ACTION_REQUIRED did not help. Installs
     * opened from the browser always worked; with ACTION_VIEW the session belongs to the system
     * installer, the same path.
     */
    suspend fun downloadAndInstall(context: Context, release: Release, onProgress: (Float) -> Unit) {
        val app = context.applicationContext
        val offer = release.patch
        val manifest = release.compatiblePatch
        if (offer != null && manifest != null && CodePatchRuntime.isSupported) {
            try {
                downloadAndApplyCodePatch(app, offer, manifest, onProgress)
                return
            } catch (e: SecurityException) {
                // 서명 검증 실패는 보안 오류이므로 조용히 넘기지 않고 그대로 알린다.
                throw e
            } catch (e: Exception) {
                android.util.Log.w(TAG, "Code patch failed; falling back to full APK", e)
                if (!canInstall(app)) throw e
            }
        }
        downloadAndOpenApkInstaller(app, release, onProgress)
    }

    private suspend fun downloadAndApplyCodePatch(
        app: Context,
        offer: PatchOffer,
        manifest: PatchManifest,
        onProgress: (Float) -> Unit,
    ) {
        val dexBytes = withContext(Dispatchers.IO) {
            val req = if (offer.dexGzUrl.isNotBlank()) {
                Request.Builder().url(offer.dexGzUrl).build()
            } else {
                Request.Builder()
                    .url("https://api.github.com/repos/$REPO/releases/assets/${offer.dexGzAssetId}")
                    .header("Accept", "application/octet-stream")
                    .build()
            }
            val gzBytes = http.newCall(req).execute().use { res ->
                if (!res.isSuccessful) throw IllegalStateException(failure(res.code, tr("the code patch")))
                val body = res.body ?: throw IllegalStateException(tr("Empty code patch."))
                val total = body.contentLength().takeIf { it > 0 } ?: offer.gzSize.takeIf { it > 0 } ?: manifest.gzSize
                val out = ByteArrayOutputStream()
                body.byteStream().use { input ->
                    val buf = ByteArray(1 shl 15)
                    var done = 0L
                    var lastPct = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (done > MAX_PATCH_DEX_BYTES) throw IllegalStateException(tr("Code patch download too large."))
                        if (total > 0) {
                            val pct = ((done * 100L) / total).toInt().coerceIn(0, 95)
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct / 100f)
                            }
                        }
                    }
                }
                out.toByteArray()
            }
            decompressAndVerifyDex(gzBytes, manifest.dexSize)
        }

        CodePatchRuntime.stageAndActivate(
            context = app,
            run = manifest.run,
            baseFingerprint = manifest.baseFingerprint,
            dexSha256 = manifest.dexSha256,
            signatureBase64 = manifest.signatureBase64,
            dexBytes = dexBytes,
        )
        onProgress(1f)
        lastResult.value = tr("Code patch applied. Restarting…")
        withContext(Dispatchers.Main) { CodePatchRuntime.restartApp(app) }
    }

    /** `.dex.gz`를 상한 보호 하에 해제하고 매니페스트의 [expectedDexSize]와 정확히 일치하는지 검증한다. */
    internal fun decompressAndVerifyDex(gzBytes: ByteArray, expectedDexSize: Long): ByteArray {
        if (expectedDexSize <= 0L || expectedDexSize > MAX_PATCH_DEX_BYTES) {
            throw IllegalStateException(trf("Code patch size out of bounds: %s", expectedDexSize))
        }
        val initialCap = expectedDexSize.coerceIn(1024L, (1 shl 20).toLong()).toInt()
        val decompressed = ByteArrayOutputStream(initialCap)
        GZIPInputStream(gzBytes.inputStream()).use { gz ->
            val buf = ByteArray(1 shl 15)
            var totalOut = 0L
            while (true) {
                val n = gz.read(buf)
                if (n < 0) break
                totalOut += n
                if (totalOut > expectedDexSize || totalOut > MAX_PATCH_DEX_BYTES) {
                    throw IllegalStateException(trf("Code patch exceeds expected size (%s bytes).", expectedDexSize))
                }
                decompressed.write(buf, 0, n)
            }
        }
        val result = decompressed.toByteArray()
        if (result.size.toLong() != expectedDexSize) {
            throw IllegalStateException(trf("Code patch size mismatch: expected %s, got %s.", expectedDexSize, result.size))
        }
        return result
    }

    /** `browser_download_url`이 있으면 우선 사용해 익명 GitHub API 쿼터 소모를 줄인다. */
    internal fun apkDownloadRequest(release: Release): Request =
        if (release.downloadUrl.isNotBlank()) {
            Request.Builder().url(release.downloadUrl).build()
        } else {
            Request.Builder()
                .url("https://api.github.com/repos/$REPO/releases/assets/${release.assetId}")
                .header("Accept", "application/octet-stream")
                .build()
        }

    private suspend fun downloadAndOpenApkInstaller(
        app: Context,
        release: Release,
        onProgress: (Float) -> Unit,
    ) {
        val apk = withContext(Dispatchers.IO) {
            val dir = java.io.File(app.cacheDir, "updates").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() } // older downloads
            val out = java.io.File(dir, "soksak-${release.run}.apk")
            val req = apkDownloadRequest(release)
            http.newCall(req).execute().use { res ->
                if (!res.isSuccessful) throw IllegalStateException(failure(res.code, tr("the APK")))
                val body = res.body ?: throw IllegalStateException(tr("Empty download."))
                val total = body.contentLength().takeIf { it > 0 } ?: release.size
                out.outputStream().use { o ->
                    body.byteStream().use { input ->
                        val buf = ByteArray(1 shl 16)
                        var done = 0L
                        var lastPct = -1
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            o.write(buf, 0, n)
                            done += n
                            if (total > 0) {
                                val pct = ((done * 100L) / total).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    onProgress(pct / 100f)
                                }
                            }
                        }
                    }
                }
            }
            out
        }
        onProgress(1f)
        val uri = androidx.core.content.FileProvider.getUriForFile(app, "${app.packageName}.updates", apk)
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        withContext(Dispatchers.Main) { app.startActivity(view) }
        lastResult.value = tr("Installer opened. Confirm there to finish.")
    }
}
