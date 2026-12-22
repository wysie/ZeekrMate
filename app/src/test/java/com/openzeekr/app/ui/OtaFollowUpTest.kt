package com.openzeekr.app.ui

import com.openzeekr.app.net.model.OtaStatus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OtaFollowUpTest {
    private val original = OtaStatus("2.3.1", "2.3.2", emptyList(), "INSTALLATION_CONSENT_SCHEDULED",
        availableAssignmentId = 101, installationOrderId = "order", scheduledTime = "2030-01-01 15:00:00")

    @Test fun reschedulingWaitsForTheNewTime() {
        val time = "2030-01-02 10:00:00"
        val follow = OtaFollowUp(original, OtaFollowUp.Action.SCHEDULE, time)
        assertFalse(follow.finished(original))
        assertTrue(follow.finished(original.copy(scheduledTime = time)))
        assertTrue(follow.finished(original.copy(newStatus = "INSTALLATION_STARTED")))
    }

    @Test fun installAndCancellationStopMonitoringAReplacedAssignment() {
        for (action in listOf(OtaFollowUp.Action.INSTALL, OtaFollowUp.Action.CANCEL)) {
            val follow = OtaFollowUp(original, action)
            assertFalse(follow.finished(original))
            assertTrue(follow.finished(original.copy(availableAssignmentId = 102)))
            assertTrue(follow.finished(original.copy(newStatus = "INSTALLATION_COMPLETED")))
        }
    }

    @Test fun phaseChangesCannotRestartThePollBudget() {
        val follow = OtaFollowUp(original, OtaFollowUp.Action.INSTALL)
        repeat(20) {
            follow.finished(original.copy(newStatus = if (it % 2 == 0) "READY" else "INSTALLATION_PENDING"))
            org.junit.Assert.assertTrue(follow.takePoll())
        }
        org.junit.Assert.assertFalse(follow.takePoll())
    }
}
