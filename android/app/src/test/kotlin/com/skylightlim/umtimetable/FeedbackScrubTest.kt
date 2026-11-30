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
}
