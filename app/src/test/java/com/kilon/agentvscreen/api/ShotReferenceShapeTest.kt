package com.kilon.agentvscreen.api

import com.kilon.agentvscreen.cmd.ShotStore
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShotReferenceShapeTest {
    private val first = "vscreen_projection_first.jpg"
    private fun ref(name: String) = ShotStore.REF + name

    @Test
    fun copyingProjectsOnlyWholeValidReferencesAndPreservesSparseNulls() {
        val array = JSONArray()
            .put(1, ref(first))
            .put("prefix ${ref(first)}")
            .put(ref("../missing.jpg"))
        val obj = JSONObject().put("items", array).put("bool", false)
        val mapped = projectShotRefs(obj) { "mapped:$it" }.getJSONArray("items")
        assertTrue(mapped.isNull(0))
        assertEquals("mapped:$first", mapped.getString(1))
        assertEquals("prefix ${ref(first)}", mapped.getString(2))
        assertEquals(ref("../missing.jpg"), mapped.getString(3))
        assertEquals(ref(first), array.getString(1))
        assertFalse(obj.getBoolean("bool"))
    }
}
