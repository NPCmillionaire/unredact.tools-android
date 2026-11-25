package tools.unredact.app

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tools.unredact.app.io.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FilesTest {
    private val ctx = ApplicationProvider.getApplicationContext<Application>()

    /** Found on a device: a new session wiped copies another app was still reading. */
    @Test fun newSessionKeepsRecentCleanCopies() {
        val fresh = Files.writeClean(ctx, byteArrayOf(1, 2, 3), "jpg")
        val old = Files.writeClean(ctx, byteArrayOf(4, 5, 6), "jpg").apply { setLastModified(System.currentTimeMillis() - 2 * 3600_000L) }
        Files.clearCache(ctx)
        assertTrue("recent copy deleted", fresh.exists())
        assertFalse("hour-old copy kept", old.exists())
    }

    @Test fun shareSheetDoesNotOfferUsToOurselves() {
        val f = Files.writeClean(ctx, byteArrayOf(1), "jpg")
        val chooser = Files.shareIntent(ctx, listOf(f to "image/jpeg"))
        @Suppress("DEPRECATION")
        val excluded = chooser.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS)!!.map { it.toString() }
        assertEquals(1, excluded.size)
        assertTrue(excluded[0].contains("MainActivity"))
    }
}
