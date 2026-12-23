package com.eazaz.ezexplorer

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class WrongPassword : IOException("Wrong password")

/**
 * Hide and Encrypt. Every file gets its own random key (AES-256-GCM, 64 KB blocks), and that key is locked with your
 * master password. Everything needed except the password is inside the file, so it still opens after a reinstall.
 *
 * File: "EZX1" | iterations | salt 16 | nonce 12 | locked file key 48 | details length | details | blocks
 */
object Vault {
    const val EXT = ".enc"
    private const val NAME_FILE = ".ezname"
    private const val MAGIC = 0x455A5831
    private const val BLOCK = 64 * 1024
    private const val TAG = 16
    var iterations = 210_000
    private val rnd = SecureRandom()
    private val keys = ConcurrentHashMap<String, SecretKeySpec>()
    @Volatile private var password: CharArray? = null
    @Volatile private var salt = ByteArray(0)

    val unlocked get() = password != null
    fun lock() { password = null; keys.clear() }

    private fun derive(pw: CharArray, s: ByteArray, n: Int) = SecretKeySpec(
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(pw, s, n, 256)).encoded, "AES")
    private fun id(s: ByteArray, n: Int) = Base64.getEncoder().encodeToString(s) + n
    private fun key(s: ByteArray, n: Int): SecretKeySpec {
        val pw = password ?: throw WrongPassword()
        return keys.getOrPut(id(s, n)) { derive(pw, s, n) }
    }
    private fun gcm(mode: Int, k: SecretKeySpec, nonce: ByteArray, data: ByteArray, len: Int = data.size): ByteArray = try {
        Cipher.getInstance("AES/GCM/NoPadding").run { init(mode, k, GCMParameterSpec(128, nonce)); doFinal(data, 0, len) }
    } catch (e: AEADBadTagException) { throw WrongPassword() }
    private fun nonce(i: Long) = ByteBuffer.allocate(12).putInt(0).putLong(i).array()
    private fun random(n: Int) = ByteArray(n).also { rnd.nextBytes(it) }

    /** Makes a new master password. The returned text is saved and only helps to check the password later. */
    fun create(pw: CharArray): String {
        val s = random(16); val n = random(12)
        val k = derive(pw, s, iterations)
        val box = gcm(Cipher.ENCRYPT_MODE, k, n, "EZ Explorer".toByteArray())
        password = pw; salt = s; keys.clear(); keys[id(s, iterations)] = k
        val b = Base64.getEncoder()
        return listOf(iterations.toString(), b.encodeToString(s), b.encodeToString(n), b.encodeToString(box)).joinToString(":")
    }
    fun unlock(pw: CharArray, saved: String): Boolean = try {
        val p = saved.split(":"); val b = Base64.getDecoder()
        val s = b.decode(p[1]); val k = derive(pw, s, p[0].toInt())
        gcm(Cipher.DECRYPT_MODE, k, b.decode(p[2]), b.decode(p[3]))
        password = pw; salt = s; iterations = p[0].toInt(); keys.clear(); keys[id(s, iterations)] = k
        true
    } catch (e: WrongPassword) { false }

    fun isLocked(f: File): Boolean = if (f.isDirectory) File(f, NAME_FILE).exists() || f.list()?.any { it.endsWith(EXT) } == true
        else f.name.endsWith(EXT) && f.length() > 80 && try { DataInputStream(FileInputStream(f)).use { it.readInt() == MAGIC } } catch (e: IOException) { false }

    /** Reads any part of a locked file, so videos can play and jump without ever saving an open copy. */
    class Reader(val file: File) : Closeable {
        private val f = RandomAccessFile(file, "r")
        private val key: SecretKeySpec
        private val start: Long
        val name: String; val size: Long; val time: Long
        private var at = -1L
        private var block = ByteArray(0)
        init {
            try {
                if (f.length() < 88 || f.readInt() != MAGIC) throw IOException("This isn't a file locked by EZ Explorer")
                val n = f.readInt(); if (n !in 1000..10_000_000) throw IOException("This file is damaged")
                fun take(k: Int) = ByteArray(k).also { f.readFully(it) }
                val s = take(16); val nc = take(12); val box = take(48)
                key = SecretKeySpec(gcm(Cipher.DECRYPT_MODE, key(s, n), nc, box), "AES")
                val m = f.readInt(); if (m !in 1..5000) throw IOException("This file is damaged")
                val d = DataInputStream(gcm(Cipher.DECRYPT_MODE, key, nonce(-1), take(m)).inputStream())
                name = d.readUTF(); size = d.readLong(); time = d.readLong()
                start = f.filePointer
                val blocks = (size + BLOCK - 1) / BLOCK
                if (f.length() != start + size + blocks * TAG) throw IOException("This file is damaged or incomplete")
            } catch (e: Throwable) { f.close(); throw e }
        }
        @Synchronized fun read(pos: Long, out: ByteArray, len: Int): Int {
            if (pos >= size) return 0
            var done = 0
            while (done < len && pos + done < size) {
                val b = (pos + done) / BLOCK
                if (b != at) {
                    val n = minOf(BLOCK.toLong(), size - b * BLOCK).toInt() + TAG
                    val raw = ByteArray(n)
                    f.seek(start + b * (BLOCK + TAG)); f.readFully(raw)
                    block = try { gcm(Cipher.DECRYPT_MODE, key, nonce(b), raw) } catch (e: WrongPassword) { throw IOException("This file is damaged") }
                    at = b
                }
                val o = ((pos + done) - b * BLOCK).toInt()
                val n = minOf(len - done, block.size - o)
                System.arraycopy(block, o, out, done, n); done += n
            }
            return done
        }
        override fun close() = f.close()
    }

    fun nameOf(f: File): String = Reader(f).use { it.name }
    fun folderName(f: File): String? = File(f, NAME_FILE).let { if (it.exists()) nameOf(it) else null }

    private fun writeLocked(src: File?, name: String, to: File, p: Progress?) {
        val tmp = File(to.parentFile, "${Ops.TMP}${System.nanoTime()}")
        try {
            val size = src?.length() ?: 0
            FileOutputStream(tmp).use { fo ->
                val o = DataOutputStream(fo.buffered(BLOCK * 2))
                val raw = random(32); val fileKey = SecretKeySpec(raw, "AES"); val nc = random(12)
                o.writeInt(MAGIC); o.writeInt(iterations); o.write(salt); o.write(nc)
                o.write(gcm(Cipher.ENCRYPT_MODE, key(salt, iterations), nc, raw))
                val m = ByteArrayOutputStream().also { b -> DataOutputStream(b).run { writeUTF(name); writeLong(size); writeLong(src?.lastModified() ?: 0) } }.toByteArray()
                val mm = gcm(Cipher.ENCRYPT_MODE, fileKey, nonce(-1), m)
                o.writeInt(mm.size); o.write(mm)
                if (src != null) FileInputStream(src).use { i ->
                    val buf = ByteArray(BLOCK); var n = 0L; var left = size
                    while (left > 0) {
                        p?.check()
                        val want = minOf(BLOCK.toLong(), left).toInt(); var got = 0
                        while (got < want) { val r = i.read(buf, got, want - got); if (r < 0) throw IOException("the file changed while it was being read"); got += r }
                        o.write(gcm(Cipher.ENCRYPT_MODE, fileKey, nonce(n++), buf, want)); left -= want
                        p?.let { it.done += want / 2 }
                    }
                }
                o.flush(); fo.fd.sync()
            }
            // Read the locked copy back and compare it with the original before anything is deleted.
            Reader(tmp).use { r ->
                if (r.name != name) throw IOException("the check failed")
                if (src != null) FileInputStream(src).use { i ->
                    val a = ByteArray(BLOCK); val b = ByteArray(BLOCK); var pos = 0L
                    while (pos < size) {
                        p?.check()
                        val n = r.read(pos, a, BLOCK); var got = 0
                        while (got < n) { val x = i.read(b, got, n - got); if (x < 0) break; got += x }
                        if (got != n) throw IOException("the check failed")
                        for (k in 0 until n) if (a[k] != b[k]) throw IOException("the check failed")
                        pos += n; p?.let { it.done += n / 2 }
                    }
                }
            }
            if (Ops.exists(to) || !tmp.renameTo(to)) throw IOException("couldn't save the locked file")
        } finally { if (tmp.exists()) tmp.delete() }
    }

    private fun scrambled(): String { val c = "abcdefghijkmnpqrstuvwxyz23456789"; return (1..14).map { c[rnd.nextInt(c.length)] }.joinToString("") }

    /** dot = Hide (adds a dot in front), scramble = also lock the name. Returns the new file. */
    fun lockItem(f: File, dot: Boolean, scramble: Boolean, p: Progress): File {
        p.check(); p.current = f.name
        val front = if (dot) "." else ""
        if (f.isDirectory) {
            f.listFiles()?.forEach { if (!it.name.endsWith(EXT) && it.name != NAME_FILE) lockItem(it, false, scramble, p) }
            if (!dot && !scramble || File(f, NAME_FILE).exists()) return f
            val to = Ops.unique(f.parentFile!!, front + if (scramble) scrambled() else f.name, true)
            writeLocked(null, f.name, File(f, NAME_FILE), null)
            if (!f.renameTo(to)) { File(f, NAME_FILE).delete(); throw IOException("couldn't rename the folder") }
            return to
        }
        if (f.name.endsWith(EXT) && isLocked(f)) return f
        val to = Ops.unique(f.parentFile!!, front + (if (scramble) scrambled() else f.name) + EXT, false)
        writeLocked(f, f.name, to, p)
        if (!f.delete()) { to.delete(); throw IOException("the original couldn't be removed") }
        p.files++
        return to
    }

    fun unlockItem(f: File, p: Progress): File {
        p.check(); p.current = f.name
        if (f.isDirectory) {
            f.listFiles()?.forEach { if (it.isDirectory || it.name.endsWith(EXT) && isLocked(it)) unlockItem(it, p) }
            val real = folderName(f) ?: return f
            val to = Ops.unique(f.parentFile!!, real, true)
            if (!f.renameTo(to)) throw IOException("couldn't rename the folder")
            File(to, NAME_FILE).delete()
            return to
        }
        val tmp = File(f.parentFile, "${Ops.TMP}${System.nanoTime()}")
        try {
            val to: File
            Reader(f).use { r ->
                FileOutputStream(tmp).use { o ->
                    val b = ByteArray(BLOCK); var pos = 0L
                    while (pos < r.size) { p.check(); val n = r.read(pos, b, BLOCK); o.write(b, 0, n); pos += n; p.done += n }
                    o.fd.sync()
                }
                if (tmp.length() != r.size) throw IOException("couldn't be written")
                if (r.time > 0) tmp.setLastModified(r.time)
                to = Ops.unique(f.parentFile!!, r.name, false)
            }
            if (!tmp.renameTo(to)) throw IOException("couldn't be saved")
            f.delete(); p.files++
            return to
        } finally { if (tmp.exists()) tmp.delete() }
    }
}
