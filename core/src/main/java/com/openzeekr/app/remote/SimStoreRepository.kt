package com.openzeekr.app.remote

import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import com.openzeekr.app.config.ConfigStore
import com.openzeekr.app.net.ApiClient
import com.openzeekr.app.net.VehicleRequest
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.http.GET
import retrofit2.http.HeaderMap
import retrofit2.http.Path
import retrofit2.http.Query

data class SimDataAllowance(
    val totalMb: Double?,
    val remainingMb: Double?,
    val expiresOn: LocalDate?,
    val unlimited: Boolean,
)

data class SimDataPlan(val name: String, val allowance: SimDataAllowance)

data class SimStoreBalance(val allowance: SimDataAllowance, val activePlans: List<SimDataPlan>?)

private const val SIM_STORE_HOST = "rf-mall-h5.sf-universe.com"

// The native client uses the provider session returned by Zeekr’s signed handoff.
// Credentials stay in memory and go only to the fixed HTTPS store origin.
internal class SimStoreSession private constructor(
    val cardId: String,
    val customerId: String,
    val token: String,
    val areaCode: String?,
    val languageCode: String?,
) {
    fun headers(sessionToken: String = token): Map<String, String> = mapOf("token" to sessionToken, "iccid" to cardId)

    companion object {
        fun fromJumpUrl(value: String): SimStoreSession? {
            val url = value.toHttpUrlOrNull() ?: return null
            if (!url.isHttps || url.host != SIM_STORE_HOST || url.port != 443 ||
                url.username.isNotEmpty() || url.password.isNotEmpty()) return null
            val cardId = url.queryParameter("iccid")?.safeHeaderValue() ?: return null
            val token = url.queryParameter("token")?.safeHeaderValue() ?: return null
            val customer = url.queryParameter("customId")?.takeIf { it.isNotBlank() } ?: return null
            return SimStoreSession(
                cardId, customer, token,
                url.queryParameter("areaCode")?.takeIf { it.isNotBlank() },
                url.queryParameter("languageCode")?.takeIf { it.isNotBlank() },
            )
        }
    }
}

private fun String.safeHeaderValue(): String? = takeIf { it.isNotBlank() && all { ch -> ch in '!'..'~' } }

private fun JsonObject.field(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.amount(key: String): Double? = field(key)?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }

private fun JsonObject.expiry(): LocalDate? = field("expireTime")?.take(10)?.let {
    runCatching { LocalDate.parse(it) }.getOrNull()
}

private fun JsonObject.isUnlimited(key: String): Boolean = field(key) in setOf("true", "1")

internal fun JsonObject.simStoreAllowance(): SimDataAllowance? {
    val balance = SimDataAllowance(amount("totalFlow"), amount("totalRemainFlow"), expiry(), isUnlimited("hasUnlimitedData"))
    return balance.takeIf { it.unlimited || it.totalMb != null || it.remainingMb != null }
}

internal fun List<JsonObject>.activeSimPlans(): List<SimDataPlan> = mapNotNull { plan ->
    if (plan.field("status") != "1") return@mapNotNull null
    val name = plan.field("packageName")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
    SimDataPlan(name, SimDataAllowance(plan.amount("flowSize"), plan.amount("remainFlow"), plan.expiry(), plan.isUnlimited("isUnlimitedData")))
}

@Serializable
internal data class SimStoreResponse<T>(val code: JsonPrimitive? = null, val data: T? = null) {
    val payload: T? get() = data.takeIf { code?.contentOrNull == "200" }
}

internal interface SimStoreApi {
    @GET("api/query/user_info/{card}")
    suspend fun balance(
        @Path("card") cardId: String,
        @Query("customId") customerId: String,
        @HeaderMap sessionHeaders: Map<String, String>,
    ): SimStoreResponse<JsonObject>

    @GET("api/query/query_ordered_list_package/{card}")
    suspend fun plans(
        @Path("card") cardId: String,
        @Query("customId") customerId: String,
        @Query("areaCode") areaCode: String,
        @Query("languageCode") languageCode: String,
        @HeaderMap sessionHeaders: Map<String, String>,
    ): SimStoreResponse<List<JsonObject>>
}

class SimStoreRepository(private val store: ConfigStore, private val client: ApiClient) {
    private val provider by lazy {
        val json = Json { ignoreUnknownKeys = true }
        Retrofit.Builder().baseUrl("https://$SIM_STORE_HOST/")
            .client(OkHttpClient.Builder()
                .followRedirects(false).followSslRedirects(false)
                .callTimeout(10, TimeUnit.SECONDS).build())
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build().create(SimStoreApi::class.java)
    }

    suspend fun balance(vin: String): CallResult<SimStoreBalance> {
        val config = store.current()
        if (vin.isBlank() || config.vin != vin || config.accessToken.isBlank()) {
            return CallResult.Err("Sign in and select your car to check the SIM Store balance.")
        }
        if (!config.overseasReady || config.azureToken.isBlank()) {
            return CallResult.Err("Zeekr’s SIM Store sign-in is unavailable in this session.")
        }
        fun stillSelected(): Boolean = store.current().let {
            it.vin == vin && it.userId == config.userId && it.regionCode == config.regionCode &&
                it.accessToken.isNotBlank() && it.azureToken.isNotBlank()
        }

        return try {
            val jumpEndpoint = (config.appServerUrl + "trafficMall/getJumpInfo").toHttpUrlOrNull()
                ?.takeIf { it.isHttps } ?: return CallResult.Err("The SIM Store service address is unavailable.")
            val jump = withTimeoutOrNull(8_000L) {
                client.api.simStoreJumpInfo(jumpEndpoint.toString(), vin, VehicleRequest(vin))
            } ?: return CallResult.Err("The Zeekr SIM Store took too long to sign in. Try again.")
            if (!stillSelected()) return CallResult.Err("Selected vehicle changed.")
            jump.requireVehicleAcceptance("Zeekr couldn’t open the SIM Store for this car.")
            val url = (jump.data as? JsonObject)?.field("jumpUrl").orEmpty()
            val session = SimStoreSession.fromJumpUrl(url)
                ?: return CallResult.Err("Zeekr did not return an authenticated session for a supported SIM Store.")
            val data = provider.balance(session.cardId, session.customerId, session.headers()).payload
                ?: return CallResult.Err("The SIM Store couldn’t read the combined balance. Try again.")
            val allowance = data.simStoreAllowance()
                ?: return CallResult.Err("The SIM Store didn’t report any balance figures.")
            if (!stillSelected()) return CallResult.Err("Selected vehicle changed.")
            val plans = withTimeoutOrNull(4_000L) { activePlans(session, data.field("token")) }
            if (stillSelected()) CallResult.Ok(SimStoreBalance(allowance, plans))
            else CallResult.Err("Selected vehicle changed.")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (http: HttpException) {
            CallResult.Err(if (http.code() == 401 || http.code() == 403) {
                "The SIM Store couldn’t authenticate this session. Try signing in again."
            } else "The SIM Store is temporarily unavailable. Try again.")
        } catch (_: Exception) {
            CallResult.Err("Couldn’t refresh the combined SIM Store balance. Try again.")
        }
    }

    private suspend fun activePlans(session: SimStoreSession, refreshedToken: String?): List<SimDataPlan>? {
        val areaCode = session.areaCode ?: return null
        val language = session.languageCode ?: return null
        return try {
            val token = refreshedToken?.safeHeaderValue() ?: session.token
            provider.plans(session.cardId, session.customerId, areaCode, language, session.headers(token))
                .payload?.activeSimPlans()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }
}
