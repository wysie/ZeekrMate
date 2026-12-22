package com.openzeekr.app.net

import com.openzeekr.app.util.Logx
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

data class ReleaseInfo(val version: String, val tag: String, val url: String, val notes: String, val apk: ReleaseApk? = null)

data class ReleaseApk(val url: String, val size: Long, val sha256: String)

sealed interface UpdateResult {
    data class Available(val release: ReleaseInfo) : UpdateResult
    data object Current : UpdateResult
    data object NoRelease : UpdateResult
    data object Unavailable : UpdateResult
}

object UpdateChecker {
    private const val REPO = "wysie/ZeekrMate"
    private const val LATEST_URL = "https://api.github.com/repos/$REPO/releases/latest"
    private const val MAX_RESPONSE_BYTES = 1_048_576L
    private val client by lazy {
        OkHttpClient.Builder().callTimeout(20, java.util.concurrent.TimeUnit.SECONDS).build()
    }
    private val versionPattern = Regex("""[vV]?(\d+(?:\.\d+)*)(?:[-+][a-zA-Z0-9.+-]+)?""")

    fun check(installed: String): UpdateResult {
        val request = Request.Builder().url(LATEST_URL)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "ZeekrMate")
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                val body = response.body
                if (!response.isSuccessful || body == null) return interpret(installed, response.code, null)
                if (body.contentLength() > MAX_RESPONSE_BYTES || body.source().request(MAX_RESPONSE_BYTES + 1)) {
                    return UpdateResult.Unavailable
                }
                interpret(installed, response.code, body.string())
            }
        } catch (error: java.io.IOException) {
            Logx.d("update", "GitHub release check failed: ${error.message}")
            UpdateResult.Unavailable
        }
    }

    internal fun interpret(installed: String, status: Int, body: String?): UpdateResult {
        if (status == 404) return UpdateResult.NoRelease
        if (status != 200 || body == null) return UpdateResult.Unavailable
        val release = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return UpdateResult.Unavailable
        val tag = (release["tag_name"] as? JsonPrimitive)?.contentOrNull
            ?: return UpdateResult.Unavailable
        val latest = parts(tag) ?: return UpdateResult.Unavailable
        if (release["draft"] == JsonPrimitive(true) || release["prerelease"] == JsonPrimitive(true)) return UpdateResult.NoRelease
        val current = parts(installed) ?: return UpdateResult.Unavailable
        for (i in 0 until maxOf(current.size, latest.size)) {
            val comparison = latest.getOrElse(i) { 0 }.compareTo(current.getOrElse(i) { 0 })
            if (comparison < 0) return UpdateResult.Current
            if (comparison > 0) {
                val notes = (release["body"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                return UpdateResult.Available(ReleaseInfo(tag.trimStart('v', 'V'), tag,
                    "https://github.com/$REPO/releases/tag/$tag", notes, phoneApk(release, tag)))
            }
        }
        return UpdateResult.Current
    }

    private fun phoneApk(release: JsonObject, tag: String): ReleaseApk? {
        val name = "ZeekrMate-${tag.trimStart('v', 'V')}.apk"
        val asset = (release["assets"] as? JsonArray)?.filterIsInstance<JsonObject>()?.singleOrNull {
            (it["name"] as? JsonPrimitive)?.contentOrNull == name
        } ?: return null
        val expected = "https://github.com/$REPO/releases/download/$tag/$name"
        val url = (asset["browser_download_url"] as? JsonPrimitive)?.contentOrNull ?: return null
        if (url != expected) return null
        val size = (asset["size"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 } ?: return null
        val digest = (asset["digest"] as? JsonPrimitive)?.contentOrNull ?: return null
        if (!digest.matches(Regex("sha256:[0-9a-fA-F]{64}"))) return null
        return ReleaseApk(url, size, digest.substringAfter(':').lowercase())
    }

    private fun parts(version: String): List<Int>? =
        versionPattern.matchEntire(version)?.groupValues?.get(1)?.split('.')?.map { it.toIntOrNull() ?: return null }
}
