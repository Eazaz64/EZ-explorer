package com.eazaz.ezexplorer

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** One row in a list. Size and time are filled in later, so big folders can show names first. */
class Entry(@JvmField val dir: String, @JvmField val name: String, @JvmField @Volatile var isDir: Boolean) {
    @JvmField @Volatile var size = -1L
    @JvmField @Volatile var time = 0L
    @JvmField @Volatile var known = false
    /** Extra line of text, used by the recycle bin, search and the storage analyzer. */
    @JvmField @Volatile var note: String? = null
    @JvmField @Volatile var share = -1f
    @JvmField var tag: Any? = null
    /** The real name of a locked item with a hidden name, once the vault is open. */
    @JvmField @Volatile var label: String? = null
    val shown: String get() = label ?: name
    val path: String get() = if (dir == "/") "/$name" else "$dir/$name"
    val file: File get() = File(dir, name)
    val hidden: Boolean get() = name.startsWith(".")
    val ext: String get() = if (isDir) "" else Kinds.extOf(name)

    fun stat() {
        try {
            val a = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
            isDir = a.isDirectory
            size = if (a.isDirectory) -1 else a.size()
            time = a.lastModifiedTime().toMillis()
        } catch (e: Exception) {
            // Broken link or no access: keep the guess.
        }
        known = true
    }
}

enum class FileKind { FOLDER, IMAGE, VIDEO, AUDIO, PDF, DOC, TEXT, ARCHIVE, APK, OTHER }

object Kinds {
    val image = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif")
    val video = setOf("mp4", "mkv", "avi", "mov", "webm", "3gp", "m4v", "ts", "flv", "wmv", "mpg", "mpeg")
    val audio = setOf("mp3", "m4a", "wav", "ogg", "opus", "flac", "aac", "amr", "wma", "mid")
    val doc = setOf("doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "rtf", "epub", "csv")
    val text = setOf("txt", "md", "log", "json", "xml", "html", "htm", "css", "js", "kt", "java", "py", "c", "cpp", "h",
        "sh", "ini", "cfg", "yml", "yaml", "srt", "sql", "gradle", "kts", "properties")
    val archive = setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "tgz")
    val apk = setOf("apk", "apks", "xapk", "apkm")
    private val other = setOf("iso", "stl", "dwg", "dxf", "bin", "dat", "db", "exe", "msi", "psd", "ai", "svg", "ttf", "otf",
        "torrent", "vcf", "ics", "enc", "crypt14", "crypt15", "nomedia", "tmp", "bak", "obb")

    fun extOf(name: String): String {
        val i = name.lastIndexOf('.')
        return if (i <= 0 || i == name.length - 1) "" else name.substring(i + 1).lowercase(Locale.ROOT)
    }

    fun of(isDir: Boolean, name: String): FileKind {
        if (isDir) return FileKind.FOLDER
        val e = extOf(name)
        return when {
            e in image -> FileKind.IMAGE
            e in video -> FileKind.VIDEO
            e in audio -> FileKind.AUDIO
            e == "pdf" -> FileKind.PDF
            e in doc -> FileKind.DOC
            e in text -> FileKind.TEXT
            e in archive -> FileKind.ARCHIVE
            e in apk -> FileKind.APK
            else -> FileKind.OTHER
        }
    }

    /** True when the name alone says "this is a file", so the first pass needs no disk check. */
    fun looksLikeFile(name: String): Boolean {
        val e = extOf(name)
        return e.isNotEmpty() && (of(false, name) != FileKind.OTHER || e in other)
    }
}

enum class SortKey { NAME, DATE, SIZE, TYPE }

data class Sort(val key: SortKey = SortKey.NAME, val desc: Boolean = false) {
    fun save() = "${key.name},$desc"
    companion object {
        fun load(s: String?): Sort? = try {
            s?.split(",")?.let { Sort(SortKey.valueOf(it[0]), it[1].toBoolean()) }
        } catch (e: Exception) { null }
    }
}

object Lister {
    const val BIN_DIR = ".EZExplorerBin"
    private val pool = Executors.newFixedThreadPool(4) { r -> Thread(r, "stat").apply { isDaemon = true } }

    /** Step 1: names only. Folders are told apart by a quick check on names without a known file type. */
    fun names(dir: String, showHidden: Boolean): ArrayList<Entry> {
        val names = File(dir).list() ?: throw IOException("This folder can't be opened")
        val out = ArrayList<Entry>(names.size)
        val unsure = ArrayList<Entry>()
        for (n in names) {
            if (n == BIN_DIR || (!showHidden && n.startsWith("."))) continue
            val e = Entry(dir, n, false)
            if (!Kinds.looksLikeFile(n)) unsure.add(e)
            out.add(e)
        }
        statAll(unsure) { false }
        return out
    }

    /** Step 2: size and date, four files at a time. */
    fun statAll(list: List<Entry>, stop: () -> Boolean) {
        val todo = list.filter { !it.known }
        if (todo.size < 40) { todo.forEach { it.stat() }; return }
        val part = maxOf(20, todo.size / 16)
        pool.invokeAll(todo.chunked(part).map { c -> Callable { for (e in c) { if (stop()) break; e.stat() } } })
    }

    fun sort(list: MutableList<Entry>, s: Sort) {
        val byName = Comparator<Entry> { a, b -> compareNames(a.name, b.name) }
        val key: Comparator<Entry> = when (s.key) {
            SortKey.NAME -> byName
            SortKey.DATE -> Comparator { a, b -> a.time.compareTo(b.time) }
            SortKey.SIZE -> Comparator { a, b -> a.size.compareTo(b.size) }
            SortKey.TYPE -> Comparator { a, b -> a.ext.compareTo(b.ext) }
        }
        val dir = if (s.desc) key.reversed() else key
        list.sortWith(Comparator<Entry> { a, b -> if (a.isDir == b.isDir) 0 else if (a.isDir) -1 else 1 }
            .thenComparing(dir).thenComparing(byName))
    }

    /** Ignores capital letters and puts "file 2" before "file 10". */
    fun compareNames(a: String, b: String): Int {
        var i = 0; var j = 0
        while (i < a.length && j < b.length) {
            val x = a[i]; val y = b[j]
            if (x in '0'..'9' && y in '0'..'9') {
                val si = i; val sj = j
                while (i < a.length && a[i] == '0') i++
                while (j < b.length && b[j] == '0') j++
                val ni = i; val nj = j
                while (i < a.length && a[i] in '0'..'9') i++
                while (j < b.length && b[j] in '0'..'9') j++
                if (i - ni != j - nj) return (i - ni) - (j - nj)
                for (k in 0 until i - ni) if (a[ni + k] != b[nj + k]) return a[ni + k] - b[nj + k]
                if ((i - si) != (j - sj)) return (i - si) - (j - sj)
            } else {
                val c = x.lowercaseChar() - y.lowercaseChar()
                if (c != 0) return c
                i++; j++
            }
        }
        val c = (a.length - i) - (b.length - j)
        return if (c != 0) c else a.compareTo(b)
    }
}

/** The "Select by" panel. */
data class Filter(
    val show: Int = 0,               // 0 all, 1 files, 2 folders
    val mode: Int = 0,               // 0 starts with, 1 contains, 2 ends with
    val text: String = "",
    val minBytes: Long = -1,
    val maxBytes: Long = -1,
    val formats: Set<String> = emptySet(),
    val olderDays: Int = 0,          // positive: older than, negative: newer than
) {
    val empty get() = show == 0 && text.isEmpty() && minBytes < 0 && maxBytes < 0 && formats.isEmpty() && olderDays == 0
    val needsStat get() = minBytes >= 0 || maxBytes >= 0 || olderDays != 0

    fun match(e: Entry, now: Long): Boolean {
        if (show == 1 && e.isDir || show == 2 && !e.isDir) return false
        if (text.isNotEmpty()) {
            val stem = if (e.isDir) e.name else e.name.removeSuffix("." + e.name.substringAfterLast('.', ""))
            val ok = when (mode) {
                0 -> e.name.startsWith(text, true)
                1 -> e.name.contains(text, true)
                else -> stem.endsWith(text, true) || e.name.endsWith(text, true)
            }
            if (!ok) return false
        }
        if (minBytes >= 0 || maxBytes >= 0) {
            if (e.isDir || e.size < 0) return false
            if (minBytes >= 0 && e.size < minBytes) return false
            if (maxBytes >= 0 && e.size > maxBytes) return false
        }
        if (formats.isNotEmpty() && (e.isDir || e.ext !in formats)) return false
        if (olderDays != 0) {
            if (e.time <= 0) return false
            val age = now - e.time
            val limit = Math.abs(olderDays) * 86_400_000L
            if (olderDays > 0 && age < limit || olderDays < 0 && age > limit) return false
        }
        return true
    }
}

object Fmt {
    fun size(b: Long): String {
        if (b < 0) return ""
        if (b < 1024) return "$b B"
        var v = b / 1024.0
        for (u in arrayOf("KB", "MB", "GB")) {
            if (v < 1024 || u == "GB") return String.format(Locale.US, if (v < 10 && u != "KB") "%.2f %s" else if (v < 100) "%.1f %s" else "%.0f %s", v, u)
            v /= 1024
        }
        return ""
    }

    fun ago(t: Long, now: Long): String {
        val m = (now - t) / 60_000
        fun p(n: Long, w: String) = "$n $w${if (n == 1L) "" else "s"} ago"
        return when {
            m < 1 -> "Just now"
            m < 60 -> p(m, "minute")
            m < 1440 -> p(m / 60, "hour")
            m < 1440 * 30 -> p(m / 1440, "day")
            m < 1440 * 365 -> p(m / 43_200, "month")
            else -> p(m / 525_600, "year")
        }
    }

    fun count(n: Int, one: String = "item") = "${String.format(Locale.US, "%,d", n)} $one${if (n == 1) "" else "s"}"

    fun left(ms: Long): String {
        val s = ms / 1000
        return when {
            s < 5 -> "Almost done"
            s < 60 -> "About $s sec left"
            s < 3600 -> "About ${(s + 30) / 60} min left"
            else -> "About ${s / 3600} h ${(s % 3600) / 60} min left"
        }
    }
}
