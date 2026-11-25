package tools.unredact.app

import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The listing says "no internet permission". Fail the build if a dependency ever sneaks one back in. */
@RunWith(RobolectricTestRunner::class)
class ManifestTest {
    @Test fun onlyExpectedPermissions() {
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        val perms = ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_PERMISSIONS)
            .requestedPermissions.orEmpty().filter { it.startsWith("android.") }.toSet()
        assertEquals(setOf("android.permission.ACCESS_MEDIA_LOCATION"), perms)
    }
}
