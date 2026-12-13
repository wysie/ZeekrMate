package com.openzeekr.app.push

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.openzeekr.app.config.ConfigStore
import com.openzeekr.app.config.SecretsConfig
import com.openzeekr.app.net.OverseasSign
import com.openzeekr.app.util.Logx
import com.openzeekr.app.util.catchingFailure
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal enum class PushStatus { UNCONFIGURED, WAITING, REGISTERING, REGISTERED, FAILED }

/** Registration is acknowledged separately from an actual alert reaching the phone. */
internal fun registrationAccepted(httpCode: Int, body: String): Boolean {
    if (httpCode !in 200..299) return false
    val result = catchingFailure { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
    val endpoint = (result?.get("data") as? JsonObject)?.get("endpoint") as? JsonPrimitive
    return (result?.get("code") as? JsonPrimitive)?.content == "200" &&
        endpoint?.isString == true && endpoint.content.isNotBlank()
}

/** Phone-only message-centre registration. The five-minute inbox check runs independently. */
internal class PushRegistrar(
    context: Context,
    private val store: ConfigStore,
    private val scope: CoroutineScope,
) {
    private val configured = FirebaseApp.getApps(context).any { it.name == FirebaseApp.DEFAULT_APP_NAME }
    private val status = MutableStateFlow(if (configured) PushStatus.WAITING else PushStatus.UNCONFIGURED)
    val state = status.asStateFlow()
    private val requests = Mutex()
    // Fetching the initial token can also trigger onNewToken. Avoid a second registration POST.
    private var registeredFor: Target? = null
    private var registeredToken: String? = null
    private val http by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    // Login may complete well after launch. Re-register on account/region changes only.
    private data class Target(val receiver: String, val gateway: String, val region: String)

    private fun target(cfg: SecretsConfig): Target? {
        if (cfg.accessToken.isBlank() || !cfg.overseasReady) return null
        return openId(cfg).takeIf { it.isNotBlank() }?.let { Target(it, cfg.messageCoreUrl, cfg.snsRegion) }
    }

    suspend fun observeAccount() {
        if (!configured) {
            Logx.d(TAG, "Push unavailable in this build")
            return
        }
        store.config.map(::target).distinctUntilChanged().collect { account ->
            if (account == null) {
                registeredFor = null
                registeredToken = null
                status.value = PushStatus.WAITING
            } else {
                scope.launch { register(account) }
            }
        }
    }

    fun onNewToken(token: String) {
        val account = target(store.current()) ?: return
        if (configured) scope.launch { register(account, token) }
    }

    private suspend fun register(account: Target, rotatedToken: String? = null) = requests.withLock {
        if (account != target(store.current())) return@withLock
        if (account == registeredFor && (rotatedToken == null || rotatedToken == registeredToken)) {
            status.value = PushStatus.REGISTERED
            return@withLock
        }
        status.value = PushStatus.REGISTERING
        val accepted = catchingFailure {
            val token = rotatedToken ?: requireNotNull(currentFcmToken())
            val cfg = store.current()
            if (account != target(cfg)) return@withLock
            if (post(cfg, SYNC_PATH, syncBody(token, account.receiver, account.region))) token else null
        }.getOrNull()
        if (account == target(store.current())) {
            registeredFor = if (accepted == null) null else account
            registeredToken = accepted
            status.value = if (accepted != null) PushStatus.REGISTERED else PushStatus.FAILED
            Logx.d(TAG, "Push registration accepted=" + (accepted != null))
        }
    }

    /** Keep the original account for the whole request, even after local sign-out. */
    fun disableOnLogout() {
        if (!configured) return
        val cfg = store.current()
        val account = target(cfg) ?: return
        scope.launch {
            requests.withLock {
                registeredFor = null
                registeredToken = null
                catchingFailure {
                    val token = currentFcmToken() ?: return@withLock
                    post(cfg, DISABLE_PATH, disableBody(token, account.receiver))
                }.onFailure { Logx.w(TAG, "Could not unregister push") }
            }
        }
    }

    private fun syncBody(token: String, openId: String, snsRegion: String): String =
        buildJsonObject {
            put("appId", APP_ID)
            put("deviceToken", token)
            put("platformType", 1)
            put("receive", openId)
            put("region", snsRegion)
        }.toString()

    private fun disableBody(token: String, receiver: String): String = buildJsonObject {
        put("appId", APP_ID)
        put("deviceToken", token)
        put("receive", receiver)
    }.toString()

    /** Account openId (mcs `receive`): the persisted uuid, else recovered from the azure token's
     *  `uuid` claim, else the bearer's `openId`/`sub` — so a resumed session (config saved before
     *  accountUuid existed) still registers instead of silently no-op'ing. */
    private fun openId(cfg: SecretsConfig): String =
        cfg.accountUuid
            .ifBlank { jwtClaim(cfg.azureToken, "uuid") }
            .ifBlank { jwtClaim(cfg.accessToken, "openId") }
            .ifBlank { jwtClaim(cfg.accessToken, "sub") }

    /** The Authorization every gateway-pub-azure call uses: the server-issued azure token, falling
     *  back to the TSP bearer before azure login — identical to [OverseasAppAuthInterceptor]. */
    private fun authToken(cfg: SecretsConfig): String =
        cfg.azureToken.ifBlank { cfg.accessToken }

    private suspend fun post(cfg: SecretsConfig, path: String, bodyJson: String) = withContext(Dispatchers.IO) {
        val url = "${cfg.messageCoreUrl}$path"
        val bodyBytes = bodyJson.toByteArray(Charsets.UTF_8)

        val httpUrl = url.toHttpUrl()
        val xDate = OverseasSign.dateHeader()
        val sig = OverseasSign.signature(
            method = "POST",
            path = httpUrl.encodedPath,
            sortedQuery = OverseasSign.sortedQuery(httpUrl),
            accessKey = cfg.overseasAccessKey,
            xDate = xDate,
            secret = cfg.overseasSecretKey,
        )
        val digest = OverseasSign.digest(bodyBytes, cfg.overseasSecretKey)
        val auth = authToken(cfg)

        val req = Request.Builder()
            .url(url)
            .post(bodyBytes.toRequestBody(JSON))
            // message-centre identifiers (stock m.A() header set on every mcs call)
            .header("msgClientId", MSG_CLIENT_ID)
            .header("msgAppId", APP_ID)
            .header("app-authorization", MSG_CLIENT_ID)
            .header("App-Code", APP_CODE)
            .header("Tmp-Tenant-Code", TENANT)
            .header("appId", "TSP")
            .header("appCode", "eu-app")
            .header("appSecret", "zeekr_tis")
            .header("Client-Id", CLIENT_ID)
            .header("Brand", "ZEEKR")
            .header("Device-Type", "app")
            .header("Call-Source", "android")
            .header("Content-Type", "application/json; charset=UTF-8")
            // overseas AK/SK HMAC signature over the request + body digest
            .header("X-DATE", xDate)
            .header("X-HMAC-ALGORITHM", OverseasSign.ALGORITHM)
            .header("X-HMAC-ACCESS-KEY", cfg.overseasAccessKey)
            .header("X-HMAC-SIGNATURE", sig)
            .header("X-HMAC-DIGEST", digest)
            // Server-issued azure token (verbatim, no "Bearer"), exactly like the working inbox path.
            .apply { if (auth.isNotBlank()) header("Authorization", auth) }
            .build()

        http.newCall(req).execute().use { resp ->
            // Registration responses can contain unique endpoint identifiers. Never log the body.
            Logx.d(TAG, "Message centre HTTP ${resp.code}")
            if (path == SYNC_PATH) registrationAccepted(resp.code, resp.body?.string().orEmpty())
            else resp.isSuccessful
        }
    }

    /** Suspends on the FCM token Task without pulling in kotlinx-coroutines-play-services. */
    private suspend fun currentFcmToken(): String? = suspendCancellableCoroutine { cont ->
        FirebaseMessaging.getInstance().token
            .addOnSuccessListener { t -> cont.resume(t?.takeIf { it.isNotBlank() }) }
            .addOnFailureListener { e -> cont.resumeWithException(e) }
    }

    private companion object {
        private const val TAG = "push"

        // Message-centre service host is region-derived (SecretsConfig.messageCoreUrl). The
        // region/url response returns an EMPTY messageCoreUrl, so the "zom-message-core" segment is
        // fixed like the stock app; only the gateway host and the SNS region vary per region.
        const val SYNC_PATH = "/open-api/v1/mcs/notice/receiver/equipment/relation/sycn"   // (stock spelling)
        const val DISABLE_PATH = "/open-api/v1/mcs/notice/receiver/equipment/relation/disable"

        const val APP_ID = "10008"           // prod push id (== msgAppId)
        const val MSG_CLIENT_ID = "1009"     // prod tenant (== app-authorization)
        const val CLIENT_ID = "1d1921ad4d314ab7b0042a2fe0f479c3"
        const val APP_CODE = "1JwLroFkFFIpgFGdTRrm4_nzkkwDkfHj7RxJQb7J8tc"
        const val TENANT = "3300671070785540000"

        private val JSON = "application/json; charset=UTF-8".toMediaType()

        /** Extract one string claim from a JWT payload segment (base64url), dependency-free. */
        private fun jwtClaim(jwt: String, claim: String): String {
            val payload = jwt.split('.').getOrNull(1) ?: return ""
            val json = catchingFailure {
                String(android.util.Base64.decode(payload, android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING))
            }.getOrNull() ?: return ""
            return Regex("\"" + Regex.escape(claim) + "\"\\s*:\\s*\"([^\"]*)\"")
                .find(json)?.groupValues?.get(1).orEmpty()
        }
    }
}
