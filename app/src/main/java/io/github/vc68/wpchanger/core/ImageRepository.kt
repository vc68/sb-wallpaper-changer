package io.github.vc68.wpchanger.core

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale

data class ImageItem(val uri: String, val name: String)

data class ImportedImage(val name: String, val orientation: Int)

/**
 * Resolves user selected image sources (single images and SAF document trees) into
 * flat image lists. Results are cached on disk and keyed by a signature of the sources
 * so the wallpaper service does not have to walk directory trees on every start.
 */
object ImageRepository {

    private const val MAX_ITEMS = 20000
    private const val MAX_DIRS = 2000
    private const val MAX_SINGLE_BYTES = 96L * 1024 * 1024
    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif")

    val NAME_ORDER: Comparator<ImageItem> = Comparator { a, b ->
        val c = String.CASE_INSENSITIVE_ORDER.compare(a.name, b.name)
        if (c != 0) c else a.name.compareTo(b.name)
    }

    fun singleFile(context: Context, category: SettingsCategory): File =
        File(context.filesDir, "single_${category.name}.img")

    fun isImageName(name: String): Boolean {
        val dot = name.lastIndexOf('.')
        if (dot < 0 || dot == name.length - 1) return false
        return IMAGE_EXTENSIONS.contains(name.substring(dot + 1).lowercase(Locale.US))
    }

    fun isImageMime(mime: String?): Boolean = mime != null && mime.startsWith("image/")

    fun displayName(context: Context, uri: Uri, fallback: String? = null): String {
        if (uri.scheme == "file") return uri.lastPathSegment ?: fallback ?: uri.toString()
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
            } ?: fallback ?: uri.lastPathSegment ?: uri.toString()
        } catch (_: Throwable) {
            fallback ?: uri.lastPathSegment ?: uri.toString()
        }
    }

    /** Copies the picked image into app-private storage so the wallpaper can always read it. */
    suspend fun importSingleImage(context: Context, category: SettingsCategory, uri: Uri): ImportedImage =
        withContext(Dispatchers.IO) {
            val name = displayName(context, uri)
            val target = singleFile(context, category)
            val tmp = File(target.parentFile, target.name + ".tmp")
            try {
                val input = context.contentResolver.openInputStream(uri)
                    ?: throw IOException("Cannot open $uri")
                input.use { src ->
                    tmp.outputStream().buffered(64 * 1024).use { dst ->
                        val buf = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val n = src.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > MAX_SINGLE_BYTES) throw IOException("Image too large")
                            dst.write(buf, 0, n)
                        }
                    }
                }
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
                val orientation = readFileOrientation(target)
                ImportedImage(name, orientation)
            } catch (e: Throwable) {
                tmp.delete()
                throw e
            }
        }

    fun readFileOrientation(file: File): Int {
        return try {
            FileInputStream(file).use { input ->
                when (ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                }
            }
        } catch (_: Throwable) {
            0
        }
    }

    // ---- multi image resolution ----------------------------------------

    private fun signature(settings: CategorySettings, includeSubDirs: Boolean): String {
        val raw = StringBuilder(includeSubDirs.toString())
        for (s in settings.multiSources) raw.append('\n').append(s.type.name).append('|').append(s.uri)
        val digest = MessageDigest.getInstance("SHA-1").digest(raw.toString().toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun cacheFile(context: Context, category: SettingsCategory): File =
        File(context.cacheDir, "image_list_${category.name}.json")

    /**
     * Returns the image list for a category. Uses the disk cache when the sources have not
     * changed; otherwise scans the sources (and persists the result).
     */
    suspend fun resolve(
        context: Context,
        category: SettingsCategory,
        settings: CategorySettings,
        includeSubDirs: Boolean,
        forceScan: Boolean = false
    ): List<ImageItem> = withContext(Dispatchers.IO) {
        if (!settings.changerEnabled) return@withContext emptyList()
        val sig = signature(settings, includeSubDirs)
        val cache = cacheFile(context, category)
        if (!forceScan) {
            readCache(cache, sig)?.let { return@withContext it }
        }
        val items = scan(context, settings, includeSubDirs)
        writeCache(cache, sig, items)
        items
    }

    fun invalidateCache(context: Context, category: SettingsCategory? = null) {
        if (category == null) SettingsCategory.entries.forEach { cacheFile(context, it).delete() }
        else cacheFile(context, category).delete()
    }

    private fun readCache(file: File, sig: String): List<ImageItem>? {
        if (!file.exists()) return null
        return try {
            val root = JSONObject(file.readText())
            if (root.optString("sig") != sig) return null
            val arr = root.optJSONArray("items") ?: return null
            val out = ArrayList<ImageItem>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val uri = o.optString("u")
                val name = o.optString("n")
                if (uri.isNotEmpty()) out.add(ImageItem(uri, name))
            }
            out
        } catch (_: Throwable) {
            null
        }
    }

    private fun writeCache(file: File, sig: String, items: List<ImageItem>) {
        try {
            val arr = JSONArray()
            for (it in items) arr.put(JSONObject().put("u", it.uri).put("n", it.name))
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(JSONObject().put("sig", sig).put("items", arr).toString())
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        } catch (_: Throwable) {
            // Cache is best-effort only.
        }
    }

    private fun scan(context: Context, settings: CategorySettings, includeSubDirs: Boolean): List<ImageItem> {
        val out = ArrayList<ImageItem>()
        val seen = HashSet<String>()
        for (source in settings.multiSources) {
            if (out.size >= MAX_ITEMS) break
            when (source.type) {
                SourceType.IMAGE -> {
                    val uri = Uri.parse(source.uri)
                    val name = displayName(context, uri)
                    if (seen.add(source.uri)) out.add(ImageItem(source.uri, name))
                }
                SourceType.TREE -> {
                    val treeUri = Uri.parse(source.uri)
                    val list = ArrayList<ImageItem>()
                    scanTree(context, treeUri, includeSubDirs, list)
                    for (item in list) {
                        if (out.size >= MAX_ITEMS) break
                        if (seen.add(item.uri)) out.add(item)
                    }
                }
            }
        }
        return out
    }

    private fun scanTree(context: Context, treeUri: Uri, includeSubDirs: Boolean, out: MutableList<ImageItem>) {
        val resolver = context.contentResolver
        val rootId = try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (_: Throwable) {
            return
        }
        val queue = ArrayDeque<String>()
        queue.add(rootId)
        var visitedDirs = 0
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        while (queue.isNotEmpty() && out.size < MAX_ITEMS) {
            if (++visitedDirs > MAX_DIRS) break
            val parentId = queue.removeFirst()
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
            val local = ArrayList<ImageItem>()
            val subDirs = ArrayList<String>()
            try {
                resolver.query(childrenUri, projection, null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val docId = c.getString(0) ?: continue
                        val name = c.getString(1) ?: ""
                        val mime = c.getString(2)
                        when {
                            isImageMime(mime) || (mime == null && isImageName(name)) -> {
                                val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                                local.add(ImageItem(docUri.toString(), name))
                            }
                            includeSubDirs && mime == DocumentsContract.Document.MIME_TYPE_DIR -> subDirs.add(docId)
                        }
                    }
                }
            } catch (_: Throwable) {
                // Permission revoked or provider died: skip this directory.
            }
            local.sortWith(NAME_ORDER)
            for (item in local) {
                if (out.size >= MAX_ITEMS) break
                out.add(item)
            }
            queue.addAll(subDirs)
        }
    }
}
