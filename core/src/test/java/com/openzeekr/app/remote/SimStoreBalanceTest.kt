package com.openzeekr.app.remote

import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SimStoreBalanceTest {
    @Test
    fun summaryUsesTheProvidersCombinedTotalsAndExpiry() {
        val data = Json.parseToJsonElement(
            """{"totalFlow":67584,"totalRemainFlow":"15974.4","expireTime":"2027-05-31 23:59:59"}""",
        ).jsonObject

        val balance = requireNotNull(data.simStoreAllowance())
        assertEquals(66.0, requireNotNull(balance.totalMb) / 1024.0, 0.001)
        assertEquals(15.6, requireNotNull(balance.remainingMb) / 1024.0, 0.001)
        assertEquals(LocalDate.of(2027, 5, 31), balance.expiresOn)
    }

    @Test
    fun displaysInUseBasicAndPaidPlansWithSeparateExpiries() {
        val plans = Json.parseToJsonElement(
            """[
                {"status":1,"packageName":"Basic","flowSize":6144,"remainFlow":4915,"expireTime":"2027-01-31"},
                {"status":"1","packageName":"Luxury Annual","flowSize":"61440","remainFlow":11162,"expireTime":"2027-05-31"},
                {"status":4,"packageName":"Expired","flowSize":1024},
                {"status":0,"packageName":"Pending","flowSize":1024}
            ]""",
        ).jsonArray.map { it.jsonObject }.activeSimPlans()

        assertEquals(listOf("Basic", "Luxury Annual"), plans.map { it.name })
        assertEquals(listOf(6144.0, 61440.0), plans.map { it.allowance.totalMb })
        assertEquals(listOf(LocalDate.of(2027, 1, 31), LocalDate.of(2027, 5, 31)), plans.map { it.allowance.expiresOn })
    }

    @Test
    fun handlesZeroUnlimitedAndMissingFiguresSeparately() {
        fun parse(json: String) = Json.parseToJsonElement(json).jsonObject.simStoreAllowance()
        assertEquals(0.0, parse("""{"totalRemainFlow":0}""")?.remainingMb)
        assertTrue(requireNotNull(parse("""{"hasUnlimitedData":true}""")).unlimited)
        assertNull(parse("""{"totalFlow":null,"totalRemainFlow":"unavailable"}"""))
    }

    @Test
    fun requiresAnAuthenticatedLinkForTheExactStoreOrigin() {
        val store = "https://rf-mall-h5.sf-universe.com/"
        val query = "?iccid=fixture-card&customId=fixture-provider&token=fixture-token&areaCode=SG&languageCode=en-US"
        val authenticated = SimStoreSession.fromJumpUrl(store + query)
        assertNotNull(authenticated)
        assertEquals("fixture-token", authenticated?.headers()?.get("token"))
        assertNull(SimStoreSession.fromJumpUrl(store + "?iccid=fixture-card&customId=fixture-provider"))
        assertNull(SimStoreSession.fromJumpUrl("http://rf-mall-h5.sf-universe.com/" + query))
        assertNull(SimStoreSession.fromJumpUrl("https://example.com/" + query))
        assertNull(SimStoreSession.fromJumpUrl("https://rf-mall-h5.sf-universe.com:8443/" + query))
    }
}
