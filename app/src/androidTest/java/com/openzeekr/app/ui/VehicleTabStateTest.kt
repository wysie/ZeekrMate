package com.openzeekr.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test

class VehicleTabStateTest {
    @get:Rule val compose = createComposeRule()

    @Test fun switchingTabsRestoresStateOnlyForTheSameAccountAndVehicle() {
        val tab = mutableStateOf("Vehicle")
        val vin = mutableStateOf("car-a")
        val account = mutableStateOf("account-a")
        compose.setContent {
            VehicleTabContent(account.value, vin.value, tab.value) {
                val position = rememberSaveable { mutableIntStateOf(0) }
                Text("${tab.value} ${position.intValue}", Modifier.clickable { position.intValue++ })
            }
        }
        compose.onNodeWithText("Vehicle 0").performClick()
        compose.runOnIdle { tab.value = "Settings" }
        compose.onNodeWithText("Settings 0").assertExists()
        compose.runOnIdle { tab.value = "Vehicle" }
        compose.onNodeWithText("Vehicle 1").assertExists()
        compose.runOnIdle { vin.value = "car-b" }
        compose.onNodeWithText("Vehicle 0").performClick()
        compose.runOnIdle { account.value = "account-b" }
        compose.onNodeWithText("Vehicle 0").assertExists()
    }
}
