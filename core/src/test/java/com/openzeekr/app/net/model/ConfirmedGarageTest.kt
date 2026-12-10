package com.openzeekr.app.net.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ConfirmedGarageTest {
    @Test fun explicitEmptyListsAreAuthoritative() {
        for (shape in listOf("[]", """{"list":[]}""", """{"records":[]}""", """{"vehicleList":[]}""")) {
            assertEquals(emptyList<VehicleInfo>(), VehicleGarage.confirmedList(Json.parseToJsonElement(shape)))
        }
    }

    @Test fun incompleteOrAmbiguousGarageCannotClearOrEvictCars() {
        for (shape in listOf("null", "{}", """{"unrelated":[]}""", """[{"vin":"CAR-A"},{}]""")) {
            assertThrows(Exception::class.java) { VehicleGarage.confirmedList(Json.parseToJsonElement(shape)) }
        }
    }

    @Test fun olderGarageShapesWithIdentifiedVehiclesStillLoad() {
        for (shape in listOf("""{"vin":"CAR-A"}""", """{"items":[{"vin":"CAR-A"}]}""")) {
            assertEquals("CAR-A", VehicleGarage.confirmedList(Json.parseToJsonElement(shape)).single().vin)
        }
    }
}
