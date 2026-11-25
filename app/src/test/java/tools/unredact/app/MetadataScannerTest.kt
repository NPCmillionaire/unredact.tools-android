package tools.unredact.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import tools.unredact.app.core.Fact
import tools.unredact.app.core.MetadataScanner
import tools.unredact.app.core.Severity

fun fixture(name: String): ByteArray =
    requireNotNull(object {}.javaClass.getResourceAsStream("/fixtures/$name")) { "missing fixture $name" }.readBytes()

@RunWith(RobolectricTestRunner::class) // XmlPull comes from the Android runtime
class MetadataScannerTest {

    private fun golden(name: String): List<Pair<Severity, String>> =
        String(fixture("$name.golden.tsv")).lines().filter { it.isNotBlank() }.map {
            val (sev, title) = it.split('\t', limit = 2)
            Severity.valueOf(sev) to title
        }

    /** Everything the desktop scanner flags (metadata layer), the app must flag too, at the same severity. */
    private fun assertParity(name: String) {
        val r = MetadataScanner.scan(fixture(name), name)
        val got = r.findings.map { it.severity to it.title }
        val missing = golden(name).toMutableList()
        for (g in got) missing.remove(g)
        assertTrue("$name missing vs desktop: $missing\n got: $got", missing.isEmpty())
        assertTrue("$name errors: ${r.errors}", r.errors.isEmpty())
    }

    @Test fun parityLeakyJpeg() = assertParity("leaky.jpg")
    @Test fun parityPng() = assertParity("ai.png")
    @Test fun parityWebp() = assertParity("exif.webp")
    @Test fun parityHeic() = assertParity("phone.heic")
    @Test fun parityAppended() = assertParity("appended.jpg")
    @Test fun parityRotated() = assertParity("rotated.jpg")

    @Test fun leakyJpegDetails() {
        val r = MetadataScanner.scan(fixture("leaky.jpg"), "leaky.jpg")
        val gps = assertNotNull(r.gps).let { r.gps!! }
        assertEquals(41.097564, gps.lat, 1e-5)
        assertEquals(-80.653428, gps.lon, 1e-5)
        assertEquals(500, r.width)
        assertEquals(Severity.CRITICAL, r.worst)
        assertTrue(r.facts[Fact.WHO]!!.any { "jsmith" in it })
        assertTrue(r.facts[Fact.HIDDEN]!!.contains("embedded motion-photo video"))
        assertEquals(25, r.leakCount)
    }

    @Test fun cleanJpegHasNoLeaks() {
        val r = MetadataScanner.scan(fixture("clean.jpg"), "clean.jpg")
        assertEquals(r.sorted().toString(), 0, r.leakCount)
        assertEquals(64, r.width)
        assertEquals(48, r.height)
    }

    @Test fun pngExtras() {
        val r = MetadataScanner.scan(fixture("ai.png"), "ai.png")
        assertTrue(r.findings.any { it.title == "Last modified (PNG tIME)" && it.detail == "2026-11-10 21:14:03" })
        assertEquals(50, r.width)
    }

    @Test fun orientationRead() {
        assertEquals(6, MetadataScanner.scan(fixture("rotated.jpg"), "r").orientation)
    }

    @Test fun corruptInputNeverThrows() {
        MetadataScanner.scan(fixture("truncated.jpg"), "t")
        val r = MetadataScanner.scan(fixture("notanimage.bin"), "n")
        assertTrue(r.errors.isNotEmpty())
        // Fuzz: random truncations and bit flips of every fixture.
        val rnd = java.util.Random(42)
        for (name in listOf("leaky.jpg", "ai.png", "exif.webp", "phone.heic")) {
            val src = fixture(name)
            repeat(150) {
                val b = src.copyOf(1 + rnd.nextInt(src.size))
                repeat(8) { b[rnd.nextInt(b.size)] = rnd.nextInt(256).toByte() }
                MetadataScanner.scan(b, name)
            }
        }
    }
}
