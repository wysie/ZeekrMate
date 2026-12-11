package com.openzeekr.app.net.model

import com.openzeekr.app.remote.Command
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VehicleMessageTextTest {
    private fun message(title: String = "Operation log", body: String = "The switch is on.") =
        InboxMessage("id", title, body, "LOG", null, null, 123L, false)

    @Test fun unnamedSwitchDoesNotBorrowAControlFromTheVehicleCategory() {
        val display = message().copy(categoryHints = listOf("VEHICLE")).forDisplay()
        assertEquals("A vehicle setting is on", display.title)
        assertNull(display.body)
    }

    @Test fun unnamedModeSwitchesStayInMessagesButNamedResultsAndWarningsCanNotify() {
        for (direction in listOf("on", "off")) {
            val display = message(body = "The switch is $direction.").copy(
                switchEvent = switchEvent(mapOf("titleCode" to "RSM_1_1")),
            ).forDisplay()
            assertEquals("A vehicle setting is $direction", display.title)
            assertEquals(true, display.isUnnamedSwitchNotice())
        }
        assertEquals(false, message(title = "Sentry mode").forDisplay().isUnnamedSwitchNotice())
        assertEquals(false, message(body = "The switch is on, but operation failed.").forDisplay().isUnnamedSwitchNotice())
    }

    @Test fun namedSwitchInTextAndNamedSwitchInPushMetadataGiveTheSameResult() {
        val expected = message().copy(title = "Sentry is off", body = null)
        assertEquals(expected, message(body = "Sentry Mode: The switch is OFF.").forDisplay())
        assertEquals("Sentry is off", message(title = "Sentry Mode", body = "Switch is off").forDisplay().title)
        val hints = switchEvent(mapOf("data" to """{"controlName":"Sentry Mode"}"""))
        assertEquals(expected.copy(switchEvent = hints), message(body = "Switch is off").copy(switchEvent = hints).forDisplay())
    }

    @Test fun pagedAndHomeInboxAndDeepLinkIdentifyTheSameFeature() {
        val row = Json.parseToJsonElement("""{"id":"1","title":"Operation log","detail":"The switch is on.","data":{"functionName":"Seat ventilation"}}""")
        val paged = Inbox.parse(Json.parseToJsonElement("[$row]")).single()
        val home = Inbox.parseHome(row).single()
        assertEquals("Seat ventilation is on", paged.forDisplay().title)
        assertEquals(paged.forDisplay(), home.forDisplay())
        val linked = message().copy(redirectUrl = "zeekr-overseas://message?data=%7B%22controlName%22%3A%22Seat+ventilation%22%7D")
        assertEquals("Seat ventilation is on", linked.forDisplay().title)
        assertEquals(linked.redirectUrl, linked.forDisplay().redirectUrl)
    }

    @Test fun sentryUsesTheModeOnTheEvent() {
        fun withMode(mode: Int): String? {
            val hints = switchEvent(mapOf("data" to """
                {"serviceId":"RSM","setting":{"serviceParameters":[{"key":"rsm","value":"$mode"}]}}
            """.trimIndent()))
            return message().copy(switchEvent = hints).forDisplay().title
        }
        assertEquals("Sentry is on", withMode(6))
        assertEquals("A vehicle setting is on", withMode(123456))
    }

    @Test fun ambiguousMetadataAndUnrelatedUrlPathsCannotIdentifyASwitch() {
        for (url in listOf(
            "zeekr-overseas://sentry?serviceId=ZAF",
            "zeekr-overseas://sentry?serviceId=RSM",
            "zeekr-overseas://sentry?data=%invalid",
            "zeekr-overseas://message?controlName=Fridge&data=%7B%22controlName%22%3A%22Sentry%22%7D",
        )) {
            assertEquals("A vehicle setting is on", message().copy(redirectUrl = url).forDisplay().title)
        }
    }

    @Test fun stockFeatureAndCodesWorkFromPushAndInbox() {
        val payload = """{"feature":{"controlName":"Comfort mode"},"titleCode":"RSM_1_1"}"""
        val deepLink = "zeekr-overseas://deliverRemoteControlPush?data=" + java.net.URLEncoder.encode(payload, "UTF-8")
        assertEquals("Comfort mode is on", message().copy(redirectUrl = deepLink).forDisplay().title)
        val row = Json.parseToJsonElement("""[{"id":"1","detail":"The switch is off.","data":{"descriptionCode":"RCE_2_1_0_3"}}]""")
        assertEquals("Seat ventilation is off", Inbox.parse(row).single().forDisplay().title)
        val feature = switchEvent(mapOf("feature" to """{"rsm":"6"}""", "titleCode" to "RSM_1_1"))
        assertEquals("Sentry is on", message().copy(switchEvent = feature).forDisplay().title)
        val mixed = switchEvent(mapOf("serviceId" to "ZAF", "feature" to """{"AC":true,"SH.11":true}"""))
        assertEquals("A vehicle setting is on", message().copy(switchEvent = mixed).forDisplay().title)
    }

    @Test fun exactReceiptsDisambiguateSharedCodesOnlyForTheirVehicleAccountAndLifetime() {
        var clock = 10L
        val receipts = SwitchReceipts { clock }
        receipts.record("account", "car", "first", "Sentry")
        receipts.record("account", "car", "second", "Comfort mode")
        fun display(vararg fields: Pair<String, String>, account: String = "account"): String? {
            val event = switchEvent(mapOf("titleCode" to "RSM_1_1", *fields))
            return message().copy(switchEvent = event).forDisplay { receipts.lookup(account, it) }.title
        }
        val vin = "vin" to "car"
        val first = "operationId" to "first"
        assertEquals("Sentry is on", display(vin, first))
        assertEquals("Comfort mode is on", display(vin, "operationId" to "second"))
        assertEquals("A vehicle setting is on", display(vin, "messageId" to "first"))
        assertEquals("A vehicle setting is on", display(vin, first, account = "other"))
        assertEquals("A vehicle setting is on", display("vin" to "other", first))
        assertEquals("A vehicle setting is on", display(first))
        assertEquals("A vehicle setting is on", display(vin, first, "controlName" to "Fridge"))
        assertEquals("A vehicle setting is on", display(vin, first, "feature" to """{"rsm":"45"}"""))
        receipts.record("account", "car", "first", "Defrost")
        assertEquals("A vehicle setting is on", display(vin, first))
        clock += 16 * 60_000
        assertEquals("A vehicle setting is on", display(vin, "operationId" to "second"))
    }

    @Test fun aLockCannotExplainAnAnonymousSwitchEvenIfItJustHappened() {
        val receipts = SwitchReceipts { 100L }
        receipts.record("owner", "car", "lock-id", Command.LOCK.switchName(emptyList()))
        val event = switchEvent(mapOf("vin" to "car", "operationId" to "lock-id", "titleCode" to "RSM_1_1"))
        assertEquals("A vehicle setting is on", message().copy(switchEvent = event)
            .forDisplay { receipts.lookup("owner", it) }.title)
        assertEquals("Sentry", Command.SENTINEL_ON.switchName(emptyList()))
        assertEquals("Fridge", Command.FRIDGE_ADVANCED_ON.switchName(emptyList()))
        assertNull(Command.CLIMATE_ZAF.switchName(listOf(ServiceParameter("AC","true"), ServiceParameter("DF","true"))))
    }

    @Test fun failureKeepsTheReasonAndDoesNotBecomeASuccess() {
        val detail = "Remote activation of Sentry Mode failed, please turn off the Privacy Mode or other scenario modes and try again."
        val display = message(body = detail).forDisplay()
        assertEquals("Sentry couldn’t turn on", display.title)
        assertEquals("Turn off Privacy mode or any other active scenario mode, then try again.", display.body)
        val warning = message(body = "The switch is on, but the car could not start cooling.")
        assertEquals(warning.body!!.removeSuffix("."), warning.forDisplay().title)
    }

    @Test fun descriptiveAlertsAndNonEnglishMessagesArePreserved() {
        val alert = message("Abnormal parking alert", "Check the doors and windows.")
        assertEquals(alert, alert.forDisplay())
        val otherLanguage = message("Journal", "Le véhicule est verrouillé.")
        assertEquals(otherLanguage, otherLanguage.forDisplay())
        val brief = message(body = "Charging finished.")
        assertEquals("Charging finished", brief.forDisplay().title)
        assertNull(brief.forDisplay().body)
    }
}
