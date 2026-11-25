package tools.unredact.app

import android.Manifest
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tools.unredact.app.core.Box
import tools.unredact.app.scrub.PixelDetectors
import tools.unredact.app.ui.AppViewModel
import tools.unredact.app.ui.Stage
import tools.unredact.app.vision.FaceDetector
import java.io.File
import java.time.Duration

/**
 * Drives the real app through the share flow and saves Play Store screenshots to build/screenshots/.
 * Also a UI smoke test: every screen must render with the expected state.
 * 1233x2463 px (411x821dp @ xxhdpi 3.0): inside Play's 2:1 limit.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h821dp-xxhdpi")
class ScreenshotTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val out = File("build/screenshots").apply { mkdirs() }

    private fun settle(ms: Long = 1500) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    }

    private fun waitFor(what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 120_000
        while (!cond()) {
            check(System.currentTimeMillis() < end) { "timed out waiting for $what" }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            Thread.sleep(20)
        }
        settle()
    }

    private fun ActivityScenario<MainActivity>.shot(name: String) = onActivity { a ->
        val v = a.window.decorView
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Play's 512x512 store icon: the adaptive icon's layers, full-bleed (Play applies its own mask). */
    @Test fun storeIcon() {
        val d = app.getDrawable(R.mipmap.ic_launcher) as android.graphics.drawable.AdaptiveIconDrawable
        val bmp = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        // 108dp layers, 72dp visible: scale so the visible part fills 512px.
        for (layer in listOf(d.background, d.foreground)) { layer.setBounds(-128, -128, 640, 640); layer.draw(c) }
        File(out, "icon_512.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun storeScreenshots() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_MEDIA_LOCATION)
        val faces = FaceDetector(app)
        AppViewModel.detectorsOverride = object : PixelDetectors {
            override fun faces(bitmap: Bitmap) = faces.detect(bitmap)
            override fun codes(bitmap: Bitmap) = emptyList<Box>()
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { s ->
                settle(2500) // let the redaction bar slide off the headline
                s.shot("1_home")
            }

            val photo = File(app.cacheDir, "PXL_20261110_203207431.MP.jpg")
            photo.writeBytes(fixture("showcase/PXL_20261110_203207431.MP.jpg"))
            val share = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("image/jpeg")
                .putExtra(Intent.EXTRA_STREAM, Uri.fromFile(photo))
            ActivityScenario.launch<MainActivity>(share).use { s ->
                lateinit var vm: AppViewModel
                s.onActivity { vm = ViewModelProvider(it)[AppViewModel::class.java] }
                assertEquals(Stage.REVIEW, vm.stage)
                waitFor("analysis") { vm.items.isNotEmpty() && vm.items.none { it.loading } }
                val item = vm.items.single()
                assertEquals(null, item.error)
                val r = item.report!!
                assertEquals("faces", 3, r.faces.size)
                assertTrue("GPS missing", r.gps != null)
                assertTrue(item.options.blurFaces)
                s.shot("2_review")

                // The name tags on the suits: the kind of thing face blur alone misses.
                vm.setRegions(item, listOf(Box(300, 562, 88, 40, "region"), Box(572, 410, 66, 32, "region"), Box(864, 602, 70, 34, "region")))
                vm.editing = item
                settle()
                s.shot("3_region_editor")
                vm.editing = null

                vm.scrubAll()
                waitFor("scrub") { vm.stage == Stage.DONE }
                val o = item.outcome!!
                assertEquals(0, o.after.leakCount)
                assertEquals(0, o.after.faces.size)
                s.shot("4_done")
            }
        } finally {
            AppViewModel.detectorsOverride = null
        }
    }
}
