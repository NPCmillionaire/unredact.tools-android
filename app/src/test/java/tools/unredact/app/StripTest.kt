package tools.unredact.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import tools.unredact.app.core.MetadataScanner
import tools.unredact.app.core.Severity
import tools.unredact.app.core.stripContainer

/** The strip pass alone (no re-encode) must already remove every container-level leak. */
@RunWith(RobolectricTestRunner::class)
class StripTest {
    @Test fun stripRemovesContainerLeaks() {
        for (name in listOf("leaky.jpg", "ai.png", "exif.webp", "appended.jpg")) {
            val stripped = stripContainer(fixture(name))
            val r = MetadataScanner.scan(stripped, name)
            val left = r.findings.filter { it.severity != Severity.INFO }
            assertTrue("$name still leaks: $left", left.isEmpty())
            assertTrue("$name dims lost", r.width > 0 && r.height > 0)
        }
    }

    @Test fun stripIsIdempotent() {
        val once = stripContainer(fixture("leaky.jpg"))
        assertEquals(once.toList(), stripContainer(once).toList())
    }
}
