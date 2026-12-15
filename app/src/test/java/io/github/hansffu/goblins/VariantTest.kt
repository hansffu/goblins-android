package io.github.hansffu.goblins

import kotlin.test.Test
import kotlin.test.assertEquals

class VariantTest {
    @Test
    fun applicationIdKeepsMockDataSeparate() {
        val expected = when (BuildConfig.FLAVOR) {
            "mock" -> "io.github.hansffu.goblins.mock"
            "real" -> "io.github.hansffu.goblins"
            else -> error("Unknown flavor ${BuildConfig.FLAVOR}")
        }
        assertEquals(expected, BuildConfig.APPLICATION_ID)
    }
}
