package com.eazaz.ezexplorer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.File
import java.io.FileOutputStream

/** JPG and PNG to WebP, from Photo Thinner. */
object Converter {
    class Options(val quality: Int, val maxSide: Int, val skipBigger: Boolean)
    class Result { var done = 0; var bigger = 0; var saved = 0L; val out = Outcome() }

    /** gone() removes the original, either to the recycle bin or for good. */
    fun run(files: List<File>, o: Options, p: Progress, gone: (File) -> Unit): Result {
        val r = Result(); p.fileTotal = files.size
        for (f in files) {
            if (p.cancel) { r.out.cancelled = true; break }
            p.current = f.name
            try {
                val saved = one(f, o, gone)
                if (saved == null) r.bigger++ else { r.done++; r.saved += saved; r.out.ok++ }
            } catch (e: OutOfMemoryError) { r.out.failed += "${f.name}: too large for this phone's memory, try a smaller size"
            } catch (e: Exception) { r.out.failed += "${f.name}: ${e.message}" }
            p.files++
        }
        return r
    }

    private fun one(src: File, o: Options, gone: (File) -> Unit): Long? {
        val b0 = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(src.path, b0)
        if (b0.outWidth <= 0) throw java.io.IOException("not a readable picture")
        val opt = BitmapFactory.Options()
        if (o.maxSide > 0) { var s = 1; while (maxOf(b0.outWidth, b0.outHeight) / (s * 2) >= o.maxSide) s *= 2; opt.inSampleSize = s }
        var b = BitmapFactory.decodeFile(src.path, opt) ?: throw java.io.IOException("couldn't be opened")
        val m = Matrix()
        val long = maxOf(b.width, b.height)
        if (o.maxSide in 1 until long) { val k = o.maxSide.toFloat() / long; m.postScale(k, k) }
        val turn = if (src.extension.lowercase().startsWith("jp")) try {
            when (ExifInterface(src.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) { 3 -> 180; 6 -> 90; 8 -> 270; else -> 0 }
        } catch (_: Exception) { 0 } else 0
        if (turn != 0) m.postRotate(turn.toFloat())
        if (!m.isIdentity) { val n = Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true); if (n !== b) { b.recycle(); b = n } }
        val tmp = File(src.parentFile, "${Ops.TMP}${System.nanoTime()}")
        try {
            @Suppress("DEPRECATION")
            val f = if (android.os.Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
            val ok = FileOutputStream(tmp).use { b.compress(f, o.quality, it) }
            b.recycle()
            if (!ok || tmp.length() == 0L) throw java.io.IOException("couldn't be converted")
            val saved = src.length() - tmp.length()
            if (o.skipBigger && saved <= 0) return null
            tmp.setLastModified(src.lastModified())
            val to = Ops.unique(src.parentFile!!, src.nameWithoutExtension + ".webp", false)
            if (!tmp.renameTo(to)) throw java.io.IOException("the WebP couldn't be saved")
            gone(src)
            return saved
        } finally { if (tmp.exists()) tmp.delete() }
    }
}
