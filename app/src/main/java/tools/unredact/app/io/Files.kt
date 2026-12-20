package tools.unredact.app.io

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import java.security.SecureRandom

object Files {
    const val MAX_BYTES = 150L * 1024 * 1024

    /** What the picker and share target accept. */
    val PICK_MIME_TYPES = arrayOf(
        "image/*", "application/pdf",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "application/vnd.ms-word.document.macroEnabled.12",
        "application/vnd.ms-excel.sheet.macroEnabled.12",
        "application/vnd.ms-powerpoint.presentation.macroEnabled.12",
    )

    fun hasMediaLocation(ctx: Context) =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED

    /**
     * Read the file as it really is. Android strips GPS from media-store reads unless we hold
     * ACCESS_MEDIA_LOCATION *and* ask for the original - without this, a scan could falsely say
     * "no location" while the file you send still has it.
     */
    fun readOriginal(ctx: Context, uri: Uri): ByteArray {
        val cr = ctx.contentResolver
        if (hasMediaLocation(ctx)) {
            val media = try {
                if (uri.authority == MediaStore.AUTHORITY) uri else MediaStore.getMediaUri(ctx, uri)
            } catch (_: Exception) { null }
            if (media != null) {
                try {
                    cr.openInputStream(MediaStore.setRequireOriginal(media))?.use { return readCapped(it) }
                } catch (_: Exception) { /* not a media-store item or no grant; fall through */ }
            }
        }
        return cr.openInputStream(uri)?.use { readCapped(it) } ?: error("Could not open file")
    }

    private fun readCapped(input: java.io.InputStream): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > MAX_BYTES) error("File is larger than ${MAX_BYTES / 1024 / 1024} MB")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    fun displayName(ctx: Context, uri: Uri): String = try {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (_: Exception) { null } ?: uri.lastPathSegment ?: "photo"

    private fun cleanDir(ctx: Context) = File(ctx.cacheDir, "clean").apply { mkdirs() }

    /** Wipe previous outputs: clean copies only live until the next session. */
    /**
     * Delete clean copies older than [maxAgeMs]. Not all of them at once: an app you shared to may
     * still be reading its copy (messengers upload lazily), and a copy shared back into us is one.
     */
    fun clearCache(ctx: Context, maxAgeMs: Long = 60 * 60 * 1000L, now: Long = System.currentTimeMillis()) {
        cleanDir(ctx).listFiles()?.forEach { if (now - it.lastModified() > maxAgeMs) it.delete() }
    }

    /**
     * A neutral file name. Original names often carry the capture date/time
     * (IMG_20261110_211403.jpg), the device, or the person's name.
     */
    fun neutralName(ext: String): String {
        val r = ByteArray(4).also { SecureRandom().nextBytes(it) }
        return "clean_" + r.joinToString("") { "%02x".format(it) } + "." + ext
    }

    fun writeClean(ctx: Context, bytes: ByteArray, ext: String): File =
        File(cleanDir(ctx), neutralName(ext)).apply { writeBytes(bytes) }

    fun shareUri(ctx: Context, f: File): Uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)

    fun shareIntent(ctx: Context, files: List<Pair<File, String>>): Intent {
        val uris = ArrayList(files.map { shareUri(ctx, it.first) })
        val mime = files.map { it.second }.distinct().singleOrNull() ?: "*/*"
        val send = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        send.type = mime
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = android.content.ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(android.content.ClipData.Item(it)) } }
        return Intent.createChooser(send, null).putExtra(
            Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(android.content.ComponentName(ctx, tools.unredact.app.MainActivity::class.java)),
        )
    }

    /**
     * Save an image into Pictures/unredact, or a document into Downloads/unredact.
     * No permission needed on Android 10+ for our own files.
     */
    fun saveToGallery(ctx: Context, f: File, mime: String): Uri {
        val cr = ctx.contentResolver
        val isImage = mime.startsWith("image/")
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH,
                (if (isImage) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_DOWNLOADS) + "/unredact")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection = if (isImage) MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = cr.insert(collection, values)
            ?: error("Could not create gallery entry")
        cr.openOutputStream(uri)?.use { it.write(f.readBytes()) } ?: error("Could not write to gallery")
        cr.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        return uri
    }
}
