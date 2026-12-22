package com.openzeekr.app.net.model

import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class OtaStatusTest {
    private fun parse(text: String) = Ota.parse(Json.parseToJsonElement(text))

    @Test fun completedAssignmentKeepsNotesWithoutOfferingTheSameUpdate() {
        val result = parse("""{
            "currentVehicleVersion":{"displayVersion":"2.3.1"},
            "targetVehicleVersion":{"displayVersion":"2.3.1","bssPackageReleaseNotes":[{"description":"Drive improvements"}]},
            "hasNewAssignment":true,
            "assignmentInfo":{"newStatus":"INSTALLATION-COMPLETED","availableAssignmentId":42}
        }""")
        assertTrue(result.installed)
        assertFalse(result.updateAvailable)
        assertFalse(result.canStartDownload)
        assertFalse(result.canCancel)
        assertEquals(listOf("Drive improvements"), result.releaseNotes)
    }

    @Test fun matchingVersionWithoutANewAssignmentIsNotAnOffer() {
        val same = parse("""{
            "currentVehicleVersion":{"displayVersion":"2.3.1"},
            "targetVehicleVersion":{"displayVersion":" 2.3.1 "}
        }""")
        assertFalse(same.updateAvailable)
        assertFalse(same.copy(hasNewAssignment = true).canStartDownload)
        assertFalse(parse("{}").updateAvailable)
    }

    @Test fun completionPushClearsAnExistingOfferBeforeTheVersionRefresh() {
        val offered = OtaStatus("2.3.1", "2.3.2", emptyList(), "NEW", hasNewAssignment = true)
        assertTrue(offered.updateAvailable)
        assertTrue(offered.canStartDownload)
        for (phase in listOf("INSTALLATION_COMPLETED", "INSTALLATION-FINISHED", "postinstallation-completed",
            "COMPLETED", "INSTALLED")) {
            val done = offered.copy(newStatus = phase)
            assertTrue(phase, done.installed)
            assertFalse(phase, done.updateAvailable)
            assertFalse(phase, done.canStartDownload)
        }
    }

    @Test fun newPackagesRemainVisibleEvenWithLimitedVersionInformation() {
        assertTrue(OtaStatus("2.3.1", "2.3.2", emptyList()).updateAvailable)
        val fresh = OtaStatus("2.3.1", null, emptyList(), "NEWBORN", hasNewAssignment = true)
        assertTrue(fresh.canStartDownload)
        assertTrue(fresh.copy(targetVersion = "2.3.1").canStartDownload)
    }

    @Test fun activeAndFailedPhasesReplaceTheOffer() {
        val offer = OtaStatus("2.3.1", "2.3.2", emptyList(), hasNewAssignment = true)
        for (phase in listOf("DOWNLOAD-PROGRESS", "READY", "DOWNLOAD_COMPLETED",
            "INSTALLATION_CONSENT_SCHEDULED", "INSTALLATION_STARTED", "UPGRADING", "INSTALLING",
            "INSTALLATION_FAILED", "FAILED", "ABORTED", "TIMEOUT")) {
            val result = offer.copy(newStatus = phase)
            assertTrue(phase, result.inProgress || result.failed)
            assertFalse(phase, result.updateAvailable)
            assertFalse(phase, result.canStartDownload)
        }
    }
}
