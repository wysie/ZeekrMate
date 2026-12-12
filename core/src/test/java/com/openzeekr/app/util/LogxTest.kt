package com.openzeekr.app.util

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class LogxTest {
    @After fun reset() { Logx.setBle(false); Logx.setHttp(false); Logx.clear() }

    @Test fun concurrentWritersRetainDistinctEntriesAndHistoryIsBounded() {
        Logx.clear()
        Logx.setBle(true)
        val pool = Executors.newFixedThreadPool(4)
        try {
            val writers = (0 until 4).map { n -> pool.submit {
                repeat(250) { Logx.d("dk", "fixture-$n-$it") }
            } }
            writers.forEach { it.get(5, TimeUnit.SECONDS) }
            val messages = Logx.dump().lineSequence().map { it.substringAfter("D/dk  ") }.toSet()
            assertEquals((0 until 4).flatMap { n -> (0 until 250).map { "fixture-$n-$it" } }.toSet(), messages)
            repeat(5100) { Logx.d("dk", "bounded-$it") }
            val lines = Logx.dump().lines()
            assertEquals(5000, lines.size)
            assertTrue(lines.first().endsWith("bounded-100"))
        } finally { pool.shutdownNow() }
    }

    @Test fun httpLoggingDoesNotEnableKeyFramesAndPreviewsDoNotRetainSecretBytes() {
        Logx.setBle(false)
        Logx.setHttp(true)
        Logx.clear()
        Logx.d("dkframe", "frame metadata")
        assertEquals("", Logx.dump())
        assertEquals("12 chars", Logx.preview("test-fixture"))
    }
}
