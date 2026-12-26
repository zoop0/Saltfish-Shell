package com.sukisu.nova.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandStoreRepositoryTest {
    @Test
    fun parsesCategoriesStepsAndOfficialFlag() {
        val raw = """
            {
              "schema": 2,
              "categories": [{"id":"cat-1","title":"系统信息"}],
              "items": [
                {
                  "id":"ins-1",
                  "title":"查看版本",
                  "command":"getprop ro.build.version.release",
                  "description":"只读",
                  "steps":["第一步","第二步"],
                  "categoryId":"cat-1",
                  "official":true,
                  "modifiesSystem":false,
                  "updatedAt":123
                }
              ]
            }
        """.trimIndent()
        val (items, categories) = CommandStoreRepository.parseAll(raw)
        assertEquals(1, categories.size)
        assertEquals("系统信息", categories[0].title)
        assertEquals(1, items.size)
        val item = items[0]
        assertEquals("cat-1", item.categoryId)
        assertEquals(listOf("第一步", "第二步"), item.steps)
        assertTrue(item.official)
        assertFalse(item.modifiesSystem)
    }
}