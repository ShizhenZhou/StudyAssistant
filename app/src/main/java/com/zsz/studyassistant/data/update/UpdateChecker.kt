package com.zsz.studyassistant.data

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import com.zsz.studyassistant.BuildConfig
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * 应用内更新：查 GitHub Releases → 下载 → **校验（SHA-256 + 签名证书）** → 交给系统安装器。
 *
 * 设计要点：
 *  - 仓库是**公开**的，所以不需要任何 token（未认证 API 限流 60 次/小时，自用足够）。
 *  - 每个 Release 约定**恰好 1 个 APK 附件**（见 README「发布签名」），按发行线优先选择 `StudyAssistant-*.apk` 或 `SACompat-*.apk`。
 *  - **双重校验**：
 *      ① SHA-256：与 GitHub Release API 里 asset 的 `digest` 字段（`sha256:…`）比对；
 *      ② 签名证书：读下载包的签名证书 SHA-256，与**内置的期望指纹**比对 → 防伪造包。
 *  - ⚠️ 期望指纹是硬编码常量：[EXPECTED_CERT_SHA256]。**将来若更换签名证书（key rotation 再换一次），
 *    必须同步改这里**，否则 App 会把合法的新包判定为「校验失败」。见 DEV_ENV_NOTES 的签名章节。
 */
object UpdateChecker {

    private const val TAG = "UpdateChecker"

    const val REPO = "ShizhenZhou/StudyAssistant"
    const val REPO_URL = "https://github.com/$REPO"
    const val RELEASES_URL = "$REPO_URL/releases"
    private const val RELEASES_API = "https://api.github.com/repos/$REPO/releases"
    private const val API_LATEST = "$RELEASES_API/latest"
    internal const val MAIN_LATEST_MANIFEST = "$RELEASES_URL/latest/download/update-manifest.json"
    internal const val COMPAT_HINTS_URL = "https://raw.githubusercontent.com/$REPO/main/config/compat-update-hints.json"

    /** 本项目 release 包的签名证书 SHA-256（小写十六进制）；换证书时必须同步修改 */
    const val EXPECTED_CERT_SHA256 = "aa5829963eff107cab82e13c555bb9032358b58725548caec7f471a900beb533"

    enum class Channel { STABLE, BETA }

    data class AvailableReleases(val stable: ReleaseInfo? = null, val beta: ReleaseInfo? = null,
                                 val historyComplete: Boolean = true,
                                 /** Transient trust of metadata, independent of APK signature verification. */
                                 val metadataTrusted: Boolean = true) {
        fun updates(eligible: (ReleaseInfo) -> Boolean): List<ReleaseInfo> {
            val release = stable?.takeIf(eligible)
            val preview = beta?.takeIf(eligible)
            return listOfNotNull(preview, release)
        }
        fun notification(context: Context): ReleaseInfo? =
            listOfNotNull(stable, beta).firstOrNull { shouldNotify(context, it) }
    }

    internal fun compareReleases(a: ReleaseInfo, b: ReleaseInfo): Int {
        if (a.versionCode != null && b.versionCode != null && a.versionCode != b.versionCode)
            return a.versionCode.compareTo(b.versionCode)
        val order = compareVersions(a.displayVersion, b.displayVersion)
        if (order != 0) return order
        return BuildIdentity.assetTime(a.assetName, a.displayVersion).compareTo(BuildIdentity.assetTime(b.assetName, b.displayVersion))
    }

    /** 一个可下载的新版本 */
    data class ReleaseInfo(
        val tagName: String,        // v0.6.1
        val version: String,        // 0.6.1
        val notes: String,          // Release 说明（Markdown）
        val assetName: String,
        val assetUrl: String,       // browser_download_url
        val assetSha256: String?,   // API 的 digest 字段，形如 sha256:xxxx（可能为空）
        val assetSize: Long,
        /** 附件上传时间（epoch ms）：用于识别「同一版本被替换成新构建」 */
        val assetUploadedAt: Long = 0L,
        val minSdk: Int? = legacyMinSdk(version),
        val versionCode: Long? = null,
        /** Transient diagnosis only; downloaded records retain their existing schema. */
        val compatibilityIssue: String? = null,
        val channel: Channel = Channel.STABLE,
        /** Explicit verified metadata, or inherited from a missed, installable stable release. */
        val mandatory: Boolean = false,
        val deltas: List<UpdateDeltaInfo> = emptyList(),
        /** In-memory graph from already fetched, compatible official release manifests. */
        val deltaHistory: List<UpdateDeltaStep> = emptyList(),
        val distribution: String = "main",
        val maxSdk: Int? = null
    ) {
        /** Display the published suffix; keep numeric normalization for compatibility/comparison only. */
        val displayVersion: String get() = tagName.removePrefix("compat_").removePrefix("v").removePrefix("V").ifBlank { version }
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private const val VERSION_TAG = """v[0-9]+(?:\.[0-9]+){2,3}(?:_beta(?:[1-9][0-9]*)?)?"""
    private val shortCompatTag = Regex("${VERSION_TAG}_Compat")
    private val legacyCompatTag = Regex("compat_$VERSION_TAG(?:_Compat)?")

    internal fun isCompatHintTag(tag: String): Boolean =
        tag.length <= 80 && (shortCompatTag.matches(tag) || legacyCompatTag.matches(tag))

    private fun tagDistribution(tag: String): String =
        if (tag.startsWith("compat_") || shortCompatTag.matches(tag)) "compat" else "main"

    /** Only immutable, already published legacy versions have an implicit platform requirement. */
    internal fun legacyMinSdk(version: String): Int? =
        if (Regex("0\\.\\d+\\.\\d+(?:\\.\\d+)?").matches(version) &&
            version.split('.').all { it.toIntOrNull() != null } && !isNewer(version, "0.6.7.8")) 28 else null

    fun compatibilityError(release: ReleaseInfo, deviceSdk: Int = Build.VERSION.SDK_INT,
                           distribution: String = BuildConfig.DISTRIBUTION): String? = when {
        release.distribution != distribution -> "update.distributionIncompatible"
        release.minSdk == null || release.minSdk <= 0 -> release.compatibilityIssue ?: "update.compatibilityUnknown"
        release.minSdk > deviceSdk -> "update.incompatible"
        release.maxSdk != null && deviceSdk > release.maxSdk -> "update.distributionIncompatible"
        release.distribution == "compat" && (release.minSdk != 28 || release.maxSdk != 35) -> "update.distributionIncompatible"
        else -> null
    }

    internal fun isReleaseAssetUrl(url: String, tag: String): Boolean = runCatching {
        val uri = java.net.URI(url)
        UpdateTransport.isCanonicalUrl(url) && uri.host == "github.com" &&
            uri.query == null && uri.fragment == null &&
            uri.path.startsWith("/$REPO/releases/download/$tag/") &&
            uri.path.substringAfter("/$REPO/releases/download/$tag/").let { it.isNotEmpty() && '/' !in it }
    }.getOrDefault(false)

    private fun parseManifest(text: String): JsonObject {
        require(text.toByteArray(Charsets.UTF_8).size <= 65536)
        return json.parseToJsonElement(text.removePrefix("\uFEFF")).jsonObject
    }

    /** Bind compatibility data to the selected signed APK, including its digest when GitHub supplies one. */
    internal fun withManifest(release: ReleaseInfo, text: String): ReleaseInfo? =
        runCatching { parseManifest(text) }.getOrNull()?.let { withManifest(release, it) }

    private fun withManifest(release: ReleaseInfo, root: JsonObject): ReleaseInfo? = runCatching {
        fun value(key: String) = root[key]!!.jsonPrimitive.content
        val distribution = root["distribution"]?.jsonPrimitive?.content ?: "main"
        require(distribution in setOf("main", "compat"))
        require(tagDistribution(release.tagName) == distribution)
        // Schema 2 also protects existing main clients, which ignore distribution and
        // otherwise compare the globally increasing versionCode before versionName.
        require(value("schema") == (if (distribution == "compat") "2" else "1") && value("version") == release.version)
        val channel = root["channel"]?.jsonPrimitive?.content
        require(channel == null || channel in setOf("stable", "beta"))
        val mandatory = root["mandatory"]?.let {
            val flag = it as? JsonPrimitive ?: error("Invalid mandatory flag")
            require(!flag.isString)
            flag.booleanOrNull ?: error("Invalid mandatory flag")
        } ?: false
        val min = value("minSdk").toInt().also { require(it > 0) }
        val max = root["maxSdk"]?.jsonPrimitive?.content?.toInt()?.also { require(it >= min) }
        require(distribution != "compat" || (min == 28 && max == 35))
        val code = value("versionCode").toLong().also { require(it > 0) }
        val digest = value("apkSha256").lowercase().also { require(Regex("[0-9a-f]{64}").matches(it)) }
        require(value("apkName") == release.assetName && value("apkSize").toLong() == release.assetSize && release.assetSize > 0)
        require(release.assetSha256 == null || release.assetSha256.equals(digest, true))
        // Optional transport metadata cannot invalidate an otherwise usable full APK.
        val deltas = (root["deltas"] as? JsonArray)?.takeIf { it.size <= 8 }?.mapNotNull { entry ->
            runCatching {
                val delta = entry.jsonObject
                fun field(key: String) = delta[key]!!.jsonPrimitive.content
                val format = field("format").also { require(UpdateDelta.supports(it)) }
                val baseSha = field("baseSha256").lowercase().also { require(Regex("[0-9a-f]{64}").matches(it)) }
                val patchSha = field("patchSha256").lowercase().also { require(Regex("[0-9a-f]{64}").matches(it)) }
                val baseSize = field("baseSize").toLong().also { require(it in 1..536870912L) }
                val patchSize = field("patchSize").toLong().also { require(it in 1..536870912L && it < release.assetSize) }
                val name = field("patchName").also {
                    require(it.length <= 180 && Regex("[A-Za-z0-9][A-Za-z0-9_.-]*\\.gdiff\\.gz").matches(it))
                }
                val url = release.assetUrl.substringBeforeLast('/') + "/" + name
                require(isReleaseAssetUrl(url, release.tagName))
                UpdateDeltaInfo(format, baseSha, baseSize, name, url, patchSha, patchSize)
            }.getOrNull()
        }.orEmpty().distinctBy { it.baseSha256 to it.format }
        release.copy(minSdk = min, maxSdk = max, distribution = distribution, versionCode = code, assetSha256 = digest, compatibilityIssue = null,
            channel = if (channel == "beta" || release.channel == Channel.BETA) Channel.BETA else Channel.STABLE,
            mandatory = mandatory && channel != "beta" && release.channel == Channel.STABLE, deltas = deltas)
    }.getOrNull()

    private const val MANIFEST_MARKER = "<!-- studyassistant-update-manifest"
    private val inlineManifest = Regex("<!-- studyassistant-update-manifest\\r?\\n(.*?)\\r?\\n-->", RegexOption.DOT_MATCHES_ALL)

    /** Hide the wire format even from the app's plain-text release notes renderer. */
    internal fun visibleReleaseNotes(notes: String): String {
        val visible = StringBuilder()
        var cursor = 0
        while (cursor < notes.length) {
            val start = notes.indexOf("<!--", cursor)
            if (start < 0) { visible.append(notes, cursor, notes.length); break }
            visible.append(notes, cursor, start)
            // Hide malformed/truncated comments too. This is display-only; inlineManifest
            // remains strict and continues to reject malformed compatibility metadata.
            val end = notes.indexOf("-->", start + 4)
            if (end < 0) break
            cursor = end + 3
        }
        return visible.toString().trim()
    }

    internal data class ManifestEndpoint(val url: String, val api: Boolean = false)
    internal sealed interface ManifestFetch {
        data class Body(val text: String, val official: Boolean = true) : ManifestFetch
        data object Unavailable : ManifestFetch
        data object Invalid : ManifestFetch
    }

    /** A manifest edge is usable only while its exact official attachment is actually listed. */
    private fun withAvailableDeltas(release: ReleaseInfo, assets: List<JsonObject>): ReleaseInfo =
        release.copy(deltas = release.deltas.filter { delta ->
            fun JsonObject.field(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
            val asset = assets.filter { it.field("name") == delta.patchName }.singleOrNull()
            asset != null && asset.field("size")?.toLongOrNull() == delta.patchSize &&
                asset.field("browser_download_url") == delta.patchUrl &&
                (asset.field("digest").isNullOrBlank() || asset.field("digest").equals("sha256:" + delta.patchSha256, true))
        })

    /** Pure resolver: all supported sources bind the exact same APK identity. */
    internal fun resolveManifest(release: ReleaseInfo, assets: List<JsonObject>,
                                 read: (ManifestEndpoint) -> ManifestFetch): ReleaseInfo {
        val inline = inlineManifest.findAll(release.notes).toList()
        val markerCount = Regex(Regex.escape(MANIFEST_MARKER)).findAll(release.notes).count()
        var invalid = markerCount > 0
        if (inline.size == 1 && markerCount == 1) {
            withManifest(release, inline.single().groupValues[1])?.let { return withAvailableDeltas(it, assets) }
        }
        val entries = assets.filter { (it["name"] as? JsonPrimitive)?.contentOrNull == "update-manifest.json" }
        fun failed(issue: String) = release.copy(minSdk = null, compatibilityIssue = issue)
        if (entries.isEmpty()) return if (invalid) failed("update.compatibilityInvalid") else release
        if (entries.size != 1) return failed("update.compatibilityInvalid")
        val asset = entries.single()
        fun value(key: String) = (asset[key] as? JsonPrimitive)?.contentOrNull
        val url = value("browser_download_url").orEmpty()
        val size = value("size")?.toLongOrNull()
        if (size == null || size !in 1..65536 || !isReleaseAssetUrl(url, release.tagName))
            return failed("update.compatibilityInvalid")
        val endpoints = mutableListOf(ManifestEndpoint(url))
        value("id")?.toLongOrNull()?.takeIf { it > 0 }?.let { id ->
            endpoints += ManifestEndpoint("https://api.github.com/repos/$REPO/releases/assets/$id", api = true)
        }
        for (endpoint in endpoints) {
            when (val result = read(endpoint)) {
                is ManifestFetch.Body -> {
                    withManifest(release, result.text)?.let { return withAvailableDeltas(it, assets) }
                    invalid = true
                }
                ManifestFetch.Invalid -> invalid = true
                ManifestFetch.Unavailable -> Unit
            }
        }
        return failed(if (invalid) "update.compatibilityInvalid" else "update.compatibilityUnavailable")
    }

    /** One check snapshots settings and remembers failed routes; concurrent checks never share routing state. */
    private class FetchSession(
        val config: UpdateTransport.Config,
        val clientFor: (OkHttpClient) -> OkHttpClient,
        private val rateLimitedApiRoutes: MutableSet<Int> = mutableSetOf()
    ) {
        private val failedRoutes = mutableSetOf<String>()
        fun fork(): FetchSession = FetchSession(config, clientFor, rateLimitedApiRoutes)

        fun read(url: String, client: OkHttpClient, limit: Long, accept: String,
                 failureScope: String? = null, officialOnly: Boolean = false,
                 rejectHttpErrors: Boolean = false): ManifestFetch {
            if (!UpdateTransport.isCanonicalUrl(url)) return ManifestFetch.Invalid
            val host = java.net.URI(url).host
            val scope = failureScope ?: host
            for ((index, address) in UpdateTransport.urls(url, config).withIndex()) {
                if (officialOnly && index > 0) break
                if (host == "api.github.com" && index in rateLimitedApiRoutes) continue
                val route = "$scope:$index"
                if (route in failedRoutes) continue
                try {
                    val request = Request.Builder().url(address)
                        .cacheControl(UpdateHttpCache.revalidate)
                        .header("User-Agent", "StudyAssistant-Update")
                        .header("Accept", accept).header("X-GitHub-Api-Version", "2022-11-28").build()
                    clientFor(client).newCall(request).execute().use { response ->
                        val body = response.body
                        if (!response.isSuccessful || body == null) {
                            val code = response.code
                            if (host == "api.github.com" && (code == 429 || code == 403 &&
                                    (response.header("X-RateLimit-Remaining") == "0" ||
                                     response.header("Retry-After") != null ||
                                     response.peekBody(4096).string().contains("rate limit", ignoreCase = true)))) {
                                rateLimitedApiRoutes += index
                            }
                            if (rejectHttpErrors && code in 400..499 && code !in listOf(403, 408, 429))
                                return ManifestFetch.Invalid
                            failedRoutes += route
                            return@use
                        }
                        val type = body.contentType()
                        if (type?.subtype?.contains("html", ignoreCase = true) == true) {
                            failedRoutes += route
                            return@use
                        }
                        if (body.contentLength() > limit) return ManifestFetch.Invalid
                        val source = body.source()
                        source.request(limit + 1)
                        if (source.buffer.size > limit) return ManifestFetch.Invalid
                        val text = source.readUtf8()
                        // Some gateway error pages omit or mislabel Content-Type.
                        if (text.trimStart('\uFEFF', ' ', '\r', '\n', '\t').startsWith("<")) {
                            failedRoutes += route
                            return@use
                        }
                        return ManifestFetch.Body(text, official = index == 0)
                    }
                } catch (_: SecurityException) {
                    // Some systems deny network access with EACCES rather than IOException.
                    // Changing routes cannot restore permission; keep the last confirmed update state.
                    return ManifestFetch.Unavailable
                } catch (_: java.io.IOException) {
                    // Cache failures per origin/route so history does not repeat slow failures.
                    failedRoutes += route
                }
            }
            return ManifestFetch.Unavailable
        }
    }

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private val manifestClient: OkHttpClient by lazy {
        client.newBuilder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS).retryOnConnectionFailure(false).followSslRedirects(false).build()
    }

    // Bound the entire metadata response, including servers that keep trickling bytes.
    // APK downloads keep their existing streaming timeouts on the base client.
    private val metadataClient: OkHttpClient by lazy {
        client.newBuilder().callTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false).followSslRedirects(false).build()
    }

    /** 当前已安装版本（PackageManager 读，避免与构建号不一致） */
    fun installedVersion(context: Context): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0.0.0"
    } catch (e: Exception) {
        "0.0.0"
    }

    /** 去掉前缀 v，并截掉 `_beta` 这类后缀，便于比较 */
    fun normalizeVersion(raw: String): String =
        raw.trim().removePrefix("compat_").removePrefix("v").removePrefix("V").substringBefore('_').trim()

    private val betaSuffix = Regex("_beta([1-9][0-9]*)?$")

    /** Missing numeric components count as zero. For the same base: legacy beta < beta1 < beta2 < stable. */
    internal fun compareVersions(a: String, b: String): Int {
        val pa = normalizeVersion(a).split('.').map { it.toIntOrNull() ?: 0 }
        val pb = normalizeVersion(b).split('.').map { it.toIntOrNull() ?: 0 }
        val n = maxOf(pa.size, pb.size)
        for (i in 0 until n) {
            val x = pa.getOrElse(i) { 0 }
            val y = pb.getOrElse(i) { 0 }
            if (x != y) return x.compareTo(y)
        }
        fun betaNumber(raw: String) = betaSuffix.find(raw.trim().removeSuffix("_Compat"))?.groupValues?.get(1)?.ifEmpty { "0" }?.toBigInteger()
        return nullsLast<java.math.BigInteger>().compare(betaNumber(a), betaNumber(b))
    }

    fun isNewer(a: String, b: String): Boolean = compareVersions(a, b) > 0

    /** ISO8601（如 2026-09-25T03:11:00Z）→ epoch ms；解析失败返回 0 */
    private fun parseIsoMillis(iso: String?): Long = try {
        if (iso.isNullOrBlank()) 0L else java.time.Instant.parse(iso).toEpochMilli()
    } catch (e: Exception) { 0L }

    /** 本机安装/更新时间（epoch ms）：判断"发布物是否比本机新"用 */
    fun installedLastUpdateTime(context: Context): Long = try {
        context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
    } catch (e: Exception) { 0L }

    private val installedDigestCache = InstalledApkDigestCache()

    /** 本机**已安装 APK 自身**的 SHA-256（读 packageCodePath）：用于判断发布物内容是否变了 */
    fun installedApkSha256(context: Context): String? = try {
        installedDigestCache.read(File(context.packageCodePath), installedLastUpdateTime(context), ::sha256)
    } catch (e: Exception) {
        Log.w(TAG, "hash installed apk failed: ${e.message}")
        null
    }

    /** New APKs embed the same UTC timestamp used in their attachment name. Legacy APKs use digest fallback. */
    fun installedBuildTime(context: Context): Long = try {
        context.assets.open("build-time-utc.txt").bufferedReader(Charsets.UTF_8).use { BuildIdentity.parseStamp(it.readText().trim()) }
    } catch (_: Exception) { 0L }

    fun sameVersionNewBuild(context: Context, rel: ReleaseInfo): Boolean {
        val installedAt = installedBuildTime(context)
        val publishedAt = BuildIdentity.assetTime(rel.assetName, rel.displayVersion)
        if (installedAt > 0 && publishedAt > 0 && publishedAt < installedAt) return false
        // No remote digest means hashing the local file cannot resolve anything.
        return BuildIdentity.isReplacement(installedAt, publishedAt,
            rel.assetSha256?.let { installedApkSha256(context) }, rel.assetSha256)
    }

    /** 是否有更新：**版本更高**，或**同一版本但发布物是更晚的新构建** */
    fun hasUpdate(context: Context, rel: ReleaseInfo): Boolean {
        if (rel.distribution != BuildConfig.DISTRIBUTION) return false
        val installed = installedVersion(context)
        val code = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode }.getOrNull()
        if (code != null && rel.versionCode != null && code != rel.versionCode) return rel.versionCode > code
        val order = compareVersions(rel.displayVersion, installed)
        return order > 0 || (order == 0 && sameVersionNewBuild(context, rel))
    }

    // ── 「跳过此版本」与「上次检查时间」的本地持久化 ──────────────────────────
    // 与主题/界面语言共用 settings 这个 SharedPreferences（自用场景，不必另开文件）
    private const val PREFS = "settings"
    private const val KEY_SKIPPED = "update_skipped_version"
    private const val KEY_LAST_CHECK = "update_last_check_at"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 用户「跳过此版本」记下的版本标识；旧版已保存的裸 Beta 使用基础版本号。 */
    fun skippedVersion(context: Context, channel: Channel = Channel.STABLE): String? =
        prefs(context).getString(skipKey(channel), null)?.takeIf { it.isNotBlank() }

    /** 这个发布物是否正是用户跳过的那一版 */
    fun isSkipped(context: Context, rel: ReleaseInfo): Boolean =
        !rel.mandatory && skipIdentity(rel.displayVersion) == skippedVersion(context, rel.channel)

    internal fun skipIdentity(version: String): String =
        version.trim().removePrefix("v").removePrefix("V").removeSuffix("_Compat").removeSuffix("_beta")

    private fun skipKey(channel: Channel) = if (channel == Channel.BETA) KEY_SKIPPED + "_beta" else KEY_SKIPPED
    fun skipVersion(context: Context, version: String, channel: Channel = Channel.STABLE) {
        prefs(context).edit().putString(skipKey(channel), skipIdentity(version)).apply()
    }

    fun clearSkippedVersion(context: Context, channel: Channel = Channel.STABLE) {
        prefs(context).edit().remove(skipKey(channel)).apply()
    }

    /** 上次**成功**检查的时间（epoch ms；0 = 从未成功检查过） */
    fun lastCheckAt(context: Context): Long = prefs(context).getLong(KEY_LAST_CHECK, 0L)

    fun markChecked(context: Context, at: Long = System.currentTimeMillis()) {
        prefs(context).edit().putLong(KEY_LAST_CHECK, at).apply()
    }

    /**
     * 是否该提示用户更新 = [hasUpdate] **且**不是用户已跳过的版本。
     * 跳过只影响"提示"，不影响手动检查时看到的最新版本信息。
     */
    fun shouldNotify(context: Context, rel: ReleaseInfo): Boolean =
        compatibilityError(rel) == null && hasUpdate(context, rel) && !isSkipped(context, rel)

    /**
     * Release 说明（Markdown）→ 适合直接显示的纯文本。
     * GitHub 的说明是 `### 标题` / `- 列表` / `**加粗**` 这种 Markdown，
     * 直接塞进 Text 会看到一堆 `#`、`*`；这里做**最小化**清洗（不引 Markdown 渲染依赖）：
     *   · 行首 `#` 去掉；`**粗体**`/`__粗体__` 去掉标记；行首 `-`/`*` 换成 `·`；
     *   · 行内 ` 反引号 ` 去掉；连续空行压成一个；首尾空白去掉。
     */
    fun prettyReleaseNotes(markdown: String): String {
        if (markdown.isBlank()) return ""
        val out = StringBuilder()
        var blank = false
        for (raw in visibleReleaseNotes(markdown).lines()) {
            var line = raw.trimEnd()
            line = line.replace(Regex("^\\s{0,3}#{1,6}\\s*"), "")   // ### 标题
            line = line.replace(Regex("^\\s*[-*+]\\s+"), "· ")      // - 列表
            line = line.replace(Regex("\\*\\*(.+?)\\*\\*"), "$1")   // **粗体**
            line = line.replace(Regex("__(.+?)__"), "$1")
            line = line.replace("`", "")
            if (line.isBlank()) {
                if (out.isEmpty() || blank) continue
                blank = true
            } else {
                blank = false
            }
            out.append(line).append('\n')
        }
        return out.toString().trim()
    }

    /** Parse GitHub's explicit channel; never infer beta from arbitrary prose or version numbers. */
    internal fun parseRelease(root: JsonObject): Pair<ReleaseInfo, List<JsonObject>>? = runCatching {
        if (root["draft"]?.jsonPrimitive?.booleanOrNull == true) return null
        val tag = root["tag_name"]!!.jsonPrimitive.content
        val notes = root["body"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val version = normalizeVersion(tag)
        val assets = root["assets"]!!.jsonArray.mapNotNull { it as? JsonObject }
        val apks = assets.filter { it["name"]?.jsonPrimitive?.contentOrNull?.endsWith(".apk") == true }
        val distribution = tagDistribution(tag)
        val apkPrefix = if (distribution == "compat") "SACompat-" else "StudyAssistant-"
        val fullVersion = tag.trim().removePrefix("compat_").removePrefix("v").removePrefix("V")
        val asset = apks.filter {
            val name = it["name"]!!.jsonPrimitive.content
            name.startsWith(apkPrefix) || (distribution == "compat" && fullVersion.endsWith("_Compat") &&
                (name.startsWith("SA-$fullVersion-") || name.startsWith("SA-ENF-$fullVersion-")))
        }.maxByOrNull { BuildIdentity.assetTime(it["name"]!!.jsonPrimitive.content, fullVersion) }
            ?: apks.firstOrNull() ?: return null
        val name = asset["name"]!!.jsonPrimitive.content
        val url = asset["browser_download_url"]!!.jsonPrimitive.content
        if (!isReleaseAssetUrl(url, tag)) return null
        val inlineChannel = inlineManifest.find(notes)?.groupValues?.get(1)?.let {
            runCatching { json.parseToJsonElement(it).jsonObject["channel"]?.jsonPrimitive?.contentOrNull }.getOrNull()
        }
        val channel = if (root["prerelease"]?.jsonPrimitive?.booleanOrNull == true || inlineChannel == "beta") Channel.BETA else Channel.STABLE
        val digest = asset["digest"]?.jsonPrimitive?.contentOrNull?.removePrefix("sha256:")?.lowercase()
        ReleaseInfo(tag, version, notes, name, url, digest?.takeIf { Regex("[0-9a-f]{64}").matches(it) },
            asset["size"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L,
            parseIsoMillis(asset["updated_at"]?.jsonPrimitive?.contentOrNull).takeIf { it > 0 }
                ?: parseIsoMillis(asset["created_at"]?.jsonPrimitive?.contentOrNull), channel = channel,
            distribution = distribution) to assets
    }.getOrNull()

    private data class ReleaseDocument(val value: JsonElement, val official: Boolean)
    private data class DiscoveredRelease(val release: ReleaseInfo, val trusted: Boolean, val directOnly: Boolean = false)

    private fun releaseDocument(url: String, session: FetchSession, failureScope: String? = null): ReleaseDocument? {
        val response = session.read(url, metadataClient, 2_000_000, "application/vnd.github+json",
            failureScope = failureScope)
        // Syntactically/semantically invalid JSON is not a transport failure: never mask it via a mirror.
        return (response as? ManifestFetch.Body)?.let {
            runCatching { ReleaseDocument(json.parseToJsonElement(it.text), it.official) }.getOrNull()
        }
    }

    private fun hydrate(value: Pair<ReleaseInfo, List<JsonObject>>, session: FetchSession,
                        officialListing: Boolean): DiscoveredRelease {
        // Inline metadata has the listing's provenance. For an attachment, the resolver
        // returns on the first accepted body, so its last body is the only one that can confer authority.
        var officialManifest = true
        val release = resolveManifest(value.first, value.second) { endpoint ->
            session.read(endpoint.url, manifestClient, 65536,
                if (endpoint.api) "application/octet-stream" else "application/json").also {
                if (it is ManifestFetch.Body) officialManifest = it.official
            }
        }
        val trusted = officialListing && officialManifest
        return DiscoveredRelease(release.copy(notes = visibleReleaseNotes(release.notes),
            mandatory = trusted && release.mandatory), trusted)
    }

    private fun latest(session: FetchSession): DiscoveredRelease? {
        val document = releaseDocument(API_LATEST, session) ?: return null
        return (document.value as? JsonObject)?.let(::parseRelease)?.let { hydrate(it, session, document.official) }
    }

    private fun directReleaseManifest(tag: String, channel: Channel, root: JsonObject): ReleaseInfo? = runCatching {
        require(root["channel"] == JsonPrimitive(if (channel == Channel.BETA) "beta" else "stable"))
        val name = root["apkName"]!!.jsonPrimitive.content
        val size = root["apkSize"]!!.jsonPrimitive.content.toLong().also { require(it in 1..536870912L) }
        val version = tag.removePrefix("compat_v").removePrefix("v")
        val exactVersion = Regex.escape(version)
        val stamp = "[0-9]{12}(?:[0-9]{2})?"
        val distribution = tagDistribution(tag)
        val allowedName = if (distribution == "main" || version.endsWith("_Compat")) "(?:SA|SA-ENF)-$exactVersion-$stamp\\.apk"
            else "SACompat-$exactVersion-$stamp(?:-ENF)?\\.apk"
        require(Regex(allowedName).matches(name) && BuildIdentity.assetTime(name, version) > 0)
        val url = "$RELEASES_URL/download/$tag/$name"
        require(isReleaseAssetUrl(url, tag))
        val candidate = ReleaseInfo(tag, normalizeVersion(tag), "", name, url, null, size,
            channel = channel, distribution = distribution)
        // The attachment supplies an APK digest, but it has no independently listed patch assets.
        withManifest(candidate, root)?.copy(mandatory = false, deltas = emptyList())
    }.getOrNull()

    private fun directMainLatest(session: FetchSession, deviceSdk: Int): DiscoveredRelease? {
        val result = session.read(MAIN_LATEST_MANIFEST, manifestClient, 65536, "application/json",
            MAIN_LATEST_MANIFEST, officialOnly = true) as? ManifestFetch.Body ?: return null
        val root = runCatching { parseManifest(result.text) }.getOrNull() ?: return null
        val version = (root["version"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        if (!Regex("[0-9]+(?:\\.[0-9]+){2,3}").matches(version)) return null
        val release = directReleaseManifest("v$version", Channel.STABLE, root) ?: return null
        if (compatibilityError(release, deviceSdk, "main") != null) return null
        return DiscoveredRelease(release, trusted = false, directOnly = true)
    }

    private fun hintedCompatReleases(listSession: FetchSession, deviceSdk: Int,
                                     listedTags: Set<String>): Pair<DiscoveredRelease?, DiscoveredRelease?> {
        val hintsSession = listSession.fork()
        val response = hintsSession.read(COMPAT_HINTS_URL, manifestClient, 4096, "application/json")
            as? ManifestFetch.Body ?: return null to null
        val hints = runCatching { json.parseToJsonElement(response.text.removePrefix("\uFEFF")) as? JsonObject }
            .getOrNull()?.takeIf { it["schema"] == JsonPrimitive(1) } ?: return null to null

        fun discover(key: String, channel: Channel): DiscoveredRelease? {
            val tag = (hints[key] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            val beta = channel == Channel.BETA
            if (!isCompatHintTag(tag) || betaSuffix.containsMatchIn(tag.removeSuffix("_Compat")) != beta) return null
            val session = listSession.fork()
            val url = "$RELEASES_API/tags/$tag"
            val accept = "application/vnd.github+json"
            val official = session.read(url, metadataClient, 2_000_000, accept, url,
                officialOnly = true, rejectHttpErrors = true)
            if (official == ManifestFetch.Unavailable && tag !in listedTags) {
                val manifestUrl = "$RELEASES_URL/download/$tag/update-manifest.json"
                when (val direct = session.read(manifestUrl, manifestClient, 65536, "application/json", manifestUrl,
                    officialOnly = true, rejectHttpErrors = true)) {
                    is ManifestFetch.Body -> return runCatching { parseManifest(direct.text) }.getOrNull()
                        ?.let { directReleaseManifest(tag, channel, it) }
                        ?.takeIf { inCurrentDistribution(it, "compat", deviceSdk) }
                        ?.let { DiscoveredRelease(it, trusted = false, directOnly = true) }
                    ManifestFetch.Invalid -> return null
                    ManifestFetch.Unavailable -> Unit
                }
            }
            val rest = if (official == ManifestFetch.Unavailable && session.config.enabled)
                session.read(url, metadataClient, 2_000_000, accept, url, rejectHttpErrors = true)
            else official
            val body = rest as? ManifestFetch.Body ?: return null
            val document = runCatching { json.parseToJsonElement(body.text) as? JsonObject }.getOrNull() ?: return null
            if (document["tag_name"] != JsonPrimitive(tag) || document["draft"] != JsonPrimitive(false) ||
                document["prerelease"] != JsonPrimitive(beta)) return null
            val candidate = parseRelease(document)?.takeIf { it.first.channel == channel } ?: return null
            return hydrate(candidate, session, response.official && body.official).takeIf {
                it.release.channel == channel && inCurrentDistribution(it.release, "compat", deviceSdk)
            }
        }

        // Each channel can use a different route. A mirrored beta cannot affect stable trust.
        return discover("stableTag", Channel.STABLE) to discover("betaTag", Channel.BETA)
    }

    /** Stable-only fallback remains compatible with existing published releases. */
    suspend fun fetchLatest(context: Context? = null): ReleaseInfo? = withContext(Dispatchers.IO) {
        if (BuildConfig.DISTRIBUTION == "compat") return@withContext fetchAvailable(context)?.stable
        val session = FetchSession(context?.let(UpdateTransport::load) ?: UpdateTransport.Config(),
            clientFor = { UpdateHttpCache.client(context, it) })
        latest(session)?.release?.takeIf { compatibilityError(it) == null }
            ?: directMainLatest(session, Build.VERSION.SDK_INT)?.release
    }

    /** Attachment metadata may reveal that an apparent stable candidate is actually beta. */
    internal fun resolveAvailable(candidates: List<Pair<ReleaseInfo,List<JsonObject>>>,
        distribution: String = BuildConfig.DISTRIBUTION,
        deviceSdk: Int = Build.VERSION.SDK_INT,
        hydrateCandidate: (Pair<ReleaseInfo,List<JsonObject>>) -> ReleaseInfo): AvailableReleases {
        val previews=mutableListOf<ReleaseInfo>()
        val order=Comparator<Pair<ReleaseInfo,List<JsonObject>>> { a,b -> compareReleases(b.first,a.first) }
        var stable: ReleaseInfo?=null
        for (candidate in candidates.filter { it.first.channel==Channel.STABLE && it.first.distribution==distribution }.sortedWith(order)) {
            val resolved=hydrateCandidate(candidate)
            if (!inCurrentDistribution(resolved, distribution, deviceSdk)) continue
            if (resolved.channel==Channel.STABLE) { stable=resolved; break }
            previews+=resolved
        }
        for (candidate in candidates.filter { it.first.channel==Channel.BETA && it.first.distribution==distribution }.sortedWith(order)) {
            val resolved = hydrateCandidate(candidate)
            if (inCurrentDistribution(resolved, distribution, deviceSdk)) { previews += resolved; break }
        }
        return AvailableReleases(stable,previews.maxWithOrNull(::compareReleases))
    }

    private fun inCurrentDistribution(release: ReleaseInfo, distribution: String = BuildConfig.DISTRIBUTION,
                                      deviceSdk: Int = Build.VERSION.SDK_INT): Boolean =
        release.distribution == distribution &&
            (distribution != "compat" || compatibilityError(release, deviceSdk, distribution) == null)

    /** A missed required release applies to the latest *installable* stable, never to a beta. */
    internal fun stableUpdate(candidates: List<ReleaseInfo>, deviceSdk: Int,
                              distribution: String = BuildConfig.DISTRIBUTION,
                              eligible: (ReleaseInfo) -> Boolean): ReleaseInfo? {
        val updates = candidates.filter { it.channel == Channel.STABLE &&
            compatibilityError(it, deviceSdk, distribution) == null && eligible(it) }
        return updates.maxWithOrNull(::compareReleases)?.let { latest ->
            latest.copy(mandatory = updates.any { it.mandatory })
        }
    }

    private val releaseReads = InFlightReads<Pair<String?, UpdateTransport.Config>, AvailableReleases?>()

    suspend fun fetchAvailable(context: Context? = null): AvailableReleases? = withContext(Dispatchers.IO) {
        val app = context?.applicationContext
        val config = app?.let(UpdateTransport::load) ?: UpdateTransport.Config()
        releaseReads.read(app?.applicationInfo?.dataDir to config) {
            fetchAvailable(app, BuildConfig.DISTRIBUTION, Build.VERSION.SDK_INT, config) {
                UpdateHttpCache.client(app, it)
            }
        }
    }

    internal suspend fun fetchAvailable(context: Context?, distribution: String, deviceSdk: Int,
                                        config: UpdateTransport.Config,
                                        clientFor: (OkHttpClient) -> OkHttpClient): AvailableReleases? {
        // Releases are ordered by creation date, not version. Read every page so an old
        // installation cannot miss an ENF release beyond the first 30/100 entries.
        val session = FetchSession(config, clientFor)
        val parsed = mutableListOf<Pair<ReleaseInfo, List<JsonObject>>>()
        val listedSources = mutableMapOf<String, Boolean>()
        val listedCompatTags = mutableSetOf<String>()
        var officialHistory = true
        var complete = false
        // Ordinary pagination failures leave /latest and manifest requests available.
        for (page in 1..100) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val document = releaseDocument("$RELEASES_API?per_page=100&page=$page", session, RELEASES_API) ?: break
            val entries = document.value as? JsonArray ?: break
            officialHistory = officialHistory && document.official
            parsed += entries.mapNotNull {
                val release = it as? JsonObject ?: return@mapNotNull null
                if (distribution == "compat") {
                    (release["tag_name"] as? JsonPrimitive)?.contentOrNull
                        ?.takeIf(::isCompatHintTag)?.let(listedCompatTags::add)
                }
                val candidate = parseRelease(release) ?: return@mapNotNull null
                // Official pages are read first. Keep their asset identities when a later page repeats them.
                candidate.takeIf { listedSources.putIfAbsent(it.first.assetUrl, document.official) == null }
            }
            if (entries.size < 100) { complete = officialHistory; break }
        }
        val resolved = mutableMapOf<String, DiscoveredRelease>()
        fun once(candidate: Pair<ReleaseInfo, List<JsonObject>>) = resolved.getOrPut(candidate.first.assetUrl) {
            hydrate(candidate, session, listedSources.getValue(candidate.first.assetUrl))
        }
        val result = resolveAvailable(parsed, distribution, deviceSdk) { once(it).release }
        val (stableHint, betaHint) = if (distribution == "compat" && (!complete || result.stable == null))
            hintedCompatReleases(session, deviceSdk, listedCompatTags) else null to null
        // Only REST-verified hints can replace a release established by the official listing.
        val hintedStable = stableHint?.takeIf { it.trusted || result.stable == null }
        val hintedBeta = betaHint?.takeIf { it.trusted || result.beta == null }
        if (hintedStable != null || hintedBeta != null) complete = false
        val order = Comparator<DiscoveredRelease> { a, b -> compareReleases(a.release, b.release) }
        var stable = listOfNotNull(result.stable?.let { resolved[it.assetUrl] }, hintedStable).maxWithOrNull(order)
        var beta = listOfNotNull(result.beta?.let { resolved[it.assetUrl] }, hintedBeta).maxWithOrNull(order)
        if (distribution == "main" && stable == null) latest(session)
            ?.takeIf { inCurrentDistribution(it.release, distribution, deviceSdk) }?.let { fallback ->
                complete = false
                if (fallback.release.channel == Channel.STABLE) stable = fallback
                else beta = listOfNotNull(beta, fallback).maxWithOrNull(order)
            }
        val compatibleStable = stable?.release?.let { compatibilityError(it, deviceSdk, distribution) == null } == true
        if (distribution == "main" && !compatibleStable) {
            directMainLatest(session, deviceSdk)?.let { fallback ->
                stable = fallback
                complete = false
            }
        }

        fun embedded(candidate: Pair<ReleaseInfo, List<JsonObject>>): DiscoveredRelease? {
            val release = candidate.first
            val inline = inlineManifest.findAll(release.notes).toList().singleOrNull() ?: return null
            if (Regex(Regex.escape(MANIFEST_MARKER)).findAll(release.notes).count() != 1) return null
            val manifest = withManifest(release, inline.groupValues[1]) ?: return null
            val trusted = listedSources.getValue(release.assetUrl)
            return DiscoveredRelease(withAvailableDeltas(manifest, candidate.second).copy(
                notes = visibleReleaseNotes(manifest.notes), mandatory = trusted && manifest.mandatory), trusted)
        }

        val installed = context?.let(::installedVersion)
        val history = parsed.filter { it.first.channel == Channel.STABLE &&
            it.first.distribution == distribution }.mapNotNull { candidate ->
            val release = candidate.first
            // ENF names can trigger a metadata request. Only an official manifest can establish a requirement.
            resolved[release.assetUrl] ?: embedded(candidate) ?: if (installed != null &&
                (compareVersions(release.displayVersion, installed) >= 0 || release.assetName.endsWith("-ENF.apk") ||
                    release.assetName.startsWith("SA-ENF-"))) once(candidate) else null
        } + listOfNotNull(stable, hintedStable)
        // A mirrored or unavailable manifest cannot revoke a previously confirmed requirement.
        if (history.any { !it.trusted || it.release.compatibilityIssue != null }) complete = false
        val updates = history.filter { context == null || hasUpdate(context, it.release) }
        val required = stableUpdate(updates.filter { it.trusted }.map { it.release }, deviceSdk, distribution) { true }
            ?.takeIf { it.mandatory }
        if (required != null) {
            // A real requirement must always point to an independently confirmed installable release.
            stable = DiscoveredRelease(required, trusted = true)
        } else if (context != null) {
            stable = updates.filter { it.release.channel == Channel.STABLE &&
                compatibilityError(it.release, deviceSdk, distribution) == null }.maxWithOrNull(order) ?: stable
        }

        // Reuse inline manifests from the same release listing; no requests per intermediate version.
        val deltaReleases = parsed.mapNotNull { resolved[it.first.assetUrl] ?: embedded(it) }
            .plus(listOfNotNull(hintedStable, hintedBeta))
            .filter { compatibilityError(it.release, deviceSdk, distribution) == null }
        fun withDeltaHistory(discovered: DiscoveredRelease?): ReleaseInfo? {
            val target = discovered?.release ?: return null
            if (discovered.directOnly) return target
            return target.copy(deltaHistory = deltaReleases
                .filter { !target.mandatory || it.trusted }.map { it.release }
                .filter { compareReleases(it, target) <= 0 }
                .flatMap { source -> source.deltas.mapNotNull { delta -> source.assetSha256?.let {
                    UpdateDeltaStep(delta, it, source.assetSize, source.tagName)
                } } }.distinct())
        }
        return AvailableReleases(stable = withDeltaHistory(stable), beta = withDeltaHistory(beta),
            historyComplete = complete, metadataTrusted = stable?.trusted ?: complete)
            .takeIf { it.stable != null || it.beta != null }
    }

    /** 下载到 [dest]，[onProgress] 回调 0..100（-1 表示总长度未知） */
    suspend fun download(url: String, dest: File, onProgress: (Int) -> Unit): Boolean = kotlinx.coroutines.supervisorScope {
        val call = client.newCall(Request.Builder().url(url).build())
        val work = async(Dispatchers.IO) {
            dest.parentFile?.mkdirs()
            call.execute().use { response ->
                check(response.isSuccessful)
                val body = checkNotNull(response.body)
                val total = body.contentLength()
                body.byteStream().use { input -> dest.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L; var last = -2
                    while (true) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read); done += read
                        val percent = if(total > 0) ((done * 100) / total).toInt() else -1
                        if(percent != last) { last = percent; onProgress(percent) }
                    }
                    output.flush()
                } }
            }
            true
        }
        try { work.await() }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { false }
        finally { call.cancel() }
    }

    /** 文件的 SHA-256（小写十六进制） */
    fun sha256(file: File): String? = try {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { ins ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val r = ins.read(buf)
                if (r <= 0) break
                md.update(buf, 0, r)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    } catch (e: Exception) {
        null
    }

    /** 读取 APK 的签名证书 SHA-256（小写十六进制）；读不到返回 null */
    @Suppress("DEPRECATION")
    fun apkSignerSha256(context: Context, apk: File): String? = try {
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val info = context.packageManager.getPackageArchiveInfo(apk.absolutePath, flags)
        val signers = info?.signingInfo?.apkContentsSigners
            ?: info?.signingInfo?.let { if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory }
        val first = signers?.firstOrNull() ?: return null
        MessageDigest.getInstance("SHA-256").digest(first.toByteArray())
            .joinToString("") { "%02x".format(it) }
    } catch (e: Exception) {
        Log.w(TAG, "read signer failed: ${e.message}")
        null
    }

    /** 校验结果 */
    data class VerifyResult(val ok: Boolean, val shaOk: Boolean, val signerOk: Boolean, val actualSigner: String?)

    /**
     * 双重校验：SHA-256（有 digest 才查）+ 签名证书。
     * 注意：**签名证书必须匹配**（这是防伪造的关键）；SHA 只在 API 给了 digest 时作为附加校验。
     */
    internal fun apkSdkCompatible(actualMinSdk: Int?, deviceSdk: Int, expectedMinSdk: Int? = null): Boolean =
        actualMinSdk != null && actualMinSdk > 0 && actualMinSdk <= deviceSdk &&
            (expectedMinSdk == null || actualMinSdk == expectedMinSdk)

    fun verify(context: Context, apk: File, expectedSha256: String?, expectedVersion: String? = null,
        expectedMinSdk: Int? = null, expectedVersionCode: Long? = null): VerifyResult {
        val actualSha = sha256(apk)
        val shaOk = expectedSha256 == null || (actualSha != null && actualSha.equals(expectedSha256, true))
        val actualSigner = apkSignerSha256(context, apk)
        val signerOk = actualSigner != null && actualSigner.equals(EXPECTED_CERT_SHA256, true)
        val info = context.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)
        val installed = context.packageManager.getPackageInfo(context.packageName, 0)
        val identityOk = info != null && info.packageName == context.packageName &&
            info.longVersionCode >= installed.longVersionCode &&
            (expectedVersionCode == null || info.longVersionCode == expectedVersionCode) &&
            (expectedVersion == null || info.versionName == expectedVersion)
        val sdkOk = apkSdkCompatible(info?.applicationInfo?.minSdkVersion, Build.VERSION.SDK_INT, expectedMinSdk)
        return VerifyResult(ok = shaOk && signerOk && identityOk && sdkOk, shaOk = shaOk, signerOk = signerOk, actualSigner = actualSigner)
    }

    /** 下载目录（cacheDir/updates，配合 FileProvider 的 file_paths.xml） */
    fun downloadDir(context: Context): File = File(context.cacheDir, "updates").apply { mkdirs() }

    /** 清理旧的下载包，避免 cacheDir 堆积 */
    fun clearDownloads(context: Context) {
        try { downloadDir(context).listFiles()?.forEach { it.delete() } } catch (_: Exception) {}
    }
}
