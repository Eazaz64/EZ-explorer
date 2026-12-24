package com.eazaz.ezexplorer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.util.LruCache
import java.io.File
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Small pictures for images, videos and APK files. The newest request goes first, so what you see loads first. */
object Thumbs {
    private lateinit var app: Context
    private lateinit var dir: File
    private var px = 160
    private val mem = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 6).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val none = LruCache<String, Boolean>(4000)
    private val queue = object : LinkedBlockingDeque<Runnable>() { override fun offer(e: Runnable): Boolean = offerFirst(e) }
    private val pool = ThreadPoolExecutor(4, 4, 5, TimeUnit.SECONDS, queue) { r ->
        Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "thumb")
    }.apply { allowCoreThreadTimeOut(true) }

    fun init(c: Context) { app = c.applicationContext; dir = File(app.cacheDir, "th").apply { mkdirs() }; px = c.dp(88) }

    fun wants(e: Entry) = !e.isDir && Kinds.of(false, e.name).let { it == FileKind.IMAGE || it == FileKind.VIDEO || it == FileKind.APK }
    fun key(e: Entry) = e.path + "|" + e.time
    fun cached(e: Entry): Bitmap? = mem.get(key(e))
    fun failed(e: Entry) = none.get(key(e)) != null

    /** still() is checked just before the work starts, so rows that scrolled away cost nothing. */
    fun load(e: Entry, still: () -> Boolean, done: (Bitmap) -> Unit) {
        pool.execute {
            if (!still()) return@execute
            if (!e.known) e.stat()
            val k = key(e)
            val disk = File(dir, java.lang.Long.toHexString(hash(k)))
            var b: Bitmap? = mem.get(k)
            if (b == null && disk.length() > 0) b = BitmapFactory.decodeFile(disk.path)
            if (b == null) {
                b = try { make(e) } catch (t: Throwable) { null }
                if (b != null) try {
                    val tmp = File(dir, disk.name + ".t" + Thread.currentThread().id)
                    @Suppress("DEPRECATION")
                    tmp.outputStream().use { b.compress(if (b.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 80, it) }
                    tmp.renameTo(disk)
                } catch (_: Exception) {}
            }
            if (b != null) { mem.put(k, b); main.post { done(b) } } else none.put(k, true)
        }
    }

    private fun hash(s: String): Long { var h = 1125899906842597L; for (c in s) h = 31 * h + c.code; return h }

    private fun make(e: Entry): Bitmap? = when (Kinds.of(false, e.name)) {
        FileKind.IMAGE -> image(e.path)
        FileKind.VIDEO -> MediaMetadataRetriever().let { r ->
            try { r.setDataSource(e.path); r.getFrameAtTime(-1)?.let { square(it, 0) } } finally { r.release() }
        }
        else -> {
            val i = app.packageManager.getPackageArchiveInfo(e.path, 0)?.applicationInfo
            if (i == null) null else {
                i.sourceDir = e.path; i.publicSourceDir = e.path
                val d = i.loadIcon(app.packageManager)
                Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888).also { d.setBounds(0, 0, px, px); d.draw(Canvas(it)) }
            }
        }
    }

    private fun image(path: String): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        if (o.outWidth <= 0) return null
        var s = 1
        while (minOf(o.outWidth, o.outHeight) / (s * 2) >= px) s *= 2
        val b = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = s }) ?: return null
        val turn = if (Kinds.extOf(path).let { it == "jpg" || it == "jpeg" }) try {
            when (ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) { 3 -> 180; 6 -> 90; 8 -> 270; else -> 0 }
        } catch (_: Exception) { 0 } else 0
        return square(b, turn)
    }

    private fun square(b: Bitmap, turn: Int): Bitmap {
        val out = Bitmap.createBitmap(px, px, if (b.hasAlpha()) Bitmap.Config.ARGB_8888 else Bitmap.Config.RGB_565)
        val m = Matrix()
        val k = px / minOf(b.width, b.height).toFloat()
        m.postTranslate(-b.width / 2f, -b.height / 2f); m.postScale(k, k); m.postRotate(turn.toFloat()); m.postTranslate(px / 2f, px / 2f)
        Canvas(out).drawBitmap(b, m, Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }

    fun size() = dir.listFiles()?.sumOf { it.length() } ?: 0L
    fun clear() { mem.evictAll(); none.evictAll(); dir.listFiles()?.forEach { it.delete() } }

    /** Keeps the saved pictures under about 150 MB. */
    fun trim() = pool.execute {
        val f = dir.listFiles() ?: return@execute
        var sum = f.sumOf { it.length() }
        if (sum > 150L shl 20) for (x in f.sortedBy { it.lastModified() }) { sum -= x.length(); x.delete(); if (sum < 100L shl 20) break }
    }
}
