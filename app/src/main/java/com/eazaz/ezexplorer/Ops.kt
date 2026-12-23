package com.eazaz.ezexplorer

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.util.PriorityQueue
import java.util.concurrent.ConcurrentHashMap

class Cancelled : Exception()

enum class Work { COPY, MOVE, DELETE, SCAN, ZIP, EXTRACT, LOCK, CONVERT }

/** Shared between a running job and the loading box. */
class Progress(val work: Work, val title: String) {
    @Volatile var done = 0L
    @Volatile var total = 0L
    @Volatile var files = 0
    @Volatile var fileTotal = 0
    @Volatile var current = ""
    @Volatile var cancel = false
    @Volatile var finished = false
    val started = System.currentTimeMillis()
    fun check() { if (cancel) throw Cancelled() }
    /** 0..1, or -1 while the size of the job isn't known yet. */
    val part: Float get() = when {
        work == Work.SCAN || total <= 0 && fileTotal <= 0 -> -1f
        total > 0 -> (done.toFloat() / total).coerceIn(0f, 1f)
        fileTotal > 0 -> (files.toFloat() / fileTotal).coerceIn(0f, 1f)
        else -> -1f
    }
}

enum class Clash { REPLACE, KEEP, SKIP }

class Outcome {
    var ok = 0
    var skipped = 0
    val failed = ArrayList<String>()
    var cancelled = false
    /** An archive that still needs a password: null no, false not given, true wrong. */
    var need: Boolean? = null
    val touched = ArrayList<String>()
}

object Ops {
    private const val STEP = 4L * 1024 * 1024
    const val TMP = ".ez-copy-"

    fun exists(f: File) = Files.exists(f.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)
    private fun isLink(f: File) = Files.isSymbolicLink(f.toPath())
    private fun realDir(f: File) = f.isDirectory && !isLink(f)

    /** "photo.jpg" -> "photo (1).jpg" when the name is taken. */
    fun unique(dir: File, name: String, isDir: Boolean): File {
        var f = File(dir, name)
        if (!exists(f)) return f
        val dot = if (isDir) -1 else name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var n = 1
        while (exists(f)) f = File(dir, "$stem (${n++})$ext")
        return f
    }

    fun badName(n: String): String? = when {
        n.isBlank() -> "Type a name"
        n == "." || n == ".." -> "This name can't be used"
        n.any { it in "/\\:*?\"<>|" || it.code < 32 } -> "A name can't contain / \\ : * ? \" < > |"
        n.toByteArray().size > 255 -> "This name is too long"
        else -> null
    }

    fun rename(src: File, name: String): File {
        badName(name)?.let { throw IOException(it) }
        val to = File(src.parentFile, name)
        if (to.name == src.name) return src
        if (to.name.equals(src.name, true)) {     // phone storage ignores capital letters, so go through a spare name
            val mid = unique(src.parentFile!!, "$TMP${System.nanoTime()}", true)
            if (!src.renameTo(mid)) throw IOException("Couldn't rename ${src.name}")
            if (!mid.renameTo(to)) { mid.renameTo(src); throw IOException("Couldn't rename ${src.name}") }
            return to
        }
        if (exists(to)) throw IOException("\"$name\" already exists here")
        if (!src.renameTo(to)) throw IOException("Couldn't rename ${src.name}")
        return to
    }

    private fun measure(f: File, p: Progress) {
        p.check()
        if (realDir(f)) f.listFiles()?.forEach { measure(it, p) }
        else { p.total += f.length(); p.fileTotal++ }
    }

    private fun inside(child: File, parent: File): Boolean {
        val c = child.canonicalPath; val q = parent.canonicalPath
        return c == q || c.startsWith("$q/")
    }

    fun transfer(src: List<File>, dest: File, clash: Clash, move: Boolean, p: Progress): Outcome {
        val out = Outcome()
        val slow = ArrayList<Pair<File, File>>()
        try {
            if (!dest.isDirectory) throw IOException("The destination folder doesn't exist any more")
            for (s in src) {
                p.check()
                p.current = s.name
                try {
                    if (!exists(s)) throw IOException("not found")
                    if (realDir(s) && inside(dest, s)) throw IOException("a folder can't go inside itself")
                    val same = s.parentFile?.canonicalPath == dest.canonicalPath
                    if (same && move) { out.skipped++; continue }
                    var to = File(dest, s.name)
                    if (exists(to)) {
                        val how = if (same) Clash.KEEP else clash
                        if (how == Clash.SKIP) { out.skipped++; continue }
                        if (how == Clash.KEEP) to = unique(dest, s.name, s.isDirectory)
                    }
                    // Same storage: moving is only a rename, so it's instant at any size.
                    if (move && !exists(to) && s.renameTo(to)) { out.ok++; out.touched += to.path; continue }
                    slow += s to to
                } catch (e: IOException) { out.failed += "${s.name}: ${e.message}" }
            }
            slow.forEach { measure(it.first, p) }
            if (p.total > 0 && !move || move && slow.isNotEmpty()) {
                val free = dest.usableSpace
                if (free in 1 until p.total && !(move && sameVolume(slow, dest)))
                    throw IOException("Not enough space: needs ${Fmt.size(p.total)}, only ${Fmt.size(free)} free")
            }
            for ((s, to) in slow) {
                val before = out.failed.size
                put(s, to, move, p, out)
                if (out.failed.size == before) { out.ok++; out.touched += to.path }
            }
        } catch (e: Cancelled) { out.cancelled = true
        } catch (e: IOException) { out.failed += e.message ?: "Failed" }
        return out
    }

    private fun sameVolume(l: List<Pair<File, File>>, dest: File) = try {
        val d = Files.getFileStore(dest.toPath())
        l.all { Files.getFileStore(it.first.toPath()) == d }
    } catch (e: Exception) { false }

    /** Copies or moves one item. Folders with the same name are merged. */
    private fun put(s: File, to: File, move: Boolean, p: Progress, out: Outcome) {
        p.check()
        try {
            if (realDir(s)) {
                if (exists(to) && !to.isDirectory) throw IOException("a file with this name is in the way")
                if (!to.isDirectory && !to.mkdirs()) throw IOException("couldn't create the folder")
                val kids = s.listFiles() ?: throw IOException("can't be opened")
                val time = s.lastModified()
                for (k in kids) put(k, File(to, k.name), move, p, out)
                if (time > 0) to.setLastModified(time)
                if (move) s.delete()              // only works when empty, so nothing left behind is ever lost
                return
            }
            if (to.isDirectory) throw IOException("a folder with this name is in the way")
            p.current = s.name
            val len = s.length()
            if (move && s.renameTo(to)) { p.done += len; p.files++; return }
            copyFile(s, to, move, p)
            if (move && !s.delete()) throw IOException("copied, but the original couldn't be deleted")
            p.files++
        } catch (e: IOException) { out.failed += "${s.name}: ${e.message}" }
    }

    /** Writes to a spare name first, so a stopped copy never leaves a broken file or ruins an existing one. */
    private fun copyFile(s: File, to: File, sync: Boolean, p: Progress) {
        val tmp = File(to.parentFile, "$TMP${System.nanoTime()}")
        val start = p.done
        try {
            FileInputStream(s).use { i ->
                FileOutputStream(tmp).use { o ->
                    val a = i.channel; val b = o.channel
                    var pos = 0L
                    while (true) {
                        p.check()
                        val n = a.transferTo(pos, STEP, b)
                        if (n <= 0) break
                        pos += n
                        p.done = start + pos
                    }
                    if (sync) o.fd.sync()
                }
            }
            if (tmp.length() != s.length()) throw IOException("the copy didn't match the original")
            val t = s.lastModified()
            if (t > 0) tmp.setLastModified(t)
            if (!tmp.renameTo(to)) throw IOException("couldn't save the copy")
        } catch (e: IOException) {
            p.done = start + s.length()
            throw e
        } finally { if (tmp.exists()) tmp.delete() }
    }

    fun countFiles(f: File, p: Progress) {
        p.check()
        if (realDir(f)) f.listFiles()?.forEach { countFiles(it, p) }
        p.fileTotal++
    }

    fun erase(list: List<File>, p: Progress): Outcome {
        val out = Outcome()
        try {
            list.forEach { countFiles(it, p) }
            for (f in list) {
                if (eraseOne(f, p)) { out.ok++; out.touched += f.path } else out.failed += "${f.name}: couldn't be deleted"
            }
        } catch (e: Cancelled) { out.cancelled = true }
        return out
    }

    private fun eraseOne(f: File, p: Progress): Boolean {
        p.check()
        var ok = true
        if (realDir(f)) f.listFiles()?.forEach { if (!eraseOne(it, p)) ok = false }
        p.current = f.name
        ok = (f.delete() || !exists(f)) && ok
        p.files++
        return ok
    }
}

/** Deleted items wait here. Each storage has its own bin, so deleting is only a rename. */
object Bin {
    class Item(val box: File, val content: File, val from: String, val time: Long)

    fun put(f: File, volume: File) {
        val root = File(volume, Lister.BIN_DIR)
        if (!root.isDirectory && !root.mkdirs()) throw IOException("couldn't create the recycle bin")
        File(root, ".nomedia").createNewFile()
        var id = System.currentTimeMillis()
        while (!File(root, id.toString()).mkdir()) { id++; if (id > System.currentTimeMillis() + 100_000) throw IOException("recycle bin error") }
        val box = File(root, id.toString())
        val inner = File(box, "f")
        try {
            File(box, "info").writeText("${System.currentTimeMillis()}\n${f.path}")
            if (!inner.mkdir() || !f.renameTo(File(inner, f.name))) throw IOException("couldn't be moved to the recycle bin")
        } catch (e: IOException) {
            if (inner.list().isNullOrEmpty()) box.deleteRecursively()
            throw e
        }
    }

    fun list(volumes: List<File>): List<Item> = volumes.flatMap { v ->
        File(v, Lister.BIN_DIR).listFiles()?.filter { it.isDirectory }?.mapNotNull { box ->
            try {
                val info = File(box, "info").readText()
                val c = File(box, "f").listFiles()?.firstOrNull() ?: return@mapNotNull null
                Item(box, c, info.substringAfter('\n'), info.substringBefore('\n').toLong())
            } catch (e: Exception) { null }
        } ?: emptyList()
    }.sortedByDescending { it.time }

    fun restore(i: Item): File {
        val want = File(i.from)
        val dir = want.parentFile ?: throw IOException("unknown folder")
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("the original folder can't be created")
        val to = Ops.unique(dir, want.name, i.content.isDirectory)
        if (!i.content.renameTo(to)) throw IOException("couldn't be restored")
        i.box.deleteRecursively()
        return to
    }

    fun daysLeft(i: Item, keep: Int, now: Long) = (keep - (now - i.time) / 86_400_000L).toInt().coerceAtLeast(0)

    fun purge(volumes: List<File>, keep: Int, now: Long) = list(volumes)
        .filter { now - it.time > keep * 86_400_000L }.onEach { Ops.erase(listOf(it.box), Progress(Work.DELETE, "")) }.size
}

/** Folder sizes for the storage analyzer. One scan covers every folder, so going in and out is instant. */
object Sizes {
    class Dir(@JvmField var bytes: Long = 0, @JvmField var files: Int = 0)
    val dirs = ConcurrentHashMap<String, Dir>()
    @Volatile var root: String? = null
    @Volatile var biggest: List<Entry> = emptyList()

    fun scan(rootPath: String, p: Progress) {
        val map = HashMap<String, Dir>()
        val top = PriorityQueue<Entry>(256, compareBy { it.size })
        fun walk(f: File): Dir {
            p.check()
            val d = Dir()
            p.current = f.name
            for (n in f.list() ?: emptyArray()) {
                val e = Entry(f.path, n, false)
                e.stat()
                if (e.isDir && !java.nio.file.Files.isSymbolicLink(e.file.toPath())) {
                    val k = walk(e.file)
                    d.bytes += k.bytes; d.files += k.files
                } else if (!e.isDir) {
                    val s = maxOf(0, e.size)
                    d.bytes += s; d.files++
                    p.files++; p.done += s
                    if (n != "info" || !f.path.contains(Lister.BIN_DIR)) {
                        if (top.size < 200) top.add(e) else if (s > top.peek()!!.size) { top.poll(); top.add(e) }
                    }
                }
            }
            map[f.path] = d
            return d
        }
        walk(File(rootPath))
        dirs.clear(); dirs.putAll(map)
        biggest = top.filter { !it.path.contains("/${Lister.BIN_DIR}/") }.sortedByDescending { it.size }
        root = rootPath
    }

    /** Adds up one folder. Used for "sort by size" in normal folders. */
    fun of(f: File, stop: () -> Boolean): Long {
        var sum = 0L
        val todo = ArrayDeque(listOf(f.path))
        while (todo.isNotEmpty() && !stop()) {
            val d = todo.removeLast()
            for (n in File(d).list() ?: continue) {
                val e = Entry(d, n, false); e.stat()
                if (e.isDir) { if (!java.nio.file.Files.isSymbolicLink(e.file.toPath())) todo.addLast(e.path) } else sum += maxOf(0, e.size)
            }
        }
        return sum
    }
    val quick = ConcurrentHashMap<String, Long>()

    /** Puts a new or moved item into the numbers. */
    fun add(path: String) {
        if (root == null || !path.startsWith("$root/")) return
        val found = ArrayList<Entry>()
        fun walk(d: String): Dir {
            val r = Dir()
            for (n in File(d).list() ?: emptyArray()) {
                val e = Entry(d, n, false); e.stat()
                if (e.isDir) walk(e.path).let { r.bytes += it.bytes; r.files += it.files } else { r.bytes += maxOf(0, e.size); r.files++; found += e }
            }
            dirs[d] = r; return r
        }
        val f = File(path)
        val r = if (f.isDirectory) walk(path) else { val e = Entry(f.parent!!, f.name, false); e.stat(); found += e; Dir(maxOf(0, e.size), 1) }
        var q = f.parentFile
        while (q != null) { dirs[q.path]?.let { it.bytes += r.bytes; it.files += r.files }; q = q.parentFile }
        biggest = (biggest + found).distinctBy { it.path }.sortedByDescending { it.size }.take(200)
    }

    /** Keeps the numbers right after a delete without scanning again. */
    fun forget(path: String, fileSize: Long) {
        val gone = dirs[path]
        val b = gone?.bytes ?: maxOf(0, fileSize)
        val n = gone?.files ?: 1
        var q = File(path).parentFile
        while (q != null) { dirs[q.path]?.let { it.bytes -= b; it.files -= n }; q = q.parentFile }
        dirs.keys.filter { it == path || it.startsWith("$path/") }.forEach { dirs.remove(it) }
        biggest = biggest.filter { it.path != path && !it.path.startsWith("$path/") }
    }
}
