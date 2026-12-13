package com.openzeekr.app.push

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PushRegistrarTest {
    private val accepted = """{"code":200,"data":{"endpoint":"test"}}"""

    @Test fun requiresAcknowledgementAndAnEndpoint() {
        assertTrue(registrationAccepted(200, accepted))
        assertTrue(registrationAccepted(200, accepted.replace("200", "\"200\"")))
        assertFalse(registrationAccepted(403, accepted))
        assertFalse(registrationAccepted(200, accepted.replace("200", "403")))
        for (body in listOf("", "bad", "[]", "{}", """{"code":200}""",
            accepted.replace("test", " "), accepted.replace("\"test\"", "null"))) {
            assertFalse(registrationAccepted(200, body))
        }
    }
}
