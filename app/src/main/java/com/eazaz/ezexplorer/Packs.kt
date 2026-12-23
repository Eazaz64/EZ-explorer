package com.eazaz.ezexplorer

import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.exception.ZipException
import net.lingala.zip4j.io.outputstream.ZipOutputStream
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.CompressionLevel
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod
import net.sf.sevenzipjbinding.ArchiveFormat
import net.sf.sevenzipjbinding.ExtractAskMode
import net.sf.sevenzipjbinding.ExtractOperationResult
import net.sf.sevenzipjbinding.IArchiveExtractCallback
import net.sf.sevenzipjbinding.IArchiveOpenCallback
import net.sf.sevenzipjbinding.IArchiveOpenVolumeCallback
import net.sf.sevenzipjbinding.ICryptoGetTextPassword
import net.sf.sevenzipjbinding.IInStream
import net.sf.sevenzipjbinding.ISequentialOutStream
import net.sf.sevenzipjbinding.PropID
import net.sf.sevenzipjbinding.SevenZip
import net.sf.sevenzipjbinding.SevenZipException
import net.sf.sevenzipjbinding.impl.RandomAccessFileInStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile

class NeedPassword(wrong: Boolean) : IOException(if (wrong) "Wrong password" else "This archive needs a password")

object Packs {
    val open = Kinds.archive + setOf("tbz2", "txz", "cab", "arj", "lzh", "iso", "001")
    /** Photo Thinner wrote this into its zips. EZ Explorer keeps it, so old zips still go back to the right folder. */
    private const val TAG = "PhotoThinner:"
    private val packed = Kinds.image + Kinds.video + Kinds.audio + Kinds.archive + Kinds.apk + setOf("docx", "xlsx", "pptx", "epub")
    private val laterPart = Regex(".*\\.part0*([2-9]|[1-9]\\d+)\\.rar$", RegexOption.IGNORE_CASE)

    fun canOpen(name: String) = Kinds.extOf(name) in open && !laterPart.matches(name)

    class Job(val zip: File, val comment: String?, val items: List<Pair<File, String>>)

    private fun walk(f: File, name: String, out: MutableList<Pair<File, String>>) {
        if (java.nio.file.Files.isSymbolicLink(f.toPath())) return
        out += f to name
        if (f.isDirectory) f.listFiles()?.sortedBy { it.name.lowercase() }?.forEach { walk(it, "$name/${it.name}", out) }
    }
    fun one(items: List<File>, zip: File) = Job(zip, null, ArrayList<Pair<File, String>>().also { l -> items.forEach { walk(it, it.name, l) } })

    /** One zip for every folder (and every folder inside it), holding only that folder's own files. */
    fun perFolder(folders: List<File>, outDir: File): List<Job> {
        val jobs = ArrayList<Job>(); val used = HashSet<String>()
        fun go(d: File, rel: String) {
            val kids = d.listFiles()?.sortedBy { it.name.lowercase() } ?: return
            val own = kids.filter { it.isFile }
            if (own.isNotEmpty()) {
                val base = rel.replace('/', '_'); var n = base; var i = 2
                while (!used.add(n.lowercase()) || File(outDir, "$n.zip").exists()) n = "$base (${i++})"
                jobs += Job(File(outDir, "$n.zip"), TAG + rel, own.map { it to it.name })
            }
            kids.filter { it.isDirectory && !it.name.startsWith(".") }.forEach { go(it, "$rel/${it.name}") }
        }
        folders.forEach { go(it, it.name) }
        return jobs
    }

    fun zip(job: Job, password: CharArray?, p: Progress) {
        val tmp = File(job.zip.parentFile, "${Ops.TMP}${System.nanoTime()}.zip")
        try {
            job.zip.parentFile?.mkdirs()
            val buf = ByteArray(256 * 1024)
            ZipOutputStream(FileOutputStream(tmp).buffered(1 shl 18), password).use { z ->
                job.comment?.let { z.setComment(it) }
                for ((f, name) in job.items) {
                    p.check()
                    p.current = f.name
                    val dir = f.isDirectory
                    z.putNextEntry(ZipParameters().apply {
                        fileNameInZip = if (dir) "$name/" else name
                        compressionMethod = if (dir || Kinds.extOf(f.name) in packed) CompressionMethod.STORE else CompressionMethod.DEFLATE
                        compressionLevel = CompressionLevel.FAST
                        if (!dir) entrySize = f.length()
                        lastModifiedFileTime = f.lastModified()
                        if (password != null && !dir) { isEncryptFiles = true; encryptionMethod = EncryptionMethod.AES; aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256 }
                    })
                    if (!dir) { FileInputStream(f).use { i -> while (true) { p.check(); val n = i.read(buf); if (n < 0) break; z.write(buf, 0, n); p.done += n } }; p.files++ }
                    z.closeEntry()
                }
            }
            // Open the finished zip and make sure every file is inside at full size.
            val inside = ZipFile(tmp).use { z -> z.fileHeaders.associate { it.fileName to it.uncompressedSize } }
            for ((f, name) in job.items) if (f.isFile && inside[name] != f.length()) throw IOException("the check failed for ${f.name}")
            if (!tmp.renameTo(job.zip)) throw IOException("couldn't save the zip")
        } catch (e: ZipException) { throw IOException(e.message)
        } finally { if (tmp.exists()) tmp.delete() }
    }

    private fun stem(n: String) = n.replace(Regex("(\\.part0*1)?\\.(tar\\.)?[A-Za-z0-9]+$"), "").ifEmpty { n }

    /** Blocks names like "../" that try to write outside the chosen folder. */
    private fun safe(base: File, name: String): File? {
        val c = name.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
        if (c.isEmpty() || c.any { it == ".." }) return null
        return File(base, c.joinToString("/") { s -> s.map { if (it in ":*?\"<>|" || it.code < 32) '_' else it }.joinToString("") })
    }

    /** Unpacks into a new folder named after the archive. Returns that folder. */
    fun extract(a: File, dest: File, password: CharArray?, p: Progress): File {
        p.current = a.name
        val zip = Kinds.extOf(a.name).let { it == "zip" } && ZipFile(a).use { it.isValidZipFile && !it.isSplitArchive }
        val home = if (zip) ZipFile(a).use { try { it.comment } catch (e: ZipException) { null } }?.takeIf { it.startsWith(TAG) }?.removePrefix(TAG)?.trim() else null
        val out = if (home != null) (if (home.isEmpty()) dest else safe(dest, home) ?: dest) else Ops.unique(dest, stem(a.name), true)
        val fresh = !out.exists()
        try {
            if (zip) unzip(a, out, password, p) else unseven(a, out, password, p)
            out.mkdirs()
            // .tar.gz and friends hold a single .tar, so unpack that too.
            val only = out.listFiles()?.singleOrNull()
            if (fresh && only != null && only.isFile && only.name.endsWith(".tar", true)) { unseven(only, out, null, p); only.delete() }
            return out
        } catch (e: Throwable) {
            if (fresh && out.exists()) out.deleteRecursively()
            throw e
        }
    }

    private fun target(t: File, size: Long): File? = if (!t.exists()) t else if (t.length() == size) null else Ops.unique(t.parentFile!!, t.name, false)

    private fun unzip(a: File, out: File, password: CharArray?, p: Progress) {
        try {
            ZipFile(a, password).use { z ->
                if (z.isEncrypted && password == null) throw NeedPassword(false)
                val buf = ByteArray(256 * 1024)
                val all = z.fileHeaders
                p.total += all.sumOf { maxOf(0, it.uncompressedSize) }
                for (h in all) {
                    p.check()
                    val t = safe(out, h.fileName) ?: continue
                    if (h.isDirectory) { t.mkdirs(); continue }
                    p.current = t.name; t.parentFile?.mkdirs()
                    val to = target(t, h.uncompressedSize)
                    if (to == null) { p.done += h.uncompressedSize; continue }
                    var ok = false
                    try {
                        z.getInputStream(h).use { i -> FileOutputStream(to).use { o -> while (true) { p.check(); val n = i.read(buf); if (n < 0) break; o.write(buf, 0, n); p.done += n } } }
                        ok = true
                    } finally { if (!ok) to.delete() }
                    val time = h.lastModifiedTimeEpoch
                    if (time > 0) to.setLastModified(time)
                    p.files++
                }
            }
        } catch (e: ZipException) {
            throw if (e.type == ZipException.Type.WRONG_PASSWORD) NeedPassword(password != null) else IOException(e.message)
        }
    }

    // ---- RAR (old and new), 7z, tar and others, through the 7-Zip engine

    private class Opener(val first: File, val pw: CharArray?) : IArchiveOpenCallback, IArchiveOpenVolumeCallback, ICryptoGetTextPassword {
        val files = ArrayList<RandomAccessFile>()
        var asked = false
        private var last = first.name
        override fun setTotal(f: Long?, b: Long?) {}
        override fun setCompleted(f: Long?, b: Long?) {}
        override fun cryptoGetTextPassword(): String { asked = true; return pw?.concatToString() ?: "" }
        override fun getProperty(id: PropID?): Any? = if (id == PropID.NAME) last else null
        override fun getStream(name: String?): IInStream? {
            val f = File(first.parentFile, name?.substringAfterLast('/') ?: return null)
            if (!f.isFile) return null
            last = f.name
            return RandomAccessFileInStream(RandomAccessFile(f, "r").also { files += it })
        }
    }

    private fun unseven(a: File, out: File, password: CharArray?, p: Progress) {
        val op = Opener(a, password)
        try {
            val ar = try { SevenZip.openInArchive(null as ArchiveFormat?, op.getStream(a.name)!!, op) } catch (e: SevenZipException) {
                throw if (op.asked) NeedPassword(password != null) else IOException("This archive is damaged or its type isn't supported")
            }
            ar.use { z ->
                val base = p.total; val before = p.done
                var error: Throwable? = null; var asked = false; var current: FileOutputStream? = null; var file: File? = null; var time: java.util.Date? = null
                z.extract(null, false, object : IArchiveExtractCallback, ICryptoGetTextPassword {
                    override fun cryptoGetTextPassword(): String { asked = true; if (password == null) throw SevenZipException("password"); return password.concatToString() }
                    override fun setTotal(t: Long) { p.total = base + t }
                    override fun setCompleted(c: Long) { p.done = before + c }
                    override fun getStream(i: Int, mode: ExtractAskMode?): ISequentialOutStream? {
                        file = null; current = null
                        if (mode != ExtractAskMode.EXTRACT) return null
                        val name = z.getStringProperty(i, PropID.PATH)?.ifEmpty { null } ?: stem(a.name)
                        val t = safe(out, name) ?: return null
                        if (z.getProperty(i, PropID.IS_FOLDER) == true) { t.mkdirs(); return null }
                        t.parentFile?.mkdirs(); p.current = t.name
                        time = z.getProperty(i, PropID.LAST_MODIFICATION_TIME) as? java.util.Date
                        val f = Ops.unique(t.parentFile!!, t.name, false)
                        val s = FileOutputStream(f); file = f; current = s
                        return ISequentialOutStream { d -> if (p.cancel) throw SevenZipException("cancelled"); s.write(d); d.size }
                    }
                    override fun prepareOperation(m: ExtractAskMode?) {}
                    override fun setOperationResult(r: ExtractOperationResult?) {
                        current?.close(); current = null
                        val f = file ?: return
                        if (r == ExtractOperationResult.OK) { time?.let { f.setLastModified(it.time) }; p.files++ }
                        else { f.delete(); if (error == null) error = if (asked || r == ExtractOperationResult.WRONG_PASSWORD) NeedPassword(password != null) else IOException("${f.name} is damaged in this archive") }
                    }
                })
                error?.let { throw it }
                if (asked && password == null) throw NeedPassword(false)
            }
        } catch (e: SevenZipException) {
            if (p.cancel) throw Cancelled()
            throw if (op.asked || e.message?.contains("password") == true) NeedPassword(password != null) else IOException("This archive couldn't be unpacked")
        } finally { op.files.forEach { try { it.close() } catch (_: IOException) {} } }
    }
}
