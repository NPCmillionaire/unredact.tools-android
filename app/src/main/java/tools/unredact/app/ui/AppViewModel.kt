package tools.unredact.app.ui

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import tools.unredact.app.core.Box
import tools.unredact.app.core.Report
import tools.unredact.app.io.Files
import tools.unredact.app.scrub.Analysis
import tools.unredact.app.scrub.Analyzer
import tools.unredact.app.scrub.Outcome
import tools.unredact.app.scrub.PdfRaster
import tools.unredact.app.scrub.PixelDetectors
import tools.unredact.app.scrub.ScrubOptions
import tools.unredact.app.vision.CodeDetector
import tools.unredact.app.vision.FaceDetector
import java.io.File
import java.util.concurrent.atomic.AtomicLong

class Item(val id: Long, val uri: Uri, val name: String) {
    var analysis by mutableStateOf<Analysis?>(null)
    var error by mutableStateOf<String?>(null)
    var options by mutableStateOf(ScrubOptions())
    var outcome by mutableStateOf<Outcome?>(null)
    var cleanFile by mutableStateOf<File?>(null)
    var cleanPreview by mutableStateOf<Bitmap?>(null)
    val report: Report? get() = analysis?.report
    val preview: Bitmap? get() = analysis?.preview
    val loading: Boolean get() = analysis == null && error == null
}

enum class Stage { HOME, REVIEW, SCRUBBING, DONE }

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val items = mutableStateListOf<Item>()
    var stage by mutableStateOf(Stage.HOME)
    var fromShare by mutableStateOf(false)
    var editing by mutableStateOf<Item?>(null)
    var message by mutableStateOf<String?>(null)
    private val ids = AtomicLong()

    private val detectors = object : PixelDetectors {
        private val face by lazy { FaceDetector(app) }
        override fun faces(bitmap: Bitmap) = face.detect(bitmap)
        override fun codes(bitmap: Bitmap) = CodeDetector.detect(bitmap)
    }
    private val analyzer = Analyzer(detectorsOverride ?: detectors, PdfRaster(app))
    private val gate = Semaphore(2) // keep peak memory sane on batch picks

    fun open(uris: List<Uri>, viaShare: Boolean) {
        if (uris.isEmpty()) return
        val ctx = getApplication<Application>()
        Files.clearCache(ctx)
        items.clear()
        fromShare = viaShare
        stage = Stage.REVIEW
        for (u in uris.distinct().take(50)) {
            val item = Item(ids.incrementAndGet(), u, Files.displayName(ctx, u))
            items += item
            viewModelScope.launch {
                gate.withPermit {
                    try {
                        val raw = withContext(Dispatchers.IO) { Files.readOriginal(ctx, u) }
                        item.analysis = withContext(Dispatchers.Default) { analyzer.analyze(raw, item.name) }
                        item.analysis?.report?.let { r ->
                            // Default the switches on: if we found faces/codes you most likely want them gone.
                            item.options = ScrubOptions(blurFaces = r.faces.isNotEmpty(), redactCodes = r.codes.isNotEmpty())
                        }
                    } catch (_: SecurityException) {
                        item.error = "Android didn't give unredact access to this file. Share it again, or use Choose files."
                    } catch (_: java.io.FileNotFoundException) {
                        item.error = "This file is no longer there. It may have been moved or deleted."
                    } catch (t: Throwable) {
                        item.error = t.message ?: t.javaClass.simpleName
                    }
                }
            }
        }
    }

    fun setRegions(item: Item, regions: List<Box>) { item.options = item.options.copy(regions = regions) }

    fun scrubAll() {
        val ctx = getApplication<Application>()
        val ready = items.filter { it.analysis?.report?.format?.let { f -> f != "unknown" } == true }
        if (ready.isEmpty()) return
        stage = Stage.SCRUBBING
        viewModelScope.launch {
            for (item in ready) {
                try {
                    val o = withContext(Dispatchers.Default) { analyzer.scrub(item.analysis!!, item.options) }
                    item.cleanFile = withContext(Dispatchers.IO) { Files.writeClean(ctx, o.scrubbed.bytes, o.scrubbed.ext) }
                    item.cleanPreview = withContext(Dispatchers.Default) {
                        o.scrubbed.bitmap?.let { Analyzer.previewOf(it) }
                    }
                    item.outcome = o
                } catch (t: Throwable) {
                    item.error = "Scrub failed: ${t.message ?: t.javaClass.simpleName}"
                }
            }
            stage = Stage.DONE
        }
    }

    fun cleanFiles(): List<Pair<File, String>> =
        items.mapNotNull { i -> i.cleanFile?.let { f -> f to i.outcome!!.scrubbed.mime } }

    fun saveAll() {
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            val n = withContext(Dispatchers.IO) {
                cleanFiles().count { (f, mime) -> runCatching { Files.saveToGallery(ctx, f, mime) }.isSuccess }
            }
            message = if (n > 0) "Saved $n clean ${if (n == 1) "copy" else "copies"} (photos to Pictures/unredact, documents to Downloads/unredact)" else "Could not save"
        }
    }

    companion object {
        /** JVM tests (screenshots) swap in detectors that don't need zxing-cpp's native library. */
        @androidx.annotation.VisibleForTesting
        var detectorsOverride: PixelDetectors? = null
    }

    fun reset() {
        items.clear()
        stage = Stage.HOME
        fromShare = false
        Files.clearCache(getApplication())
    }
}
