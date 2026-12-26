package com.sukisu.nova.ui.onboarding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AnnouncementRepositoryTest {
    @Test
    fun parsesPublishedAnnouncement() {
        val raw = """
            {"schema":1,"status":"published","id":"12.26 正式","title":"公告","body":"正文","publishedAt":"2026-12-26T04:37:05Z"}
        """.trimIndent()
        val result = AnnouncementRepository.parse(raw)
        assertNotNull(result)
        assertEquals("12.26 正式", result!!.id)
        assertEquals("2026-12-26T04:37:05Z", result.publishedAt)
    }

    @Test
    fun rejectsDisabledAnnouncement() {
        assertNull(AnnouncementRepository.parse("""{"schema":1,"status":"disabled","id":"x"}"""))
    }

    @Test
    fun signatureChangesWhenSameIdContentIsEdited() {
        val first = RemoteAnnouncement("same-id", "旧标题", "旧正文", "2026-12-26T04:37:05Z")
        val edited = RemoteAnnouncement("same-id", "新标题", "新正文", "2026-12-26T05:00:00Z")
        assertNotEquals(first.signature(), edited.signature())
        assertEquals(first.signature(), first.copy().signature())
    }
}
