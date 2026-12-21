package cz.bazar.android.util

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Počítání nepřečtených konverzací ze souhrnu (stejná pravidla jako web `summaryToAlerts`). */
class AlertsTest {

    private val me = 1L

    private fun summary(conversationId: Long, lastId: Long?, senderId: Long = 2L): JsonObject {
        val last = if (lastId == null) "null" else """{"id":$lastId,"senderId":$senderId,"bodyText":"ahoj"}"""
        return JsonParser.parseString(
            """{"conversationId":$conversationId,"listingId":5,"lastMessage":$last}""",
        ).asJsonObject
    }

    @Test
    fun `foreign message newer than seen is unread`() {
        assertTrue(Alerts.isUnread(summary(10, lastId = 7), me) { 5L })
        assertTrue(Alerts.isUnread(summary(10, lastId = 7), me) { -1L })
    }

    @Test
    fun `already seen message is read`() {
        assertFalse(Alerts.isUnread(summary(10, lastId = 7), me) { 7L })
        assertFalse(Alerts.isUnread(summary(10, lastId = 7), me) { 9L })
    }

    @Test
    fun `own last message and empty conversation are never unread`() {
        assertFalse(Alerts.isUnread(summary(10, lastId = 7, senderId = me), me) { -1L })
        assertFalse(Alerts.isUnread(summary(10, lastId = null), me) { -1L })
    }

    @Test
    fun `unread chats are counted per conversation`() {
        val seen = mapOf(10L to 7L, 11L to 3L)
        val list = listOf(
            summary(10, lastId = 7), // viděno
            summary(11, lastId = 4), // nové
            summary(12, lastId = 1), // nikdy neotevřeno
            summary(13, lastId = 9, senderId = me), // poslední zpráva moje
        )

        assertEquals(2, Alerts.unreadChats(list, me) { conv -> seen[conv] ?: -1L })
    }

    @Test
    fun `alert counts total`() {
        assertEquals(5, AlertCounts(notifications = 2, chats = 3).total)
        assertEquals(0, AlertCounts.NONE.total)
    }
}