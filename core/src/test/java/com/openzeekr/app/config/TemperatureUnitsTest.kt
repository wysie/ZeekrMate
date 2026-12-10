package com.openzeekr.app.config

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class TemperatureUnitsTest {
    @Test fun formatsClimateReadingsAndHalfDegreeTargetsInTheSelectedLocale() {
        assertEquals("72.5°F", Units.temp(22.5, "f", Locale.US))
        assertEquals("73.4°F", Units.temp(23.0, "f", Locale.US))
        assertEquals("22,5°C", Units.temp("22.5", "c", Locale.GERMANY))
        assertEquals("32°F", Units.temp("0", "f", Locale.US))
        for (missing in listOf(null, "", "--", "NaN", "Infinity")) {
            assertEquals(null, Units.temp(missing, "f", Locale.US))
        }
    }

    @Test fun refrigeratorReadingsAndLimitsRetainPrecisionInBothUnits() {
        val examples = listOf(-6.0 to 21.2, 15.0 to 59.0, 35.0 to 95.0, 50.0 to 122.0, 4.5 to 40.1)
        for ((celsius, fahrenheit) in examples) {
            assertEquals(celsius, Units.tempValue(celsius, "c"), 0.0001)
            assertEquals(fahrenheit, Units.tempValue(celsius, "f"), 0.0001)
        }
        assertEquals("°C", Units.tempSuffix("c"))
        assertEquals("°F", Units.tempSuffix("f"))
    }
}
