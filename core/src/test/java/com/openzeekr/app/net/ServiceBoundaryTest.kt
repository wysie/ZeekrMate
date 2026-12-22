package com.openzeekr.app.net

import com.openzeekr.app.config.*
import com.openzeekr.app.util.Logx
import okhttp3.*
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito.*
import java.io.IOException

class ServiceBoundaryTest {
    @Test fun expiredSessionStillHasAnOwner() {
        val owner = SecretsConfig(userId = "a", accountUuid = "one")
        assertTrue(owner.canSignOut)
        assertTrue(owner.copy(userId = "").canSignOut)
        assertTrue(owner.copy(accountUuid = "").canSignOut)
        requireSameAccount(owner, "a", "one")
        requireSameAccount(owner, "a", null)
        assertThrows(IllegalStateException::class.java) { requireSameAccount(owner, "b", "one") }
        assertThrows(IllegalStateException::class.java) { requireSameAccount(owner, "a", "two") }
        assertThrows(IllegalStateException::class.java) { requireSameAccount(owner, null, null) }
        val empty = owner.signedOut()
        assertFalse(empty.canSignOut)
        requireSameAccount(empty, "b", "two")
    }

    @Test fun configuredOriginUsesTheSameRulesAsRequests() {
        val request = Request.Builder().url("https://unit.invalid/resource?size=4").build()
        for (origin in listOf("HTTPS://Unit.Invalid:443/", "https://UNIT.INVALID")) {
            assertTrue(validGateway(origin))
            request.requireGateway(origin)
        }
        for (origin in listOf("http://unit.invalid", "https://me@unit.invalid", "https://unit.invalid?a",
            "https://unit.invalid#b", "https://unit.invalid/path", "https://unit.invalid/..", "https://unit.invalid//")) {
            assertFalse(origin, validGateway(origin))
            assertThrows(IOException::class.java) { request.requireGateway(origin) }
        }
        assertThrows(IOException::class.java) { request.requireGateway("https://unit.invalid:444") }
        assertThrows(IOException::class.java) { request.requireGateway("https://other.invalid") }
    }

    @Test fun unconfiguredSecretFailsBeforeSending() {
        val store = mock(ConfigStore::class.java)
        doReturn(SecretsConfig(prodSecret = " ")).`when`(store).current()
        val chain = mock(Interceptor.Chain::class.java)
        doReturn(Request.Builder().url("https://unit.invalid").build()).`when`(chain).request()
        val failure = assertThrows(IOException::class.java) { SignInterceptor(store).intercept(chain) }
        assertEquals("Signing secret not configured", failure.message)
    }

    @Test fun overseasServiceNeverReceivesTheTspToken() {
        val store = mock(ConfigStore::class.java)
        val cfg = SecretsConfig(azureHost = "https://Unit.Invalid:443/", overseasSecretKey = "test-secret",
            overseasAccessKey = "test-key", accessToken = "private")
        val request = Request.Builder().url("https://unit.invalid/overseas-app/test")
            .header("Authorization", "private").build()
        val client = OkHttpClient.Builder().addInterceptor(OverseasAppAuthInterceptor(store))
            .addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(ResponseBody.create(null, "")).build()
            }.build()
        mockStatic(android.util.Base64::class.java).use { encoder ->
            encoder.`when`<String> { android.util.Base64.encodeToString(any(ByteArray::class.java), anyInt()) }
                .thenReturn("sample")
            for (token in listOf("", "azure")) {
                doReturn(cfg.copy(azureToken = token)).`when`(store).current()
                client.newCall(request).execute().use { response ->
                    assertEquals(token.ifEmpty { null }, response.request.header("Authorization"))
                }
            }
        }
    }

    @Test fun diagnosticsKeepResultCodesAndScrubCredentials() {
        val useful = "code=000000 codes=5 skip=true skipped=2 akimbo=1"
        assertEquals(useful, HttpLog.scrub(useful))
        assertEquals("ak=*** sk=***", HttpLog.scrub("ak=abc sk=xyz"))
        assertEquals("oauth code=***", HttpLog.scrub("oauth code=000000"))
        assertEquals("""{"code":"***","skip":true}""", HttpLog.scrub("""{"code":"secret","skip":true}"""))
        assertEquals("?code=***", HttpLog.scrub("?code=1234"))
    }

    @Test fun bluetoothOnlyLogExcludesCloudActivity() {
        val http = Logx.isHttpEnabled
        val ble = Logx.isBleEnabled
        try {
            Logx.setHttp(false)
            Logx.setBle(true)
            Logx.clear()
            for (tag in listOf("veh", "share", "sentry", "journey", "messages", "caps", "update", "config", "ccc", "app"))
                Logx.w(tag, "cloud-marker")
            Logx.d("prox", "bluetooth-marker")
            assertFalse(Logx.dump().contains("cloud-marker"))
            assertTrue(Logx.dump().contains("bluetooth-marker"))
        } finally {
            Logx.clear()
            Logx.setHttp(http)
            Logx.setBle(ble)
        }
    }
}
