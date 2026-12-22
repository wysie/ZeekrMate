package com.openzeekr.app.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.platform.app.InstrumentationRegistry
import com.openzeekr.app.R
import com.openzeekr.app.net.model.OtaStatus
import com.openzeekr.app.ui.theme.OpenZeekrTheme
import com.openzeekr.app.ui.theme.ThemeKeys
import org.junit.Rule
import org.junit.Test

class OtaScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun installedVersionKeepsNotesAndOnlyANewAssignmentShowsAnOffer() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val status = mutableStateOf(OtaStatus(
            currentVersion = "2.3.1", targetVersion = "2.3.1", releaseNotes = listOf("Drive improvements"),
            newStatus = "INSTALLATION-COMPLETED", availableAssignmentId = 123, hasNewAssignment = true,
        ))
        compose.setContent {
            OpenZeekrTheme(ThemeKeys.DARK) {
                StudioOta(
                    StudioOtaState(status.value, phase = "", checkedAt = "18:39", error = null,
                        checking = false, downloading = false, installing = false, cancelling = false,
                        disclaimerAccepted = false, devMode = true),
                    StudioOtaActions({}, {}, {}, {}, {}, {}),
                )
            }
        }
        fun label(id: Int) = compose.onNodeWithText(context.getString(id))
        label(R.string.ota_phase_installed).assertIsDisplayed()
        compose.onNodeWithText("2.3.1").assertIsDisplayed()
        compose.onNodeWithText("Drive improvements").assertExists()
        label(R.string.ota_update_available).assertDoesNotExist()
        label(R.string.ota_installed_check).assertDoesNotExist()
        label(R.string.ota_start_download).assertDoesNotExist()
        label(R.string.ota_cancel_update_dev).assertDoesNotExist()

        compose.runOnIdle { status.value = status.value.copy(targetVersion = "2.3.2", newStatus = "NEW") }
        label(R.string.ota_phase_installed).assertDoesNotExist()
        compose.onNodeWithText("2.3.2").assertIsDisplayed()
        label(R.string.ota_start_download).assertExists()
    }

    @Test fun updatingOrLeavingOfferDismissesNativePickers() {
        val offer = mutableStateOf<OtaStatus?>(OtaStatus(currentVersion = "1", targetVersion = "2", releaseNotes = emptyList(),
            availableAssignmentId = 1))
        lateinit var picker: InstallPicker
        compose.setContent { offer.value?.let { picker = rememberInstallPicker(it) } }
        lateinit var date: android.app.DatePickerDialog
        lateinit var time: android.app.TimePickerDialog
        compose.runOnIdle {
            date = android.app.DatePickerDialog(picker.activity()!!)
            picker.show(date)
            check(date.isShowing)
            offer.value = offer.value?.copy(availableAssignmentId = 2)
        }
        compose.runOnIdle {
            check(!date.isShowing)
            time = android.app.TimePickerDialog(picker.activity()!!, null, 9, 30, true)
            picker.show(time)
            check(time.isShowing)
            offer.value = null
        }
        compose.runOnIdle { check(!time.isShowing) }
    }
}
