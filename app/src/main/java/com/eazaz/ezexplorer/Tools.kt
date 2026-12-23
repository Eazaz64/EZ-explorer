package com.eazaz.ezexplorer

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.MessageDigest
import kotlin.random.Random

/** Finds files with exactly the same content: first by size, then a quick look, then the whole file. */
object Dups {
    @Volatile var ready = false
    @Volatile var groups: List<List<Entry>> = emptyList()

    fun scan(roots: List<File>, hidden: Boolean, p: Progress) {
        val all = ArrayList<Entry>()
        fun walk(d: File) {
            p.check(); p.current = d.name
            for (n in d.list() ?: return) {
                if (n == Lister.BIN_DIR || !hidden && n.startsWith(".")) continue
                val e = Entry(d.path, n, false); e.stat()
                if (java.nio.file.Files.isSymbolicLink(e.file.toPath())) continue
                if (e.isDir) walk(e.file) else if (e.size > 0) { all += e; p.files++ }
            }
        }
        roots.forEach { walk(it) }
        fun split(l: List<List<Entry>>, key: (Entry) -> String?): List<List<Entry>> = l.flatMap { g ->
            g.groupBy { p.check(); p.current = it.name; key(it) }.filter { it.key != null && it.value.size > 1 }.values }
        val sized = all.groupBy { it.size }.values.filter { it.size > 1 }
        val quick = split(sized) { hash(it.file, 64 * 1024, p) }
        val same = quick.filter { it[0].size <= 64 * 1024 } + split(quick.filter { it[0].size > 64 * 1024 }) { hash(it.file, Long.MAX_VALUE, p) }
        groups = same.map { g -> g.sortedBy { it.time } }.sortedByDescending { it[0].size * (it.size - 1) }
        ready = true
    }
    private fun hash(f: File, max: Long, p: Progress): String? = try {
        val d = MessageDigest.getInstance("SHA-256"); val b = ByteArray(256 * 1024); var left = max
        FileInputStream(f).use { i -> while (left > 0) { p.check(); val n = i.read(b, 0, minOf(b.size.toLong(), left).toInt()); if (n < 0) break; d.update(b, 0, n); left -= n; p.done += n } }
        java.math.BigInteger(1, d.digest()).toString(16)
    } catch (e: IOException) { null }
}

object Renamer {
    /** "Trip_###" gives Trip_001, Trip_002… The file type always stays. */
    fun pattern(files: List<File>, pattern: String, start: Int): List<Pair<File, String>> {
        val m = Regex("#+").find(pattern)
        return files.mapIndexed { i, f ->
            val n = (start + i).toString()
            val s = if (m == null) (if (files.size == 1) pattern else "${pattern}_$n") else pattern.replaceRange(m.range, n.padStart(m.value.length, '0'))
            f to s + ext(f)
        }
    }
    fun replace(files: List<File>, find: String, with: String): List<Pair<File, String>> = files.map { f ->
        val e = ext(f); f to if (find.isEmpty()) f.name else f.name.removeSuffix(e).replace(find, with, true) + e }
    private fun ext(f: File) = if (f.isDirectory) "" else f.name.lastIndexOf('.').let { if (it > 0) f.name.substring(it) else "" }

    fun problem(plan: List<Pair<File, String>>): String? {
        plan.forEach { (_, n) -> Ops.badName(n)?.let { return it } }
        val seen = HashSet<String>(); val mine = plan.mapTo(HashSet()) { it.first.path.lowercase() }
        for ((f, n) in plan) {
            val to = File(f.parentFile, n)
            if (!seen.add(to.path.lowercase())) return "Two files would get the name \"$n\""
            if (to.path.lowercase() !in mine && Ops.exists(to)) return "\"$n\" already exists here"
        }
        return if (plan.all { it.first.name == it.second }) "Nothing would change" else null
    }
    /** Goes through spare names first, so swapping names (1 to 2, 2 to 3) works. */
    fun apply(plan: List<Pair<File, String>>, p: Progress): Outcome {
        val o = Outcome(); val todo = plan.filter { it.first.name != it.second }
        p.fileTotal = todo.size
        val mid = todo.mapIndexed { i, (f, n) -> val t = File(f.parentFile, "${Ops.TMP}${System.nanoTime()}-$i"); Triple(f, t, File(f.parentFile, n)) to f.renameTo(t) }
        for ((x, ok) in mid) {
            val (f, t, to) = x
            p.current = f.name; p.files++
            if (!ok) o.failed += "${f.name}: couldn't be renamed"
            else if (!Ops.exists(to) && t.renameTo(to)) { o.ok++; o.touched += to.path } else { t.renameTo(f); o.failed += "${f.name}: couldn't be renamed" }
        }
        return o
    }
}

/** From Photo Thinner: picks random photos in each folder. What the preview shows is exactly what goes. */
object Thinner {
    enum class Amount { PERCENT, NUMBER, KEEP }
    class Pick(val dir: File, val total: Int, val files: List<File>)

    fun folders(root: File, look: Int): List<File> = when (look) {        // 0 subfolders, 1 all levels, 2 this one only
        2 -> listOf(root)
        0 -> root.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }?.sortedBy { it.name.lowercase() } ?: emptyList()
        else -> root.walkTopDown().onEnter { it == root || !it.name.startsWith(".") }.filter { it.isDirectory }.toList()
    }
    fun pick(root: File, look: Int, types: Set<String>, how: Amount, n: Int): List<Pick> = folders(root, look).mapNotNull { d ->
        val f = d.listFiles()?.filter { it.isFile && Kinds.extOf(it.name) in types } ?: return@mapNotNull null
        val k = when (how) { Amount.PERCENT -> f.size * n.coerceIn(0, 100) / 100; Amount.NUMBER -> minOf(n, f.size); Amount.KEEP -> maxOf(0, f.size - n) }
        if (k == 0) null else Pick(d, f.size, f.shuffled(Random).take(k).sortedBy { it.name.lowercase() })
    }
}
