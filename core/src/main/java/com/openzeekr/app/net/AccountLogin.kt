package com.openzeekr.app.net

import okio.source
import okio.buffer
import com.openzeekr.app.util.catchingFailure
import android.util.Base64
import com.openzeekr.app.config.ConfigStore
import com.openzeekr.app.util.Logx
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher

/**
 * The real Zeekr account login, ported from `zeekr_ev_api` (EU). Runs the
 * multi-step flow across the user-center host (X-HMAC signed) and the TSP
 * gateway (X-SIGNATURE signed), and writes accessToken + userId + vin into config.
 *
 *   checkUserV2 -> loginByEmailEncrypt -> user/info -> tspCode -> bearer_login
 *   -> vehicle-list (for VIN)
 *
 * (EU hosts are used directly; the region/url discovery step is skipped since
 * this build is EU-only. Add it back for multi-region.)
 */
class AccountLogin(private val store: ConfigStore) {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val jsonMedia = "application/json; charset=UTF-8".toMediaType()

    /** user-center session token (from loginByEmailEncrypt), added to later UC calls. */
    @Volatile private var ucToken: String = ""

    private val httpLog = HttpLog.interceptor().apply { level = okhttp3.logging.HttpLoggingInterceptor.Level.BASIC }
    private val httpLogGate = okhttp3.Interceptor { chain ->
        if (Logx.isHttpEnabled) httpLog.intercept(chain) else chain.proceed(chain.request())
    }

    // user-center client: DEFAULT_HEADERS + X-HMAC-* (key = hmac_access/secret)
    private val ucClient by lazy {
        sharedTransport.newBuilder()
            .addInterceptor(UcInterceptor())
            .addInterceptor(httpLogGate)
            .build()
    }

    private val tspClient get() = ApiClient.get(store).transport

    private inner class UcInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val cfg = store.current()
            val req = chain.request()
            req.requireGateway(cfg.azureHost)
            val b = req.newBuilder()
            ZeekrConst.defaultHeaders(cfg.countryCode).forEach { (k, v) -> if (req.header(k) == null) b.header(k, v) }
            if (ucToken.isNotBlank()) b.header("authorization", ucToken)
            val bodyBytes = req.body?.let { okio.Buffer().use { buf -> it.writeTo(buf); buf.readByteArray() } }
            val h = Signing.usercenterHmac(req.method, req.url.toString(), cfg.hmacAccessKey, cfg.hmacSecretKey, bodyBytes)
            b.header("X-HMAC-ALGORITHM", h.algorithm)
                .header("X-HMAC-SIGNATURE", h.signature)
                .header("X-HMAC-ACCESS-KEY", h.accessKey)
                .header("X-HMAC-DIGEST", h.digest)
                .header("X-DATE", h.date)
            return chain.proceed(b.build())
        }
    }

    suspend fun login(email: String, password: String): Result<Unit> = loginMutex.withLock {
        try { loginOnce(email, password) } finally { ucToken = "" }
    }

    private suspend fun loginOnce(email: String, password: String): Result<Unit> = withContext(Dispatchers.IO) {
        catchingFailure {
            val starting = store.current()
            val cfg = starting.copy(email = email.trim())
            require(listOf(cfg.azureHost, cfg.xchangerHost, cfg.baseUrl).all {
                com.openzeekr.app.config.validGateway(it)
            }) { "Invalid sign-in server address" }
            var country = cfg.countryCode
            var sessionClient = ""
            var sessionToken = ""
            Logx.d("login", "account sign-in started")
            Logx.d("login", "hmacAccessKey=${Logx.preview(cfg.hmacAccessKey)} hmacSecretKey=${Logx.preview(cfg.hmacSecretKey)}")
            Logx.d("login", "passwordPublicKey=${Logx.preview(cfg.passwordPublicKey)} prodSecret=${Logx.preview(cfg.prodSecret)}")
            Logx.d("login", "region=${cfg.regionCode} usercenter=${cfg.usercenterUrl} tsp=${cfg.baseUrl}")

            require(cfg.email.isNotBlank() && password.isNotBlank()) { "email/password not set (enter them in Settings → Account)" }
            require(cfg.hmacAccessKey.isNotBlank() && cfg.hmacSecretKey.isNotBlank()) { "hmac keys not set" }
            require(cfg.prodSecret.isNotBlank()) { "prod_secret not set" }
            require(cfg.passwordPublicKey.isNotBlank()) { "password_public_key not set" }
            val uc = cfg.usercenterUrl
            val tsp = cfg.baseUrl.trimEnd('/') + "/"

            // 1. check user exists (CANARY: validates the user-center HMAC before
            //    any password is ever submitted, so a transport bug can't cause a
            //    failed-password lockout).
            Logx.d("login", "step 1/6 checkUserV2 …")
            ucPost("$uc${ZeekrConst.CHECKUSER_URL}", buildJsonObject {
                put("email", cfg.email); put("checkType", "1")
            })
            Logx.d("login", "step 1/6 checkUserV2 OK")

            // 2. login (RSA-encrypted password) -> user-center token
            Logx.d("login", "step 2/6 loginByEmailEncrypt …")
            val encPw = encryptPassword(password, cfg.passwordPublicKey)
            val loginData = ucPost("$uc${ZeekrConst.LOGIN_URL}", buildJsonObject {
                put("code", ""); put("codeId", ""); put("email", cfg.email); put("password", encPw)
            })
            val tokenName = loginData?.get("tokenName")?.jsonPrimitive?.contentOrNull
            val tokenValue = loginData?.get("tokenValue")?.jsonPrimitive?.contentOrNull
            require(tokenName == "Authorization" && !tokenValue.isNullOrBlank()) { "login token missing ($tokenName)" }
            ucToken = tokenValue
            Logx.d("login", "step 2/6 login OK, ucToken=${Logx.preview(tokenValue)}")

            // 3. user info -> numeric userId
            Logx.d("login", "step 3/6 user/info …")
            val info = ucPost("$uc${ZeekrConst.USERINFO_URL}", null)
            val userId = info?.get("userId")?.jsonPrimitive?.contentOrNull
                ?: info?.get("id")?.jsonPrimitive?.contentOrNull
            val accountUuid = info?.get("uuid")?.jsonPrimitive?.contentOrNull

            // Check the retained identity before obtaining a vehicle session or registering push.
            val active = store.current()
            check(active.appInstanceId == cfg.appInstanceId && active.email == starting.email &&
                active.azureHost == cfg.azureHost && active.baseUrl == cfg.baseUrl && active.xchangerHost == cfg.xchangerHost &&
                active.userId == cfg.userId && active.accountUuid == cfg.accountUuid &&
                active.accessToken == cfg.accessToken) { "Account changed during sign-in" }
            requireSameAccount(cfg, userId, accountUuid)

            // 3b. Adopt the account's OWN country for the usercenter DEFAULT_HEADERS when it reports one, so
            //     a non-EU user on a region whose DEFAULT country isn't theirs (e.g. an Australian on the
            //     SEA region, which defaults to "SG") shows their real country instead of the region
            //     default. This is cosmetic for the cloud (login works with either country), so we ONLY
            //     override on a clean ISO-2 value and never fail on its absence - keeping the region default
            //     otherwise. The country then flows into every later call via UcInterceptor/HeaderInterceptor
            //     (both read store.current().countryCode per-request). It also survives a later region
            //     switch, since ConfigStore.setRegion treats a value != the region default as a manual edit.
            //     TODO(0.2.7): the candidate field names below are INFERRED from the stock userinfo shape -
            //     confirm against a live login and prune/extend them once the real field is known.
            catchingFailure {
                val acctCountry = listOf("countryCode", "country", "nationCode", "registCountry", "registerCountry", "nationality")
                    .firstNotNullOfOrNull { k ->
                        info?.get(k)?.jsonPrimitive?.contentOrNull?.takeIf { it.length == 2 && it.all(Char::isLetter) }
                    }?.uppercase()
                if (acctCountry != null && !acctCountry.equals(cfg.countryCode, ignoreCase = true)) {
                    Logx.d("login", "step 3b account country=$acctCountry (was ${cfg.countryCode}) - adopting for headers")
                    country = acctCountry
                }
            }.onFailure { Logx.d("login", "step 3b account-country adopt skipped: ${it.message}") }

            // 4. tsp code
            Logx.d("login", "step 4/6 tspCode …")
            val tspCodeData = ucGet("$uc${ZeekrConst.TSPCODE_URL}?tspClientId=${ZeekrConst.CLIENT_ID}")
            val tspCode = tspCodeData?.get("code")?.jsonPrimitive?.contentOrNull
                ?: error("no tsp code")
            Logx.d("login", "step 4/6 tspCode OK=${Logx.preview(tspCode)}")

            // 4b. xchanger (ECARX) DK-backend session. The stock app authenticates here after
            //     login; this is the registration path that makes the VEHICLE accept our device
            //     for BLE DK. Without it the car answers 0x0102 with EEC_confirmFailed (0x1010)
            //     instead of EEC_notAuthenticated (0x1011). Uses a SECOND OAuth client
            //     (app-authorization 1009). Best-effort — never blocks TSP login.
            catchingFailure {
                Logx.d("login", "step 4b xchanger tspCode (client ${ZeekrConst.XCHANGER_CLIENT_ID}) …")
                val xCodeData = exec(ucClient, Request.Builder()
                    .url("$uc${ZeekrConst.TSPCODE_URL}?tspClientId=${ZeekrConst.XCHANGER_CLIENT_ID}")
                    .header("app-authorization", "1009")
                    .header("client-id", ZeekrConst.XCHANGER_CLIENT_ID)
                    .get().build())
                val xAuthCode = xCodeData?.get("code")?.jsonPrimitive?.contentOrNull ?: error("no xchanger authCode")
                Logx.d("login", "step 4b xchanger authCode=${Logx.preview(xAuthCode)}")
                // Full HF headers: device-identity (HFOkHttpClientUtil$RequestInterceptor) PLUS the
                // X-SIGNATURE/X-TIMESTAMP the SignInterceptor adds (see hfSign). X-DEVICE-IDENTIFIER
                // is normally native getMobileId — we supply our own stable value.
                val nonce = java.util.UUID.randomUUID().toString()
                val devId = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(cfg.deviceIdentifier.ifBlank { "openzeekr" }.toByteArray())
                    .copyOf(16).joinToString("") { "%02x".format(it) }
                // HF signature (SignInterceptor / SignUtil.sign): HMAC-SHA1 over a canonical
                // string, keyed by getSignSecret()==appSecret==NativeSecretLib.getTSPSecretValue
                // ("EU","ONLINE") — the SAME value as our prod_secret (both TSP + HF stacks share
                // this SignInterceptor). Without X-SIGNATURE the server returns 1440 "验签签名不存在".
                val bodyStr = buildJsonObject { put("authCode", xAuthCode) }.toString()
                val ts = System.currentTimeMillis().toString()
                val hfKey = cfg.xchangerSignSecret.ifBlank {
                    Logx.w("login", "step 4b: xchanger_sign_secret not set — signature will fail (add it to secrets)")
                    cfg.xchangerSignSecret
                }
                val sig = hfSign(
                    signSecret = hfKey,
                    url = cfg.xchangerSessionUrl,
                    method = "POST",
                    body = bodyStr,
                    nonce = nonce,
                    sigVersion = "1.0",
                    timestamp = ts,
                    accept = ZeekrConst.XCHANGER_ACCEPT,
                )

                // xchanger uses its own envelope {code:1000, data:{…}} (not the 000000/success one),
                // so read the raw root and accept 1000 as success.
                // Header set mirrors stock's HFOkHttpClientUtil$RequestInterceptor for ZEEKR.
                // Only Accept + X-api-* participate in the signature; the rest are unsigned.
                // (No PLATFORM header — stock adds it only for GEELY/CMA operators, not ZEEKR.)
                val xRoot = execRoot(xchangerClient, Request.Builder()
                    .url(cfg.xchangerSessionUrl)
                    .header("urlname", "user-api")
                    .header("X-APP-ID", ZeekrConst.xchangerAppId(cfg.regionCode))
                    .header("Accept", ZeekrConst.XCHANGER_ACCEPT)
                    .header("Connection", "close")
                    .header("X-AGENT-TYPE", "android")
                    .header("X-DEVICE-TYPE", "mobile")
                    .header("X-OPERATOR-CODE", ZeekrConst.XCHANGER_OPERATOR)
                    .header("X-DEVICE-IDENTIFIER", devId)
                    .header("X-ENV-TYPE", "production")
                    .header("Accept-Encoding", "identity")
                    .header("X-VERSION", "zeekrNew")
                    .header("X-TIMEZONE", java.util.TimeZone.getDefault().id)
                    .header("Accept-Language", "en_US")
                    .header("X-api-signature-version", "1.0")
                    .header("X-api-signature-nonce", nonce)
                    .header("X-DEVICE-MANUFACTURE", ZeekrConst.XCHANGER_DEVICE_MANUFACTURE)
                    .header("X-DEVICE-BRAND", ZeekrConst.XCHANGER_DEVICE_BRAND)
                    .header("X-DEVICE-MODEL", ZeekrConst.XCHANGER_DEVICE_MODEL)
                    .header("X-DEVICE-RELEASE-DATE", "")
                    .header("X-AGENT-VERSION", ZeekrConst.XCHANGER_AGENT_VERSION)
                    .header("X-SIGNATURE", sig)
                    .header("X-TIMESTAMP", ts)
                    .post(bodyStr.toRequestBody(jsonMedia))
                    .build())
                val xCode = xRoot?.get("code")?.jsonPrimitive?.contentOrNull
                val xData = xRoot?.get("data")?.let { if (it is JsonObject) it else null }
                if (xCode != "1000" || xData == null) {
                    val xErr = xRoot?.get("error")?.let { if (it is JsonObject) it else null }
                    error("xchanger session code=$xCode err=${xErr?.get("code")?.jsonPrimitive?.contentOrNull} ${xErr?.get("message")?.jsonPrimitive?.contentOrNull ?: ""}")
                }
                val xClientId = xData["clientId"]?.jsonPrimitive?.contentOrNull
                val xToken = xData["accessToken"]?.jsonPrimitive?.contentOrNull
                sessionClient = xClientId.orEmpty()
                sessionToken = xToken.orEmpty()

            }.onFailure { Logx.w("login", "step 4b xchanger session FAILED: ${it.message}") }

            // 4c. Register THIS device as the account's active push endpoint (zom-message-core).
            //     Stock does this on login; it is what claims the single-device session — logging
            //     the app on any OTHER device out. We believe "active device" is also what the
            //     car routes its DK to, so without this openzeekr never displaces the old device.
            //     Best-effort. deviceToken is a stable dummy (we don't receive FCM pushes); the
            //     backend registers it as this account's SNS endpoint regardless.
            catchingFailure {
                val deviceToken = "OZ" + cfg.deviceIdentifier.replace("-", "").take(140)
                val eqBody = buildJsonObject {
                    put("appId", "10008"); put("deviceToken", deviceToken)
                    put("platformType", 1); put("receive", accountUuid ?: ""); put("region", cfg.snsRegion)
                }
                Logx.d("login", "step 4c equipment/relation register (push device, claims session) …")
                val eqRoot = execRoot(ucClient, Request.Builder()
                    .url("${cfg.messageCoreUrl}/open-api/v1/mcs/notice/receiver/equipment/relation/sycn")
                    .header("app-authorization", "1009")
                    .header("client-id", ZeekrConst.XCHANGER_CLIENT_ID)
                    .header("msgClientId", "1009")
                    .header("msgAppId", "10008")
                    .header("Brand", "ZEEKR")
                    .post(eqBody.toString().toRequestBody(jsonMedia))
                    .build())


            }.onFailure { Logx.w("login", "step 4c equipment register FAILED: ${it.message}") }

            // 5. bearer login (TSP) -> accessToken
            Logx.d("login", "step 5/6 bearer_login (TSP) …")
            // The device-session fields MUST be in the stock format "brand-model-sdkInt-release"
            // (e.g. "google-Pixel 7-36-16"). The backend registers/evicts device sessions by
            // loginDeviceId; a non-standard value is not treated as a real device (so it neither
            // claims the active-device slot nor logs other devices out). We present as the same
            // Pixel 7 identity we already spoof to xchanger, so the whole login is one device.
            val loginDeviceId = "${ZeekrConst.XCHANGER_DEVICE_MANUFACTURE}-${ZeekrConst.XCHANGER_DEVICE_MODEL}-${ZeekrConst.XCHANGER_SDK_INT}-${ZeekrConst.XCHANGER_AGENT_VERSION}"
            val bearerData = tspPost("$tsp${ZeekrConst.BEARERLOGIN_URL}", buildJsonObject {
                    put("identifier", tspCode); put("identityType", 10)
                    put("loginDeviceId", loginDeviceId)
                    put("loginDeviceJgId", ""); put("loginDeviceType", 1)
                    put("loginPhoneBrand", ZeekrConst.XCHANGER_DEVICE_MANUFACTURE)
                    put("loginPhoneModel", ZeekrConst.XCHANGER_DEVICE_MODEL)
                    put("loginSystem", "Android")
                })
            val bearer = bearerData?.get("accessToken")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotBlank() } ?: error("Sign-in did not return a vehicle session")
            val id = jwtClaim(bearer, "userId") ?: userId
            require(!id.isNullOrBlank()) { "Account ID unavailable" }
            // Commit all tokens together, only to the account that began sign-in.
            store.updateChecked { current ->
                check(current.email == starting.email && current.accountUuid == cfg.accountUuid &&
                    current.baseUrl == cfg.baseUrl && current.azureHost == cfg.azureHost &&
                    current.xchangerHost == cfg.xchangerHost && current.accessToken == cfg.accessToken &&
                    current.userId == cfg.userId && current.appInstanceId == cfg.appInstanceId) {
                    "Account changed during sign-in"
                }
                check(current.userId.isBlank() || current.userId == id) { "Sign out before changing accounts" }
                current.copy(email = cfg.email, password = "", accessToken = bearer, userId = id, azureToken = tokenValue,
                    accountUuid = accountUuid?.takeIf { it.isNotBlank() } ?: cfg.accountUuid, countryCode = country,
                    xchangerClientId = sessionClient, xchangerToken = sessionToken)
            }.getOrThrow()

            // 6. vehicle list -> ALL cars (multi-car switcher) + set the active VIN
            Logx.d("login", "step 6/6 vehicle-list …")
            catchingFailure {
                val account = store.current()
                val vehData = requireNotNull(tspGetArray("$tsp${ZeekrConst.VEHLIST_URL}")) { "Vehicle list unavailable" }
                val all = com.openzeekr.app.net.model.VehicleGarage.confirmedList(kotlinx.serialization.json.JsonArray(vehData))
                val refs = all.map { v ->
                    com.openzeekr.app.config.VehicleRef(requireNotNull(v.vin), v.nickName.orEmpty(), v.isOwner)
                }
                store.reconcileGarage(refs, account)
                Logx.d("login", "step 6/6 vehicle-list OK, ${refs.size} car(s) on account")
            }.onFailure { Logx.w("login", "step 6/6 vehicle-list failed: ${it.message}") }

            // 7. app online heartbeat — marks THIS device (app-instance UUID) as the account's
            //    ONLINE device in ms-app-online-manager. Stock heartbeats this continuously; being
            //    the online device is very likely what makes the vehicle route/accept its DK to us.
            catchingFailure { heartbeat() }.onFailure { Logx.w("login", "step 7 app/hb failed: ${it.message}") }

            Logx.d("login", "=== login SUCCESS ===")
            Unit
        }.onFailure { Logx.e("login", "=== login FAILED ===", it) }
    }

    // ---- helpers ----

    /**
     * Mark this device as the account's ONLINE device (ms-app-online-manager/app/hb). Uses the
     * app-instance UUID (same as X-DEVICE-ID). Stock sends this continuously; being "online" is
     * likely what makes the vehicle route/accept its DK to us. Safe to call repeatedly.
     */
    suspend fun heartbeat(): Long? = heartbeatMutex.withLock {
        val config = store.current()
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastConfig.get() === config && now - lastHeartbeat in 0L..2_000L) return@withLock lastReport
        val report = requestHeartbeat()
        if (store.current() === config) {
            lastConfig = java.lang.ref.WeakReference(config)
            lastHeartbeat = android.os.SystemClock.elapsedRealtime()
            lastReport = report
        }
        report
    }

    private suspend fun requestHeartbeat(): Long? = withContext(Dispatchers.IO) {
        val cfg = store.current()
        val tsp = cfg.baseUrl.trimEnd('/') + "/"
        val body = buildJsonObject {
            put("deviceId", cfg.appInstanceId); put("deviceType", 1)
            put("hbType", 3); put("ts", System.currentTimeMillis())
        }
        val data = tspPost("${tsp}ms-app-online-manager/api/v1.0/app/hb", body)
        Logx.d("login", "app/hb online OK")
        // Optional timestamps from the official HeartbeatResultBean. They describe a report,
        // independently of the server time or the timestamp on our heartbeat request.
        val plausible = 1_000_000_000_000L..(System.currentTimeMillis() + 60_000L)
        listOf("rvsVehicleStatusTs", "vehicleStatusTs").firstNotNullOfOrNull { field ->
            (data?.get(field) as? JsonPrimitive)?.contentOrNull?.toLongOrNull()?.takeIf { it in plausible }
        }
    }

    /** Extract a string claim from a JWT bearer token ("Bearer <header>.<payload>.<sig>"). */
    private fun jwtClaim(token: String, claim: String): String? = catchingFailure {
        val jwt = token.removePrefix("Bearer ").trim()
        val payload = jwt.split(".").getOrNull(1) ?: return null
        val decoded = String(Base64.decode(payload, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING), Charsets.UTF_8)
        json.parseToJsonElement(decoded).jsonObject[claim]?.jsonPrimitive?.contentOrNull
    }.getOrNull()

    private fun encryptPassword(password: String, pubKeyB64: String): String {
        // Never fall back to sending the password in plaintext.
        require(pubKeyB64.isNotBlank()) { "password_public_key not set" }
        val key = try {
            KeyFactory.getInstance("RSA")
                .generatePublic(X509EncodedKeySpec(Base64.decode(pubKeyB64, Base64.DEFAULT)))
        } catch (e: Exception) {
            throw IllegalArgumentException("password_public_key is not a valid RSA public key", e)
        }
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding").apply { init(Cipher.ENCRYPT_MODE, key) }
        return Base64.encodeToString(cipher.doFinal(password.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    /**
     * Replicates `com/baselinelibrary/sign/SignUtil.sign` (the HF/xchanger `SignInterceptor`).
     * HMAC-SHA1, keyed by getSignSecret() == appSecret == NativeSecretLib.getTSPSecretValue
     * ("EU","ONLINE") == our prod_secret (TSP + HF stacks share this one SignInterceptor).
     * stringToSign = getHeaders + "\n" + getParam + "\n" + getMD5(body) + timestamp + "\n"
     *                + method + "\n" + getUrl   ; result = Base64(HMAC).trim().
     * getMD5 uses android Base64.DEFAULT (keeps a trailing '\n') — matched exactly here.
     * We send only X-api-* headers (no Accept), so getHeaders is just those two lines.
     */
    private fun hfSign(
        signSecret: String, url: String, method: String, body: String,
        nonce: String, sigVersion: String, timestamp: String, accept: String,
    ): String {
        // getHeaders: FIRST the "Accept" header's trimmed VALUE + '\n' (if present), THEN every
        // request header whose name startsWith "X-api", TreeMap-sorted by name, emitted as
        // name.lowercase() + ':' + value.trim() + '\n' (nonce sorts before version).
        val headerLines = sortedMapOf(
            "X-api-signature-nonce" to nonce,
            "X-api-signature-version" to sigVersion,
        )
        val headersPart = buildString {
            if (accept.isNotEmpty()) { append(accept.trim()); append('\n') }
            for ((k, v) in headerLines) { append(k.lowercase()); append(':'); append(v.trim()); append('\n') }
        }
        // getParam: query params sorted "k=v&k2=v2" (leading '&' dropped), value replacements.
        val query = url.substringAfter('?', "")
        val params = sortedMapOf<String, String>()
        if (query.isNotEmpty()) for (pair in query.split("&")) {
            val i = pair.indexOf('='); if (i >= 0) params[pair.substring(0, i)] = pair.substring(i + 1)
        }
        val paramsPart = params.entries.joinToString("&") { (k, v) ->
            val ev = v.replace("+", "%20").replace("*", "%2A").replace("%7E", "~").replace(",", "%2C")
            "$k=$ev"
        }
        // getMD5(body): android Base64.DEFAULT of MD5(utf-8) — DEFAULT appends a trailing '\n'.
        val md5 = java.security.MessageDigest.getInstance("MD5").digest(body.toByteArray(Charsets.UTF_8))
        val md5Part = Base64.encodeToString(md5, Base64.DEFAULT)
        // getUrl: path only (strip scheme+host, up to '?').
        val afterScheme = url.substringAfter("://")
        val slash = afterScheme.indexOf('/')
        val path = if (slash < 0) "" else afterScheme.substring(slash).substringBefore('?')

        val stringToSign = headersPart + "\n" + paramsPart + "\n" + md5Part + timestamp + "\n" + method + "\n" + path
        val mac = javax.crypto.Mac.getInstance("HmacSHA1")
        mac.init(javax.crypto.spec.SecretKeySpec(signSecret.toByteArray(Charsets.UTF_8), "HmacSHA1"))
        return Base64.encodeToString(mac.doFinal(stringToSign.toByteArray(Charsets.UTF_8)), Base64.DEFAULT).trim()
    }

    private fun ucPost(url: String, body: JsonObject?): JsonObject? =
        exec(ucClient, Request.Builder().url(url).post((body?.toString() ?: "{}").toRequestBody(jsonMedia)).build())
    private fun ucGet(url: String): JsonObject? =
        exec(ucClient, Request.Builder().url(url).get().build())
    private fun tspPost(url: String, body: JsonObject): JsonObject? =
        exec(tspClient, Request.Builder().url(url).post(body.toString().toRequestBody(jsonMedia)).build())
    private fun tspGetArray(url: String): List<JsonElement>? {
        val root = execRoot(tspClient, Request.Builder().url(url).get().build()) ?: return null
        requireSuccess(root, url)
        return root["data"]?.jsonArray
    }

    /** Execute, require success, return the `data` object. */
    private fun exec(client: OkHttpClient, req: Request): JsonObject? {
        val root = execRoot(client, req) ?: error("empty response: ${req.url}")
        requireSuccess(root, req.url.toString())
        return root["data"]?.let { if (it is JsonObject) it else null }
    }

    private fun execRoot(client: OkHttpClient, req: Request): JsonObject? {
        val ep = req.url.encodedPath.substringAfterLast('/')
        client.newCall(req).execute().use { resp ->
            // We set Accept-Encoding: gzip manually (to match stock), which DISABLES OkHttp's transparent
            // gzip decompression - so a gzip response comes back as raw gzip bytes. The SEA gateway
            // (Server: CW / WAF) gzips every response; EU's (APISIX) does not. Gunzip it ourselves when
            // Content-Encoding says gzip, else the body is plain. Without this, JSON parse throws on SEA.
            val stream = resp.body?.byteStream() ?: error("HTTP ${resp.code} empty body")
            val gzip = resp.header("Content-Encoding")?.contains("gzip", ignoreCase = true) == true
            val decoded = if (gzip) java.util.zip.GZIPInputStream(stream) else stream
            val bytes = decoded.source().buffer().use { body ->
                require(!body.request(MAX_RESPONSE_BYTES.toLong() + 1)) { "Account response is too large" }
                body.readByteArray()
            }
            val text = String(bytes, Charsets.UTF_8)
            // Scrub secret values (tokens, signatures, openId, vin, …) out of the raw response body
            // before it reaches the on-device log - same redaction policy as the OkHttp logger.
            Logx.d("http", "<- $ep HTTP ${resp.code} (${text.length}B)")
            if (text.isBlank()) error("HTTP ${resp.code} empty body: ${req.url}")
            val root = try { json.parseToJsonElement(text).jsonObject } catch (bad: IllegalArgumentException) {
                error("HTTP ${resp.code} at $ep (unreadable response)")
            }
            if ((resp.code == 401 || root["success"]?.jsonPrimitive?.contentOrNull == "false") && client === tspClient) {
                reportExpiredSession(store, resp.request.header("authorization"), root["code"]?.jsonPrimitive?.contentOrNull)
            }
            if (!resp.isSuccessful) {
                requireSuccess(root, req.url.toString())
                error("HTTP ${resp.code} at $ep")
            }
            return root
        }
    }

    private fun requireSuccess(root: JsonObject, url: String) {
        val success = root["success"]?.jsonPrimitive?.let { catchingFailure { it.contentOrNull == "true" }.getOrDefault(false) }
            ?: false
        val code = root["code"]?.jsonPrimitive?.contentOrNull
        if (!success && code != "000000") {
            val msg = root["msg"]?.jsonPrimitive?.contentOrNull ?: root["message"]?.jsonPrimitive?.contentOrNull
            val ep = url.substringAfterLast('/').substringBefore('?')
            val hint = friendlyLoginError(ep, code, msg)
            // Keep the raw ($code $msg) suffix - it is what we read back from a decrypted issue log.
            error("${hint ?: "request failed"} ($code ${msg ?: ""}) @ $ep")
        }
    }

    /**
     * Human-readable hint for a known user-center business code, so a failed login shows something
     * actionable instead of a bare "request failed (9007)". The server often returns `msg:null`, so
     * we map the numeric code ourselves. Returns null for codes we don't have a specific message for
     * (the caller then falls back to the generic wording, still with the raw code appended).
     */
    private fun friendlyLoginError(endpoint: String, code: String?, msg: String?): String? {
        if (!msg.isNullOrBlank()) return null   // server gave its own message - prefer it.
        return when (code) {
            // checkUserV2 (step 1) verifies the account exists in the selected region's user-center.
            // 9007 = no such registered user in this tenant: almost always a mistyped email, or an
            // account registered in a DIFFERENT region than the one selected in Settings.
            "9007" -> "Account not found in this region - check the email spelling and that the correct region is selected in Settings"
            // password step rejections
            "9300", "9301" -> "Login rejected - check your password (and, on SEA, that no email verification code is required)"
            else -> null
        }
    }

    companion object {
        // Repository calls create short-lived AccountLogin instances. Reuse successful heartbeats
        // only for the identical immutable configuration, without retaining any credentials.
        private val loginMutex = kotlinx.coroutines.sync.Mutex()
        private val heartbeatMutex = kotlinx.coroutines.sync.Mutex()
        private var lastConfig = java.lang.ref.WeakReference<com.openzeekr.app.config.SecretsConfig>(null)
        private var lastHeartbeat = 0L
        private var lastReport: Long? = null

        private const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024
        private val sharedTransport = OkHttpClient.Builder().followRedirects(false)
            .callTimeout(45, java.util.concurrent.TimeUnit.SECONDS).build()
        private val xchangerClient = sharedTransport.newBuilder().addInterceptor { chain ->
            if (Logx.isHttpEnabled) {
                HttpLog.interceptor().apply { level = okhttp3.logging.HttpLoggingInterceptor.Level.BASIC }.intercept(chain)
            } else chain.proceed(chain.request())
        }.build()

        /**
         * Does this failure look like a TSP AUTH rejection (an expired/mismatched token), as opposed to a
         * plain network/offline error? We key off the strings [requireSuccess]/[execRoot] bake into the
         * thrown message: the business code 079020, an HTTP 401, or the "Invalid token" text. Used by the
         * heartbeat loop to back off + raise the region-mismatch banner only for real auth failures (an
         * offline phone must NOT trigger the banner). See [AuthAlertState].
         */
        fun isAuthRejection(t: Throwable?): Boolean {
            val m = t?.message ?: return false
            return m.contains("079020") || m.contains("HTTP 401") || m.contains("Invalid token", ignoreCase = true)
        }

        /** The rejection code to show in the banner hint ("079020" preferred, else "401"), or null. */
        fun authRejectionCode(t: Throwable?): String? {
            val m = t?.message ?: return null
            return when {
                m.contains("079020") -> "079020"
                m.contains("HTTP 401") -> "401"
                else -> null
            }
        }
    }
}

/** One matching identifier is sufficient when the service omits the other.
 * Never accept contradictory or entirely absent identity for a retained account. */
internal fun requireSameAccount(cfg: com.openzeekr.app.config.SecretsConfig, id: String?, uuid: String?) {
    if (cfg.userId.isBlank() && cfg.accountUuid.isBlank()) return
    val hasId = cfg.userId.isNotBlank() && !id.isNullOrBlank()
    val hasUuid = cfg.accountUuid.isNotBlank() && !uuid.isNullOrBlank()
    check((hasId || hasUuid) && (!hasId || cfg.userId == id) && (!hasUuid || cfg.accountUuid == uuid)) {
        "Sign out before changing accounts"
    }
}
