package com.eazaz.ezexplorer

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileNotFoundException

/** Lets another app read the one file you chose to open or share. Nothing else is visible to it. */
class FileProvider : ContentProvider() {
    companion object {
        const val AUTH = "com.eazaz.ezexplorer.files"
        fun uri(f: File): Uri = Uri.Builder().scheme("content").authority(AUTH).path(f.path).build()
    }
    private fun file(u: Uri) = File(u.path ?: throw FileNotFoundException())
    private fun locked(u: Uri): Vault.Reader? = if (u.pathSegments.firstOrNull() == "locked") Locked.map[u.pathSegments[1]] ?: throw FileNotFoundException() else null
    override fun onCreate() = true
    override fun getType(uri: Uri) = mime(file(uri).name)
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = locked(uri)?.let { Locked.open(context!!, it) } ?: ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.parseMode(mode))
    override fun query(uri: Uri, projection: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor {
        val lock = locked(uri); val f = file(uri)
        val cols = (projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }
        return MatrixCursor(cols.toTypedArray()).apply { addRow(cols.map { if (it == OpenableColumns.SIZE) lock?.size ?: f.length() else f.name }) }
    }
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}

/** Opens a locked file for one other app, piece by piece. An unlocked copy is never saved on the phone. */
object Locked {
    val map = java.util.concurrent.ConcurrentHashMap<String, Vault.Reader>()
    private val handler by lazy { android.os.Handler(android.os.HandlerThread("locked").apply { start() }.looper) }
    fun open(c: Context, r: Vault.Reader): ParcelFileDescriptor = c.getSystemService(android.os.storage.StorageManager::class.java)
        .openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, object : android.os.ProxyFileDescriptorCallback() {
            override fun onGetSize() = r.size
            override fun onRead(offset: Long, size: Int, data: ByteArray): Int = try { r.read(offset, data, size) } catch (e: Exception) { throw android.system.ErrnoException("read", android.system.OsConstants.EIO) }
            override fun onRelease() {}
        }, handler)
    fun view(c: Context, r: Vault.Reader) {
        val id = java.util.UUID.randomUUID().toString(); map[id] = r
        val u = Uri.Builder().scheme("content").authority(FileProvider.AUTH).appendPath("locked").appendPath(id).appendPath(r.name).build()
        try { c.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(u, mime(r.name)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) } catch (e: Exception) { c.toast("No app can open this file") }
    }
}

fun mime(name: String): String {
    val e = Kinds.extOf(name)
    if (e == "apk") return "application/vnd.android.package-archive"
    return MimeTypeMap.getSingleton().getMimeTypeFromExtension(e) ?: when (Kinds.of(false, name)) {
        FileKind.IMAGE -> "image/*"; FileKind.VIDEO -> "video/*"; FileKind.AUDIO -> "audio/*"; FileKind.TEXT -> "text/plain"
        else -> "application/octet-stream"
    }
}

object Media {
    private val all: Uri = MediaStore.Files.getContentUri("external")
    private const val DATA = "_data"

    /** The phone's own address for a photo or video, so a gallery can swipe to the next one. */
    fun uriOf(c: Context, path: String): Uri? {
        val base = when (Kinds.of(false, path.substringAfterLast('/'))) {
            FileKind.IMAGE -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            FileKind.VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            FileKind.AUDIO -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            else -> return null
        }
        return try {
            c.contentResolver.query(base, arrayOf("_id"), "$DATA=?", arrayOf(path), null)?.use { if (it.moveToFirst()) ContentUris.withAppendedId(base, it.getLong(0)) else null }
        } catch (_: Exception) { null }
    }

    /** Files from the phone's index: instant, even with hundreds of thousands of files. */
    fun find(c: Context, where: String, args: Array<String>, max: Int, stop: () -> Boolean = { false }): ArrayList<Entry> {
        val out = ArrayList<Entry>()
        val bin = "/${Lister.BIN_DIR}/"
        try {
            c.contentResolver.query(all, arrayOf(DATA, "_size", "date_modified"), where, args, "date_modified DESC")?.use { q ->
                while (q.moveToNext() && out.size < max && !stop()) {
                    val p = q.getString(0) ?: continue
                    if (p.contains(bin) || p.contains("/.") && !Prefs.hidden) continue
                    val i = p.lastIndexOf('/')
                    if (i <= 0) continue
                    out += Entry(p.substring(0, i), p.substring(i + 1), false).apply { size = q.getLong(1); time = q.getLong(2) * 1000; known = true }
                }
            }
        } catch (_: Exception) {}
        return out
    }

    private fun byExt(s: Set<String>) = s.joinToString(" OR ", "(", ")") { "$DATA LIKE '%.$it'" }
    fun category(c: Context, k: String, max: Int, stop: () -> Boolean): ArrayList<Entry> = find(c, when (k) {
        "Images" -> "media_type=1"; "Videos" -> "media_type=3"; "Music" -> "media_type=2"
        "APKs" -> byExt(Kinds.apk)
        else -> byExt(Kinds.doc + "pdf" + "txt")
    }, emptyArray(), max, stop)

    /** Real files only (folders have no type), newest first, skipping other apps' private data. */
    fun recent(c: Context, max: Int) = find(c, "mime_type IS NOT NULL AND _size>0 AND $DATA NOT LIKE ?", arrayOf("%/Android/data/%"), max)

    fun open(c: Context, f: File, choose: Boolean) {
        val type = mime(f.name)
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(uriOf(c, f.path) ?: FileProvider.uri(f), type)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        try { c.startActivity(if (choose) Intent.createChooser(i, "Open with") else i) }
        catch (e: ActivityNotFoundException) {
            if (type == "*/*") c.toast("No app can open this file")
            else try { c.startActivity(Intent.createChooser(Intent(i).setDataAndType(FileProvider.uri(f), "*/*"), "Open with")) }
            catch (e: Exception) { c.toast("No app can open this file") }
        } catch (e: SecurityException) {
            c.startActivity(Intent.createChooser(i.setDataAndType(FileProvider.uri(f), type), "Open with"))
        }
    }

    fun share(c: Context, l: List<File>) {
        val u = ArrayList(l.map { FileProvider.uri(it) })
        val types = l.map { mime(it.name) }.distinct()
        val type = if (types.size == 1) types[0] else if (types.map { it.substringBefore('/') }.distinct().size == 1) types[0].substringBefore('/') + "/*" else "*/*"
        val i = if (u.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, u[0])
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, u)
        i.type = type; i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        i.clipData = ClipData.newRawUri("", u[0]).apply { u.drop(1).forEach { addItem(ClipData.Item(it)) } }
        try { c.startActivity(Intent.createChooser(i, "Share")) } catch (e: Exception) { c.toast("Too many files to share at once") }
    }
}
