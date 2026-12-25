package com.zsz.studyassistant.data

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class V079PreferencesTest {
    @Test fun releaseResetRunsOnceAndLeavesUnrelatedPreferencesIntact() {
        val values = mutableMapOf<String, Any>(
            "solve_model" to "flash",
            "theme" to "dark",
            "theme_color" to "custom",
            "theme_color_custom" to 123,
            "theme_secondary_enabled" to false,
            "theme_secondary_color" to "custom",
            "theme_secondary_custom" to 456,
            "wallpaper_background" to true,
            "ai_web_enabled" to true
        )
        val settings = memoryPreferences(values)
        CapturePrefs.applyV079Defaults(settings, 165)
        assertEquals("flash", values["solve_model"])
        assertEquals("dark", values["theme"])
        CapturePrefs.applyV079Defaults(settings, 166)
        for (key in listOf("solve_model", "theme", "theme_color", "theme_color_custom",
            "theme_secondary_enabled", "theme_secondary_color", "theme_secondary_custom")) {
            assertNull(key, values[key])
        }
        assertEquals(true, values["wallpaper_background"])
        assertEquals(true, values["ai_web_enabled"])

        values["solve_model"] = "flash"
        values["theme_secondary_enabled"] = false
        CapturePrefs.applyV079Defaults(settings, 167)
        assertEquals("flash", values["solve_model"])
        assertEquals(false, values["theme_secondary_enabled"])
    }

    private fun memoryPreferences(values: MutableMap<String, Any>): SharedPreferences =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "getBoolean" -> values[args!![0] as String] ?: args[1]
                "edit" -> {
                    val writes = mutableMapOf<String, Any?>()
                    Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java)) { editor, edit, fields ->
                        when (edit.name) {
                            "remove" -> { writes[fields!![0] as String] = null; editor }
                            "putBoolean" -> { writes[fields!![0] as String] = fields[1]; editor }
                            "apply" -> { writes.forEach { (key, value) ->
                                if (value == null) values.remove(key) else values[key] = value
                            }; null }
                            else -> error("Unexpected edit: ${edit.name}")
                        }
                    }
                }
                else -> error("Unexpected preference operation: ${method.name}")
            }
        } as SharedPreferences
}
