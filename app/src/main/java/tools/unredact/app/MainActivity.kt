package tools.unredact.app

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.IntentCompat
import tools.unredact.app.io.Files
import tools.unredact.app.ui.AppViewModel
import tools.unredact.app.ui.DoneScreen
import tools.unredact.app.ui.HomeScreen
import tools.unredact.app.ui.Ink
import tools.unredact.app.ui.RegionEditor
import tools.unredact.app.ui.ReviewScreen
import tools.unredact.app.ui.ScrubbingScreen
import tools.unredact.app.ui.Stage
import tools.unredact.app.ui.UnredactTheme

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()
    private var locationDenied by mutableStateOf(false)
    private var pending: Pair<List<Uri>, Boolean>? = null

    private val pick = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        vm.open(uris, viaShare = false)
    }

    /** Ask for media location right before reading files; either answer continues. */
    private val askLocation = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        locationDenied = !granted
        pending?.let { (uris, share) -> if (uris.isEmpty()) pick.launch(Files.PICK_MIME_TYPES) else vm.open(uris, share) }
        pending = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(applicationContext)
        if (savedInstanceState == null) handle(intent)
        setContent {
            UnredactTheme {
                Box(Modifier.fillMaxSize().background(Ink.bg)) {
                    val editing = vm.editing
                    BackHandler(enabled = editing != null || vm.stage != Stage.HOME) {
                        if (editing != null) vm.editing = null else if (vm.stage != Stage.SCRUBBING) {
                            if (vm.fromShare) finish() else vm.reset()
                        }
                    }
                    when (vm.stage) {
                        Stage.HOME -> HomeScreen(onPick = { withLocation(emptyList(), false) }, locationDenied = locationDenied)
                        Stage.REVIEW -> ReviewScreen(vm)
                        Stage.SCRUBBING -> ScrubbingScreen(vm)
                        Stage.DONE -> DoneScreen(vm)
                    }
                    if (editing != null) RegionEditor(
                        editing,
                        onDone = { vm.setRegions(editing, it); vm.editing = null },
                        onCancel = { vm.editing = null },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        val uris: List<Uri> = when (intent?.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            else -> emptyList()
        }
        if (uris.isNotEmpty()) withLocation(uris, share = true)
    }

    private fun withLocation(uris: List<Uri>, share: Boolean) {
        if (Files.hasMediaLocation(this)) {
            locationDenied = false
            if (uris.isEmpty()) pick.launch(Files.PICK_MIME_TYPES) else vm.open(uris, share)
        } else {
            pending = uris to share
            askLocation.launch(Manifest.permission.ACCESS_MEDIA_LOCATION)
        }
    }
}
