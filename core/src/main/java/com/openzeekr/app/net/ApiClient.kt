package com.openzeekr.app.net

import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import com.openzeekr.app.config.ConfigStore
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import java.util.concurrent.TimeUnit

/**
 * Builds the [TspApi]. The base URL is read from config at build time; if the
 * user changes it, call [rebuild]. Interceptor order:
 *   1. HeaderInterceptor  (adds x-api/device/auth headers)
 *   2. SignInterceptor    (signs the fully-decorated request)
 *   3. logging            (last, so it prints the signed request)
 */
class ApiClient private constructor(private val store: ConfigStore) {

    // NOTE: declared BEFORE retrofit/api so it is initialized before build() runs.
    // (Kotlin initializes properties top-to-bottom; build() uses `json`.)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false; isLenient = true }

    internal val transport = buildTransport()

    @Volatile private var retrofit: Retrofit = build()
    @Volatile var api: TspApi = retrofit.create(TspApi::class.java)
        private set

    private fun buildTransport(): OkHttpClient {
        // Route OkHttp logging into the on-device log (Logx) at BASIC level: the request line +
        // response status/size only, NOT the per-header dump. In a tester log the full header dump was
        // ~91% of all lines and evicted the BLE/prox diagnostics from the capped ring buffer, so we drop
        // it here; the app's own scrubbed summary lines (status/net/login) carry the meaningful detail.
        // The level is flipped to NONE when HTTP logging is off, so nothing is even formatted then.
        val logging = HttpLog.interceptor().apply { level = HttpLoggingInterceptor.Level.BASIC }
        return OkHttpClient.Builder()
            .followRedirects(false)
            .callTimeout(45, TimeUnit.SECONDS)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .addInterceptor(HeaderInterceptor(store))
            .addInterceptor(KickoutInterceptor(store))
            .addInterceptor(SignInterceptor(store))
            // Signs the overseas-app inbox host with its own HMAC AK/SK (the two above
            // passthrough for that host); no-op for every other request.
            .addInterceptor(OverseasAppAuthInterceptor(store))
            .addInterceptor { chain ->
                val request = chain.request()
                if (!com.openzeekr.app.util.Logx.isHttpEnabled || request.url.encodedPath.endsWith("/trafficMall/getJumpInfo")) {
                    // The SIM Store handoff refers to a particular vehicle and returns a signed session URL.
                    chain.proceed(request)
                } else {
                    logging.intercept(chain)
                }
            }
            .build()

    }

    private fun build(): Retrofit {
        val base = store.current().baseUrl.trimEnd('/') + "/"
        return Retrofit.Builder()
            .baseUrl(base)
            .client(transport)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
    }

    /** Re-create the client after the base URL (or algo) changes. */
    fun rebuild() {
        retrofit = build()
        api = retrofit.create(TspApi::class.java)
    }

    companion object {
        @Volatile private var INSTANCE: ApiClient? = null
        fun get(store: ConfigStore): ApiClient =
            INSTANCE ?: synchronized(this) { INSTANCE ?: ApiClient(store).also { INSTANCE = it } }
    }
}

/**
 * Central redaction policy for every OkHttp HTTP log in the app.
 *
 * HTTP logging is gated OFF by default (see [com.openzeekr.app.util.Logx]); this does NOT change
 * that. It only guarantees that WHEN a user turns HTTP logging on, no secret still reaches the log:
 *   a) sensitive HEADERS are masked via [HttpLoggingInterceptor.redactHeader] (case-insensitive), and
 *   b) sensitive VALUES inside request/response BODIES - which redactHeader does NOT touch - are
 *      scrubbed to "***" by [scrub] before the line ever reaches [com.openzeekr.app.util.Logx].
 *
 * All three OkHttp loggers (this [ApiClient], [AccountLogin], [DkProvisioning]) build their
 * interceptor via [interceptor], and the one hand-rolled response-body log line in [AccountLogin]
 * runs through [scrub], so redaction is defined in exactly one place.
 */
object HttpLog {
    /** Header names whose value must never appear in the log. redactHeader is case-insensitive,
     *  so the casing variants below are belt-and-braces (they collapse to one entry each). */
    private val SENSITIVE_HEADERS = listOf(
        "Authorization", "authorization",
        "X-SIGNATURE", "x-signature", "X-Api-Signature", "x-sign",
        "X-HMAC-SIGNATURE", "X-HMAC-ACCESS-KEY", "X-HMAC-DIGEST",
        "Cookie", "Set-Cookie",
        "x-device-id", "X-Device-Id", "X-DEVICE-ID", "X-DEVICE-IDENTIFIER",
        "x-vin", "X-VIN",
        "ak", "sk", "openId", "Client-Id", "client-id", "timeMillis",
        "app-authorization", "appSecret", "X-API-SIGNATURE-NONCE",
    )

    /** JSON / query / form keys whose VALUE must be masked in a body or URL. Matched as a prefix
     *  (so e.g. "cmacKey" also catches "cmacKeyCert", "vin" catches "vinKey"/"vinIv", "token"
     *  catches "tokenValue"/"tokenName"). Case-insensitive. Over-matching only ever redacts MORE. */
    private val SENSITIVE_KEYS = listOf(
        "access_token", "refresh_token", "accessToken", "refreshToken", "id_token", "tokenValue", "tokenName", "token",
        "password", "passwd", "pwd",
        "signature", "sign", "appSecret", "secret",
        "openId", "deviceIdentifier", "deviceId", "email", "userId", "uuid", "bleMac", "authCode",
        "cmacKey", "digitalKey", "privateKey", "priKey", "csr", "cert",
        "phoneNumber", "mobile", "vin", "dkId", "bookId", "clientId", "endpoint",
        "latitude", "longitude", "address", "sessionId", "authorization", "appInstanceId",
        "tspCode",
    )

    private val keyAlt = "(?:ak|sk|code)(?![a-z0-9_])|" + SENSITIVE_KEYS.joinToString("|") +
        "|[a-z0-9_-]{1,48}(?:email|token|password|secret|vin|deviceId|userId|uuid|signature|KeyCert)"
    private val privateValue = Regex(
        """(?i)(?:\b[a-z0-9._%+-]+@[a-z0-9.-]+\.[a-z]{2,}\b|\b(?:[a-f0-9]{2}:){5}[a-f0-9]{2}\b|\b[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}\b|(?<![a-z0-9])(?=[a-z0-9]{0,16}[0-9])[a-z0-9]{17}(?![a-z0-9])|\bBearer\s+[^\s,]+|\beyJ[\w.-]+)"""
    )
    // "key":"value"  ->  "key":"***"   (line-bounded: raw newlines can't occur inside a JSON string)
    // Consume escaped characters as pairs, including a truncated final escape.
    private val jsonQuoted = Regex(
        """("(?:$keyAlt)[A-Za-z0-9_]*"\s*:\s*")(?:[^"\\\r\n]++|\\[^\r\n])*+(?:"|\\?(?=[\r\n]|\z))""",
        RegexOption.IGNORE_CASE,
    )
    // "key":123 / true / null (unquoted scalar)  ->  "key":***
    private val jsonScalar = Regex("(\"(?:$keyAlt)[A-Za-z0-9_]*\"\\s*:\\s*)(?!\")[^,}\\]\\s]+", RegexOption.IGNORE_CASE)
    // key=value (form body / query string)  ->  key=***
    private val resultCode = Regex("[0-9]{1,6}")
    private val formKv = Regex("\\b((?:$keyAlt)[A-Za-z0-9_]*)=[^&\\s\"]*", RegexOption.IGNORE_CASE)

    /** Scrub secret VALUES out of a single log line before it is logged. */
    fun scrub(line: String): String {
        var s = jsonQuoted.replace(line) { m ->
            m.groupValues[1] + "***" + if (m.value.length > m.groupValues[1].length && m.value.endsWith('"')) "\"" else ""
        }
        s = jsonScalar.replace(s) { m -> m.groupValues[1] + "***" }
        // Public numeric result codes are useful in diagnostics. Keep OAuth/form
        // values masked, including numeric ones, along with all JSON "code" fields.
        s = formKv.replace(s) { m ->
            if (m.groupValues[1] == "code" && m.value.substringAfter('=').matches(resultCode) &&
                (m.range.first == 0 || s[m.range.first - 1].isWhitespace()) &&
                s.getOrNull(m.range.last + 1) != '&' && !s.contains("oauth", ignoreCase = true)) m.value
            else m.groupValues[1] + "=***"
        }
        return privateValue.replace(s, "***")
    }

    /** Logger that scrubs every line, then routes it into the on-device [com.openzeekr.app.util.Logx]. */
    private val logger = HttpLoggingInterceptor.Logger { message ->
        com.openzeekr.app.util.Logx.d("http", scrub(message))
    }

    /** A fresh [HttpLoggingInterceptor] with the header redaction + body scrubber already applied.
     *  Callers still control the .level (and gate it to NONE when HTTP logging is off). */
    fun interceptor(): HttpLoggingInterceptor =
        HttpLoggingInterceptor(logger).also { i -> SENSITIVE_HEADERS.forEach { i.redactHeader(it) } }
}
