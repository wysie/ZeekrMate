package io.aawireless.wirelessaamanipulator.hud

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import io.aawireless.wirelessaamanipulator.hud.waze.WazeKey
import org.junit.Assert.*
import org.junit.Test

class ProjectionResourcesTest {
    @Test fun compassUsesOneSurfaceUntilDimensionsChange() {
        val renderer = CompassRenderer()
        fun render(width: Int) = renderer.render(emptyList(), 0.0, 0.0, 0.0, width, 160,
            0, 0, 0, 0, 0L, false)
        val first = render(320)
        assertNotNull(first)
        assertSame(first, render(320))
        assertFalse(first.isRecycled)
        assertNotSame(first, render(360))
        assertNull(render(0))
    }

    @Test fun encryptedKeySurvivesReopeningAndNullCannotClearIt() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val generation = "_test_" + java.util.UUID.randomUUID()
        val alias = "projection_credentials_master" + generation
        val name = "projection_credentials_v2" + generation
        val sandbox = object : android.content.ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(file: String, mode: Int) =
                super.getSharedPreferences(if (file == name) file else file + generation, mode)
        }
        val keystore = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val vault = WazeKey::class.java.getDeclaredField("vault").apply { isAccessible = true }
        val previous = vault.get(null)
        val legacy = sandbox.getSharedPreferences("AA_SETTINGS", Context.MODE_PRIVATE)
        try {
            vault.set(null, null)
            sandbox.getSharedPreferences("projection_storage", Context.MODE_PRIVATE)
                .edit().putString("generation", generation).commit()
            legacy.edit().putString("waze_api_key", "from legacy").commit()
            assertEquals("from legacy", WazeKey.read(sandbox))
            assertFalse(legacy.contains("waze_api_key"))
            assertTrue(WazeKey.save(sandbox, " fixture "))
            assertFalse(WazeKey.save(sandbox, null))
            vault.set(null, null)
            assertEquals("fixture", WazeKey.read(sandbox))
            assertTrue(keystore.containsAlias(alias))
        } finally {
            vault.set(null, previous)
            keystore.deleteEntry(alias)
            for (file in listOf("projection_storage", "projection_credentials", "AA_SETTINGS", "projection_credentials_v2"))
                target.deleteSharedPreferences(file + generation)
        }
    }
}
