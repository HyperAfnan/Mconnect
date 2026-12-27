package dev.desx.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorPresetTest {

    @Test
    fun fromNameRoundTripsAndFallsBackToLavender() {
        ColorPreset.entries.forEach { preset ->
            assertEquals(preset, ColorPreset.fromName(preset.name))
        }
        assertEquals(ColorPreset.LAVENDER, ColorPreset.fromName(null))
        assertEquals(ColorPreset.LAVENDER, ColorPreset.fromName("Unknown"))
    }

    @Test
    fun presetsHaveDistinctPrimarySwatches() {
        assertEquals(Color(0xFFD0BCFF), ColorPreset.LAVENDER.swatch)
        assertEquals(Color(0xFF8AD0EC), ColorPreset.OCEAN.swatch)
        assertEquals(Color(0xFF9CD49F), ColorPreset.FOREST.swatch)
        assertEquals(ColorPreset.entries.size, ColorPreset.entries.map { it.swatch }.distinct().size)
    }

    @Test
    fun dynamicColorOnlyAppliesOnAndroid12AndLater() {
        assertFalse(shouldUseDynamicColor(dynamicColor = true, sdkInt = 30))
        assertTrue(shouldUseDynamicColor(dynamicColor = true, sdkInt = 31))
        assertFalse(shouldUseDynamicColor(dynamicColor = false, sdkInt = 34))
    }
}
