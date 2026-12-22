package com.openzeekr.app.net

import com.openzeekr.app.net.model.Inbox
import com.openzeekr.app.net.model.VehicleStatus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

class ReportFieldsTest {
    @Test fun timestampsIncludeBothDirectionsOfOffsetAndDefaultToUtc() {
        for (value in listOf("2026-12-22T08:00:00+08:00", "2026-12-21T19:00:00-05:00",
            "2026-12-22T00:00:00", "2026-12-22T00:00:00Z")) {
            val page = Json.parseToJsonElement("""[{"id":"sample","createTime":"$value"}]""")
            assertEquals(java.time.Instant.parse("2026-12-22T00:00:00Z").toEpochMilli(),
                Inbox.parse(page).single().timeMs)
        }
    }

    @Test fun invalidCoordinatesDoNotBecomeRealLocations() {
        val status = VehicleStatus.parse(Json.parseToJsonElement(
            """{"basicVehicleStatus":{"position":{"latitude":"NaN","longitude":"Infinity","direction":"NaN"}}}"""
        ).jsonObject)
        val position = requireNotNull(status.basicVehicleStatus?.position)
        assertNull(position.latitude)
        assertNull(position.longitude)
        assertNull(position.direction)
    }

    @Test fun regionalHeadersAndCredentialDestinations() {
        for (code in listOf("EU", "SEA", "LA", "ME")) {
            val region = Region.byCode(code)
            assertEquals(region.projectId, ZeekrConst.projectId(code))
            Request.Builder().url(region.tspBaseUrl + "/v1/example").build().requireGateway(region.tspBaseUrl)
        }
        for (url in listOf("http://example.org", "https://example.org.invalid", "https://example.org:8000",
            "https://test@example.org")) {
            assertThrows(java.io.IOException::class.java) {
                Request.Builder().url(url).build().requireGateway("https://example.org")
            }
        }
    }
}
