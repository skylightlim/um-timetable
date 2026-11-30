package com.skylightlim.umtimetable

import org.junit.Assert.assertEquals
import org.junit.Test

/** Send feedback's attachments lose sign-in tokens, QR codes' passwords and session keys (made-up values). */
class FeedbackScrubTest {
    @Test fun linksAndJson() {
        assertEquals(
            "GET https://example.org/webservice/pluginfile.php/1/x.png?token=… ok",
            Feedback.scrub("GET https://example.org/webservice/pluginfile.php/1/x.png?token=abcDEF123 ok"),
        )
        assertEquals("server.php?wstoken=…&wsfunction=core_webservice_get_site_info", Feedback.scrub("server.php?wstoken=0123456789abcdef&wsfunction=core_webservice_get_site_info"))
        assertEquals("attendance.php?qrpass=…&sessid=42", Feedback.scrub("attendance.php?qrpass=Secret 1&sessid=42".replace(" ", "")))
        assertEquals("""{"link":"x?sesskey=…","qrpass":"…"}""", Feedback.scrub("""{"link":"x?sesskey=Ab12","qrpass":"hunter2"}"""))
        assertEquals("nothing to take out: present 08:00", Feedback.scrub("nothing to take out: present 08:00"))
    }

    @Test fun streamUpTo() {
        val bytes = ByteArray(20_000) { it.toByte() }
        org.junit.Assert.assertArrayEquals(bytes.copyOf(9_000), bytes.inputStream().upTo(9_000))
        org.junit.Assert.assertArrayEquals(bytes, bytes.inputStream().upTo(64 * 1024))
        assertEquals(0, ByteArray(0).inputStream().upTo(10).size)
    }
}
