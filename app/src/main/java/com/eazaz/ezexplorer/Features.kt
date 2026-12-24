package com.eazaz.ezexplorer

import android.app.Dialog
import android.content.Intent
import android.graphics.Color
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// ---------------------------------------------------------------- helpers

private fun MainActivity.note(s: String, color: Int = C.sub) = label(s, 14, false, color).apply { setLineSpacing(0f, 1.25f) }

/** Removes a file to the recycle bin of its own storage. */
private fun toBin(f: File) = Bin.put(f, File(Vols.of(f.path)?.first ?: throw IOException("unknown storage")))
private fun discard(f: File, bin: Boolean) { if (bin) toBin(f) else if (!f.deleteRecursively()) throw IOException("the original couldn't be deleted") }
private fun bytes(f: File): Long = if (f.isDirectory) Sizes.of(f) { false } else f.length()

/** Choose a folder by walking through folders. */
fun MainActivity.pickFolder(start: String, done: (String) -> Unit): Dialog = box("Choose a folder", true) { d ->
    val where = put(label("", 14, true, C.accent), b = 8)
    val list = column(); put(android.widget.ScrollView(context).apply { addView(list) }, h = 340)
    var at = start
    fun draw() {
        where.text = at.replace(Vols.main, "Storage").replace("/", " / ").trim(' ', '/')
        list.removeAllViews()
        val up = File(at).parent
        if (Vols.all.none { it.first == at } && up != null) list.put(menuRow(R.drawable.ic_back, "Back") { at = up; draw() }, h = 46)
        else Vols.all.filter { it.first != at }.forEach { v -> list.put(menuRow(R.drawable.ic_sd, v.second) { at = v.first; draw() }, h = 46) }
        io.execute {
            val here = at
            val l = try { Lister.names(here, false).filter { it.isDir }.toMutableList().also { Lister.sort(it, Sort()) } } catch (e: Exception) { emptyList() }
            main.post { if (here == at) l.take(500).forEach { e -> list.put(menuRow(R.drawable.ic_folder, e.name) { at = e.path; draw() }, h = 46) } }
        }
    }
    draw()
    buttons(button("Cancel", C.soft, C.text) { d.dismiss() }, button("Use this folder") { d.dismiss(); done(at) })
}

private fun LinearLayout.folderBox(act: MainActivity, start: String, change: (String) -> Unit) {
    fun nice(p: String) = p.replace(Vols.main, "Storage").replace("/", " / ")
    lateinit var t: TextView
    t = act.label(nice(start), 15).apply { gravity = Gravity.CENTER_VERTICAL; background = act.press(act.round(C.card, 12, C.sub), 12); setPadding(act.dp(14), 0, act.dp(14), 0); isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.START }
    var now = start
    t.setOnClickListener { act.pickFolder(now) { now = it; t.text = nice(it); change(it) } }
    put(t, h = 48)
}

// ---------------------------------------------------------------- zip and extract

fun MainActivity.zipBox(l: List<Entry>, dir: String) = box("Zip ${Fmt.count(l.size)}") { d ->
    val stem = if (l.size == 1) (if (l[0].isDir) l[0].name else File(l[0].name).nameWithoutExtension) else File(dir).name.ifEmpty { "Files" }.let { if (it == "0") "Files" else it }
    val name = put(field("$stem.zip"), h = 48)
    var each = false; var bin = false
    val pw = field("", "Password").secret()
    if (l.all { it.isDir }) put(tick("Separate zip for each folder") { each = it; name.isEnabled = !it; name.alpha = if (it) .4f else 1f }, t = 6)
    put(tick("Set a password") { pw.visibility = if (it) View.VISIBLE else View.GONE; if (!it) pw.setText("") })
    put(pw.apply { visibility = View.GONE }, h = 48)
    put(tick("Move originals to the recycle bin after") { bin = it })
    val err = put(note("", C.RED))
    buttons(button("Cancel", C.soft, C.text) { d.dismiss() }, button("Zip") {
        val n = name.text.toString().trim().let { if (it.endsWith(".zip", true)) it else "$it.zip" }
        if (!each) Ops.badName(n)?.let { err.text = it; return@button }
        if (pw.visibility == View.VISIBLE && pw.text.isEmpty()) { err.text = "Type a password"; return@button }
        d.dismiss(); files?.clear()
        val key = pw.text.toString().takeIf { it.isNotEmpty() }?.toCharArray()
        val src = l.map { it.file }
        job(Progress(Work.ZIP, "Zipping ${Fmt.count(l.size)}"), { p ->
            val o = Outcome()
            try {
                val jobs = if (each) Packs.perFolder(src, File(dir, "EZ Zips")) else listOf(Packs.one(src, Ops.unique(File(dir), n, false)))
                p.total = jobs.sumOf { j -> j.items.sumOf { if (it.first.isFile) it.first.length() else 0L } }
                val free = File(dir).usableSpace
                if (free in 1 until p.total) throw IOException("Not enough space: needs up to ${Fmt.size(p.total)}, only ${Fmt.size(free)} free")
                jobs.forEach { Packs.zip(it, key, p); o.ok++; o.touched += it.zip.path }
                if (bin) src.forEach { toBin(it) }
            } catch (e: Cancelled) { o.cancelled = true } catch (e: Exception) { o.failed += e.message ?: "The zip couldn't be made" }
            o
        }) { finish(it, "Made") }
    })
}

fun MainActivity.extractBox(l: List<Entry>, dir: String) = box(if (l.size == 1) l[0].name else "Extract ${Fmt.count(l.size)}") { d ->
    put(note("Unpacks into ${if (l.size == 1) "a new folder" else "new folders"} here."))
    var bin = false
    put(tick("Move ${if (l.size == 1) "the archive" else "the archives"} to the recycle bin after") { bin = it }, t = 6)
    if (l.size == 1) put(button("Open with another app", Color.TRANSPARENT, C.accent) { d.dismiss(); Media.open(this@extractBox, l[0].file, true) }, h = 44)
    buttons(button("Cancel", C.soft, C.text) { d.dismiss() }, button("Extract") { d.dismiss(); files?.clear(); extract(l.map { it.file }, dir, bin, null) })
}

private fun MainActivity.extract(l: List<File>, dir: String, bin: Boolean, pw: CharArray?) {
    var left = l
    job(Progress(Work.EXTRACT, "Extracting ${if (l.size == 1) l[0].name else Fmt.count(l.size)}"), { p ->
        val o = Outcome()
        for ((i, a) in l.withIndex()) {
            try { o.touched += Packs.extract(a, File(dir), pw, p).path; o.ok++; if (bin) toBin(a) }
            catch (e: Cancelled) { o.cancelled = true; break }
            catch (e: NeedPassword) { o.need = pw != null; left = l.drop(i); break }
            catch (e: Exception) { o.failed += "${a.name}: ${e.message}" }
            catch (e: LinkageError) { o.failed += "${a.name}: the RAR and 7z engine isn't available on this phone" }
        }
        o
    }) { o ->
        if (o.need == null) finish(o, "Extracted") else {
            refresh()
            box("Password needed") { d ->
                put(note(if (o.need == true) "That password didn't work for ${left[0].name}." else "${left[0].name} is locked with a password."), b = 10)
                val f = put(field("", "Password").secret(), h = 48)
                buttons(button("Cancel", C.soft, C.text) { d.dismiss() }, button("Extract") { if (f.text.isNotEmpty()) { d.dismiss(); extract(left, dir, bin, f.text.toString().toCharArray()) } })
                f.requestFocus()
            }
        }
    }
}

// ---------------------------------------------------------------- hide and encrypt

fun MainActivity.locked(e: Entry) = if (e.isDir) e.hidden && File(e.path, ".ezname").exists() || e.file.list()?.any { it.endsWith(Vault.EXT) } == true else e.name.endsWith(Vault.EXT)

/** Asks for the master password or fingerprint when needed, then goes on. */
fun MainActivity.vault(then: () -> Unit) {
    val saved = Prefs.vault
    if (Vault.unlocked) { then(); return }
    if (saved == null) { newPassword(then); return }
    box("Unlock") { d ->
        val f = put(field("", "Master password").secret(), h = 48)
        val err = put(note("", C.RED), t = 8)
        fun ok() { d.dismiss(); then(); panes().forEach { it.reload() } }
        fun test(pw: String, b: TextView?) {
            b?.text = "Checking…"
            io.execute { val good = Vault.unlock(pw.toCharArray(), saved); main.post { if (good) ok() else { b?.text = "Unlock"; err.text = "Wrong password" } } }
        }
        if (Prefs.finger != null) put(button("Use fingerprint", C.soft, C.text) { Finger.read(this@vault) { pw -> if (pw != null) test(pw, null) else err.text = "Use your password this time" } }, h = 48, t = 6)
        lateinit var go: TextView
        go = button("Unlock") { test(f.text.toString(), go) }
        buttons(button("Cancel", C.soft, C.text) { d.dismiss() }, go)
        if (Prefs.finger != null) Finger.read(this@vault) { pw -> if (pw != null) test(pw, null) } else f.requestFocus()
    }
}

fun MainActivity.newPassword(then: () -> Unit) = box(if (Prefs.vault == null) "Make a master password" else "New master password") { d ->
    put(note("It locks everything you hide or encrypt. Nobody can recover it, not even this app, so write it down somewhere safe."), b = 12)
    if (Prefs.vault != null) put(note("Files you locked before keep their old password. Unhide them first if you want one password for all.", C.warn), b = 12)
    val a = put(field("", "Password").secret(), h = 48, b = 8); val b = put(field("", "Same password again").secret(), h = 48)
    var finger = Finger.possible(this@newPassword)
    if (finger) put(tick("Unlock with fingerprint", true) { finger = it }, t = 6)
    val err = put(note("", C.RED))
    lateinit var go: TextView
    go = button("Save") {
        val pw = a.text.toString()
        if (pw.length < 4) { err.text = "Use at least 4 characters"; return@button }
        if (pw != b.text.toString()) { err.text = "The two passwords are different"; return@button }
        go.text = "Saving…"
        io.execute {
            val s = Vault.create(pw.toCharArray())
            main.post { Prefs.vault = s; Prefs.finger = null; d.dismiss(); if (finger) Finger.save(this@newPassword, pw) { then() } else then() }
        }
    }
    buttons(button("Cancel", C.soft, C.text) { d.dismiss() }, go)
}

fun MainActivity.lockBox(l: List<Entry>, hide: Boolean) {
    vault {
        box("${if (hide) "Hide" else "Encrypt"} ${if (l.size == 1) "\"${l[0].name}\"" else Fmt.count(l.size)}") { d ->
            put(note(if (hide) "It gets a dot in front of the name and is encrypted. To see it, turn on \"Show hidden files\" in the side menu." else "It stays where it is, but only opens with your master password."), b = 6)
            put(tick("Encrypt the file name too", Prefs.scramble) { Prefs.scramble = it })
            buttons(button("Cancel", C.soft, C.text) { d.dismiss() }, button(if (hide) "Hide" else "Encrypt") {
                d.dismiss(); files?.clear()
                val scramble = Prefs.scramble
                job(Progress(Work.LOCK, "${if (hide) "Hiding" else "Encrypting"} ${Fmt.count(l.size)}"), { p ->
                    val o = Outcome()
                    p.total = l.sumOf { bytes(it.file) }
                    for (e in l) try { Vault.lockItem(e.file, hide, scramble, p); o.ok++ } catch (x: Cancelled) { o.cancelled = true; break } catch (x: Exception) { o.failed += "${e.name}: ${x.message}" }
                    o
                }) { finish(it, if (hide) "Hidden:" else "Encrypted") }
            })
        }
    }
}

fun MainActivity.unlock(l: List<Entry>) = vault {
    files?.clear()
    job(Progress(Work.LOCK, "Unlocking ${Fmt.count(l.size)}"), { p ->
        val o = Outcome()
        p.total = l.sumOf { bytes(it.file) }
        for (e in l) try { Vault.unlockItem(e.file, p); o.ok++ } catch (x: Cancelled) { o.cancelled = true; break }
        catch (x: WrongPassword) { o.failed += "${e.name}: locked with a different password" } catch (x: Exception) { o.failed += "${e.name}: ${x.message}" }
        o
    }) { finish(it, "Unlocked") }
}

fun MainActivity.openLocked(e: Entry) {
    if (!Vault.isLocked(e.file)) { Media.open(this, e.file, true); return }
    vault { try { Locked.view(this, Vault.Reader(e.file)) } catch (x: WrongPassword) { toast("This file was locked with a different password") } catch (x: Exception) { toast(x.message ?: "This file can't be opened") } }
}

/** Keeps the master password in the phone's secure hardware, which only gives it back after a fingerprint. */
object Finger {
    private const val KEY = "ez-finger"
    fun possible(a: MainActivity) = try {
        val m = a.getSystemService(BiometricManager::class.java)
        @Suppress("DEPRECATION")
        (if (android.os.Build.VERSION.SDK_INT >= 30) m.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) else m.canAuthenticate()) == BiometricManager.BIOMETRIC_SUCCESS
    } catch (e: Exception) { false }

    private fun prompt(a: MainActivity, c: Cipher, done: (Cipher?) -> Unit) = BiometricPrompt.Builder(a).setTitle("EZ Explorer").setDescription("Unlock your hidden and encrypted files")
        .setNegativeButton("Use password", a.mainExecutor) { _, _ -> done(null) }.build()
        .authenticate(BiometricPrompt.CryptoObject(c), CancellationSignal(), a.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) = done(r.cryptoObject?.cipher)
            override fun onAuthenticationError(code: Int, s: CharSequence?) = done(null)
        })

    fun save(a: MainActivity, pw: String, then: () -> Unit) = try {
        val g = KeyGenerator.getInstance("AES", "AndroidKeyStore")
        g.init(KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setBlockModes("GCM").setEncryptionPaddings("NoPadding").setUserAuthenticationRequired(true).build())
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, g.generateKey())
        prompt(a, c) { x ->
            if (x != null) { val e = x.doFinal(pw.toByteArray()); Prefs.finger = Base64.encodeToString(x.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(e, Base64.NO_WRAP) }
            then()
        }
    } catch (e: Exception) { a.toast("Fingerprint isn't available, so use your password"); then() }

    fun read(a: MainActivity, done: (String?) -> Unit) = try {
        val (iv, box) = Prefs.finger!!.split(":").map { Base64.decode(it, Base64.NO_WRAP) }
        val k = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey(KEY, null) as SecretKey
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, iv))
        prompt(a, c) { x -> done(try { x?.doFinal(box)?.let { String(it) } } catch (e: Exception) { null }) }
    } catch (e: Exception) { Prefs.finger = null; done(null) }          // for example after a new fingerprint was added to the phone
}

// ---------------------------------------------------------------- batch rename

fun MainActivity.batchRename(f: FolderPane) {
    val src = f.selected().map { it.file }
    screen("Rename ${Fmt.count(src.size)}") { d ->
        var find = false; var plan: List<Pair<File, String>> = emptyList()
        val a = field("File_###"); val b = field("1").numbers(); val x = field("", "Find"); val y = field("", "Replace with")
        lateinit var err: TextView; lateinit var list: LinearLayout; val one = column(); val two = column()
        val go = button("Rename") {}
        fun check() {
            plan = if (find) Renamer.replace(src, x.text.toString(), y.text.toString()) else Renamer.pattern(src, a.text.toString().trim(), b.text.toString().toIntOrNull() ?: 1)
            val bad = Renamer.problem(plan); err.text = bad ?: ""
            go.alpha = if (bad == null) 1f else .5f
            go.setOnClickListener { if (bad == null) { d.dismiss(); f.clear(); val p = plan; job(Progress(Work.MOVE, "Renaming ${Fmt.count(p.size)}"), { Renamer.apply(p, it) }) { finish(it, "Renamed") } } }
            list.removeAllViews()
            plan.take(60).forEach { (o, n) -> list.put(label(o.name, 13, false, C.sub).apply { isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }, t = 9); list.put(label("→  $n", 15, true).apply { isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }, t = 3) }
            if (plan.size > 60) list.put(note("…and ${plan.size - 60} more"), t = 10)
        }
        scroller {
            choose(listOf("Pattern", "Find and replace"), 0) { find = it == 1; one.visibility = if (find) View.GONE else View.VISIBLE; two.visibility = if (find) View.VISIBLE else View.GONE; check() }
            one.name("New name"); one.put(a, h = 48); one.put(note("### becomes 001, 002, 003. The file type stays the same."), t = 6); one.name("Start at"); one.put(b, h = 48)
            two.name("Find"); two.put(x, h = 48); two.name("Replace with"); two.put(y, h = 48); two.visibility = View.GONE
            put(one); put(two)
            err = put(note("", C.RED), t = 10); put(label("Preview", 16, true), t = 8); list = put(column())
        }
        listOf(a, b, x, y).forEach { it.changed { check() } }
        put(LinearLayout(context).apply { put(button("Cancel", C.soft, C.text) { d.dismiss() }, 0, 48, 1f); put(go, 0, 48, 1f, l = 10) }, l = 18, r = 18, t = 8, b = 14)
        check()
    }
}

// ---------------------------------------------------------------- text editor

fun MainActivity.edit(f: File) {
    if (f.length() > 1_500_000) { toast("This file is too big to edit here"); Media.open(this, f, true); return }
    val text = try { Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(f.readBytes())).toString() }
    catch (e: Exception) { toast("This isn't plain text, so it opens in another app"); Media.open(this, f, true); return }
    val crlf = text.contains("\r\n")
    lateinit var body: EditText; var saved = text.replace("\r\n", "\n"); lateinit var dlg: Dialog
    fun save(): Boolean = try {
        val s = body.text.toString(); val tmp = File(f.parentFile, "${Ops.TMP}${System.nanoTime()}")
        try { tmp.writeText(if (crlf) s.replace("\n", "\r\n") else s); if (!tmp.renameTo(f)) throw IOException() } finally { if (tmp.exists()) tmp.delete() }
        saved = s; toast("Saved"); files?.reload(); true
    } catch (e: Exception) { toast("Couldn't save the file"); false }
    dlg = screen(f.name, {
        if (body.text.toString() == saved) true else {
            box("Save your changes?") { d ->
                buttons(button("Don't save", C.soft, C.text) { d.dismiss(); dlg.dismiss() }, button("Save") { d.dismiss(); if (save()) dlg.dismiss() })
                put(button("Keep editing", Color.TRANSPARENT, C.sub) { d.dismiss() }, h = 44, t = 6)
            }
            false
        }
    }) { d ->
        body = EditText(context).apply {
            setText(saved); textSize = 16f; setTextColor(C.text); background = null; gravity = Gravity.TOP; setPadding(dp(18), dp(12), dp(18), dp(12)); setLineSpacing(0f, 1.25f)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            isVerticalScrollBarEnabled = true
        }
        put(body, FILL, 0, 1f)
        val find = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE }
        val q = field("", "Find")
        find.put(q, 0, 44, 1f, l = 18, r = 8)
        find.put(button("Next") {
            val s = q.text.toString(); val all = body.text.toString()
            if (s.isNotEmpty()) { var i = all.indexOf(s, body.selectionEnd, true); if (i < 0) i = all.indexOf(s, 0, true); if (i < 0) toast("Not found") else { body.requestFocus(); body.setSelection(i, i + s.length) } }
        }, 84, 44, r = 18)
        put(find, b = 6)
        val r = LinearLayout(context)
        r.put(pill("Undo", false) { body.onTextContextMenuItem(android.R.id.undo) }, 0, 44, 1f)
        r.put(pill("Find", false) { find.visibility = if (find.visibility == View.GONE) View.VISIBLE else View.GONE; if (find.visibility == View.VISIBLE) q.requestFocus() }, 0, 44, 1f, l = 8)
        r.put(pill("Share", false) { if (body.text.toString() == saved || save()) Media.share(this@edit, listOf(f)) }, 0, 44, 1f, l = 8)
        r.put(pill("Save", true) { save() }, 0, 44, 1f, l = 8)
        put(r, l = 18, r = 18, t = 4, b = 14)
    }
}

// ---------------------------------------------------------------- photo converter

private val sides = listOf("Original" to 0, "2560" to 2560, "1920" to 1920, "1280" to 1280)

private fun MainActivity.convert(files: List<File>, o: Converter.Options, bin: Boolean) = job(Progress(Work.CONVERT, "Converting ${Fmt.count(files.size, "photo")}"), { p ->
    val r = Converter.run(files, o, p) { discard(it, bin) }
    main.post { toast("${Fmt.count(r.done, "photo")} converted, ${Fmt.size(maxOf(0, r.saved))} smaller" + if (r.bigger > 0) ". ${r.bigger} kept because WebP was bigger" else "") }
    r.out
}) { o -> if (o.failed.isNotEmpty() || o.cancelled) finish(o, "Converted") else { Sizes.root = null; Sizes.quick.clear(); refresh() } }

fun MainActivity.convertBox(l: List<File>) = box("Convert ${Fmt.count(l.size, "photo")} to WebP") { d ->
    name("Quality (1 to 100)"); val q = put(field("60").numbers(), h = 46)
    var side = 0; name("Longest side in pixels"); choose(sides.map { it.first }, 0) { side = sides[it].second }
    var bin = true; put(tick("Move originals to the recycle bin", true) { bin = it }, t = 8)
    put(note("Unticked deletes them forever. Camera and location details are not kept."))
    buttons(button("Cancel", C.soft, C.text) { d.dismiss() }, button("Convert") { d.dismiss(); files?.clear(); convert(l, Converter.Options((q.text.toString().toIntOrNull() ?: 60).coerceIn(1, 100), side, true), bin) })
}

fun MainActivity.converter(start: String?) = screen("Photo Converter") { d ->
    var dir = start ?: File("${Vols.main}/DCIM").let { if (it.isDirectory) it.path else Vols.main }
    val web = column(); val thin = column()
    // Convert to WebP
    val types = linkedSetOf("JPG", "PNG"); var side = 0; var sub = true; var skip = true; var bin1 = true
    val quality = field("60").numbers()
    // Delete random
    val kinds = linkedSetOf("JPG", "WebP"); var look = 0; var how = Thinner.Amount.PERCENT; var bin2 = true
    val amount = field("50").numbers()
    fun exts(s: Set<String>) = s.flatMap { when (it) { "JPG" -> listOf("jpg", "jpeg"); "HEIC" -> listOf("heic", "heif"); else -> listOf(it.lowercase()) } }.toSet()
    val run = button("Convert") {}
    fun convertNow() {
        run.text = "Looking…"
        val t = exts(types); val from = File(dir); val s = sub
        io.execute {
            val l = Thinner.folders(from, if (s) 1 else 2).flatMap { x -> x.listFiles()?.filter { it.isFile && Kinds.extOf(it.name) in t } ?: emptyList() }
            main.post {
                run.text = "Convert"
                if (l.isEmpty()) toast("No matching photos in this folder")
                else box("Convert ${Fmt.count(l.size, "photo")}?") { b ->
                    put(note("They use ${Fmt.size(l.sumOf { it.length() })} now. The originals ${if (bin1) "go to the recycle bin, so the space is freed when you empty it" else "are deleted forever"}. Camera and location details are not kept."))
                    buttons(button("Cancel", C.soft, C.text) { b.dismiss() }, button("Convert") { b.dismiss(); d.dismiss(); convert(l, Converter.Options((quality.text.toString().toIntOrNull() ?: 60).coerceIn(1, 100), side, skip), bin1) })
                }
            }
        }
    }
    fun preview() {
        val n = amount.text.toString().toIntOrNull()
        if (n == null || kinds.isEmpty()) { toast("Choose an amount and a photo type"); return }
        run.text = "Looking…"
        val from = File(dir)
        io.execute {
            val picks = Thinner.pick(from, look, exts(kinds), how, n)
            main.post { run.text = "Preview"; if (picks.isEmpty()) toast("Nothing to delete with these choices") else thinPreview(picks, bin2, { preview() }) { d.dismiss() } }
        }
    }
    scroller {
        choose(listOf("Convert to WebP", "Delete random"), 0) { i ->
            web.visibility = if (i == 0) View.VISIBLE else View.GONE; thin.visibility = if (i == 1) View.VISIBLE else View.GONE
            run.text = if (i == 0) "Convert" else "Preview"; run.setOnClickListener { if (i == 0) convertNow() else preview() }
        }
        name("Folder"); folderBox(this@converter, dir) { dir = it }
        web.name("Convert"); web.several(listOf("JPG", "PNG"), types) {}
        web.name("Quality (1 to 100)"); web.put(quality, h = 48)
        web.name("Longest side in pixels"); web.choose(sides.map { it.first }, 0) { side = sides[it].second }
        web.put(tick("Include subfolders", true) { sub = it }, t = 10); web.put(tick("Skip if the WebP is bigger", true) { skip = it }); web.put(tick("Move originals to the recycle bin", true) { bin1 = it })
        thin.name("Photo types"); thin.several(listOf("JPG", "WebP", "PNG", "HEIC", "GIF"), kinds) {}
        thin.name("Look in"); thin.choose(listOf("Subfolders", "All levels", "This only"), 0) { look = it }
        thin.name("Amount in each folder"); thin.choose(listOf("Percent", "Number", "Keep only"), 0) { how = Thinner.Amount.entries[it] }
        thin.put(amount, h = 48, t = 8)
        thin.put(tick("Move to the recycle bin", true) { bin2 = it }, t = 10)
        thin.put(note("Photos are picked at random. You see exactly which ones before anything is deleted."), t = 4)
        put(web); put(thin.apply { visibility = View.GONE })
    }
    run.setOnClickListener { convertNow() }
    put(run, h = 50, l = 18, r = 18, t = 8, b = 14)
}

private fun MainActivity.thinPreview(picks: List<Thinner.Pick>, bin: Boolean, again: () -> Unit, close: () -> Unit) {
    val all = picks.flatMap { it.files }
    screen("${Fmt.count(all.size, "photo")} picked") { d ->
        scroller {
            put(label("Frees ${Fmt.size(all.sumOf { it.length() })}" + if (bin) " after you empty the bin" else "", 17, true), b = 6)
            picks.take(100).forEach { k ->
                put(label(k.dir.name, 15, true), t = 12); put(note("${k.files.size} of ${k.total} photos go"), t = 3)
                put(note(k.files.take(6).joinToString("\n") { it.name } + if (k.files.size > 6) "\n…and ${k.files.size - 6} more" else ""), t = 3)
            }
            if (picks.size > 100) put(note("…and ${picks.size - 100} more folders"), t = 12)
        }
        put(LinearLayout(context).apply {
            put(button("Reshuffle", C.soft, C.text) { d.dismiss(); again() }, 0, 50, 1f)
            put(button(if (bin) "Move to bin" else "Delete forever", C.RED, Color.WHITE) {
                d.dismiss(); close()
                val p = Progress(Work.DELETE, "Deleting ${Fmt.count(all.size, "photo")}")
                job(p, { if (bin) this@thinPreview.toBin(all.map { Entry(it.parent!!, it.name, false) }, p) else Ops.erase(all, p) }) { finish(it, if (bin) "Moved to recycle bin:" else "Deleted") }
            }, 0, 50, 1f, l = 10)
        }, l = 18, r = 18, t = 8, b = 14)
    }
}

// ---------------------------------------------------------------- settings

fun MainActivity.settings(): Dialog = screen("Settings") { d ->
    fun again() { MainActivity.reopenSettings = true; d.dismiss(); recreate() }
    fun redo() { panes().forEach { it.layoutChanged() } }
    scroller {
        fun head(s: String) = put(label(s, 17, true, C.accent), t = 14, b = 4)
        fun row(s: String, sub: String, end: View, w: Int = WRAP, h: Int = 40) {
            val r = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(60) }
            val c = column(); c.put(label(s, 16)); if (sub.isNotEmpty()) c.put(label(sub, 13, false, C.sub).apply { setLineSpacing(0f, 1.15f) }, t = 3)
            r.put(c, 0, WRAP, 1f, r = 12); r.put(end, w, h); put(r)
        }
        /** Minus and plus buttons. The value under the lowest one is "Auto". */
        fun stepper(low: Int, high: Int, start: Int, change: (Int) -> Unit): View {
            var v = start; val t = label("", 16, true).apply { gravity = Gravity.CENTER }
            fun say() { t.text = if (v == 0) "Auto" else v.toString() }; say()
            return LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL; background = round(C.soft, 12)
                put(iconButton(R.drawable.ic_minus, "Less") { v = if (v <= low) 0 else v - 1; say(); change(v) }, 44, 40)
                put(t, 52, 40)
                put(iconButton(R.drawable.ic_plus, "More") { v = if (v == 0) low else minOf(high, v + 1); say(); change(v) }, 44, 40)
            }
        }
        head("Files on the screen")
        row("Columns", "Grid view, phone held upright", stepper(2, 8, Prefs.cols) { Prefs.cols = it; redo() })
        row("Rows", "Grid view. Fewer rows make bigger pictures", stepper(3, 12, Prefs.rows) { Prefs.rows = it; redo() })
        row("Rows in list view", "", stepper(5, 14, Prefs.listRows) { Prefs.listRows = it; redo() })
        row("List view", "Off shows a grid", toggle().apply { isChecked = Prefs.list; setOnCheckedChangeListener { _, _ -> files?.toggleView() ?: run { Prefs.list = !Prefs.list; panes().forEach { it.layoutChanged() } } } })
        row("Show hidden files", "", toggle().apply { isChecked = Prefs.hidden; setOnCheckedChangeListener { _, v -> Prefs.hidden = v; FolderPane.forget(); refresh() } })

        head("Look")
        name("Theme"); choose(listOf("Follow phone", "Light", "Dark"), Prefs.theme) { Prefs.theme = it; again() }
        name("Palette"); val sets = choose(palettes, if (Prefs.tint != 0) -1 else Prefs.palette) { Prefs.palette = it; Prefs.tint = 0; again() }
        sets.forEachIndexed { i, v -> val q = paletteOf(i, C.dark); if (!v.isSelected) { v.background = press(round(q.card.toInt(), 12, q.accent.toInt()), 12); v.setTextColor(C.readable(q.accent.toInt(), q.card.toInt(), C.dark)) } }
        name("Or your own colour" + if (Prefs.photo && Prefs.colours.isNotEmpty()) " (the first ones are from your picture)" else "")
        val r = LinearLayout(context)
        ((if (Prefs.photo) Prefs.colours else emptyList()) + listOf(0xFF1E9E7A.toInt(), 0xFF1F5FC4.toInt(), 0xFF6A3FB5.toInt(), 0xFFB5386B.toInt(), 0xFFB4541A.toInt(), 0xFF3F4A54.toInt())).distinct().take(8).forEach { c ->
            r.put(View(context).apply { background = press(round(C.readable(c, C.card, C.dark), 22, if (c == Prefs.tint) C.text else 0), 22); contentDescription = "Colour"; setOnClickListener { Prefs.tint = c; again() } }, 40, 40, r = 4)
        }
        put(r)
        row("Background picture", "The app takes its colour from it", LinearLayout(context).apply {
            if (Prefs.photo) put(pill("Remove", false) { Prefs.photo = false; if (Prefs.tint in Prefs.colours) Prefs.tint = 0; Look.clear(this@settings); again() }, WRAP, 40, r = 8)
            put(pill(if (Prefs.photo) "Change" else "Choose", true) {
                d.dismiss()
                try { @Suppress("DEPRECATION") startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE), 7) } catch (e: Exception) { toast("No app to choose a picture") }
            }, WRAP, 40)
        })

        name("Animations"); choose(listOf("Off", "Fast", "Smooth"), Prefs.motion) { Prefs.motion = it }

        head("Recycle bin")
        name("Empty automatically after"); val days = listOf(7, 30, 90)
        choose(days.map { "$it days" }, days.indexOf(Prefs.binDays)) { Prefs.binDays = days[it] }

        head("Hide and encrypt")
        row("Master password", if (Prefs.vault == null) "Not set yet" else "Needed for hidden and encrypted files", pill(if (Prefs.vault == null) "Set" else "Change", false) { if (Prefs.vault == null) newPassword { d.dismiss(); settings() } else { Vault.lock(); vault { newPassword { toast("New password saved") } } } })
        if (Prefs.vault != null && Finger.possible(this@settings)) row("Fingerprint", "", toggle().apply {
            isChecked = Prefs.finger != null
            setOnCheckedChangeListener { s, v -> if (!v) Prefs.finger = null else if (Prefs.finger == null) { s.isChecked = false; askForFinger { s.isChecked = Prefs.finger != null } } }
        })
        if (Vault.unlocked) put(button("Lock now", C.soft, C.text) { Vault.lock(); FolderPane.forget(); refresh(); d.dismiss() }, h = 46, t = 8)
        head("App")
        put(menuRow(R.drawable.ic_info, "About EZ Explorer") { about() }, h = 58, b = 10)
    }
}

private fun MainActivity.askForFinger(done: () -> Unit) = box("Turn on fingerprint") { d ->
    val f = put(field("", "Master password").secret(), h = 48); val err = put(note("", C.RED), t = 8)
    buttons(button("Cancel", C.soft, C.text) { d.dismiss() }, button("Next") {
        val pw = f.text.toString()
        io.execute { val ok = Vault.unlock(pw.toCharArray(), Prefs.vault!!); main.post { if (ok) { d.dismiss(); Finger.save(this@askForFinger, pw, done) } else err.text = "Wrong password" } }
    })
}

// ---------------------------------------------------------------- about

private val news = listOf(
    "2.1" to "New colours and icons with three palettes. Smooth movement when you open folders, change tabs and delete. This About page.",
    "2.0" to "Zip, RAR and 7z, Hide and Encrypt, Photo Converter, duplicate finder, batch rename, text editor, background picture, rows and columns.",
    "1.0" to "The first version: fast folders, windows, hold-and-drag selection, Select by, recycle bin and storage analyzer.")
private const val LICENCES = "zip4j, by Srikanth Reddy Lingala\nApache License 2.0\n\n7-Zip-JBinding-4Android, with 7-Zip by Igor Pavlov\nGNU LGPL 2.1 or later. The RAR part also follows the unRAR restriction: it may not be used to build a program that makes RAR files."

fun MainActivity.about(): Dialog = screen("About") { d ->
    scroller {
        gravity = Gravity.CENTER_HORIZONTAL
        put(android.widget.ImageView(context).apply { setImageDrawable(getDrawable(applicationInfo.icon)) }, 104, 104, t = 14, b = 16)
        put(label("EZ Explorer", 26, true), WRAP, b = 7)
        put(label("Fast, simple file manager", 15, false, C.sub), WRAP, b = 12)
        put(label("Version " + packageManager.getPackageInfo(packageName, 0).versionName, 13, true, C.onAccent).apply { background = round(C.accent, 15); gravity = Gravity.CENTER; setPadding(dp(14), 0, dp(14), 0) }, WRAP, 30, b = 22)
        fun card(build: LinearLayout.() -> Unit) = put(column().apply { background = round(C.card, 20); setPadding(dp(14), dp(6), dp(14), dp(6)); build() }, b = 14)
        fun LinearLayout.line(res: Int, s: String, sub: String, click: (() -> Unit)? = null): TextView {
            val r = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(64); if (click != null) { background = press(null, 12); setOnClickListener { click() } } }
            val c = column(); c.put(label(s, 16, true)); val t = c.put(label(sub, 14, false, C.sub), t = 4)
            r.put(tile(res, 40), 40, 40, r = 14); r.put(c, 0, WRAP, 1f); put(r); return t
        }
        card {
            line(R.drawable.ic_code, "Made by", "Eazaz Ahamad")
            line(R.drawable.ic_mail, "Email", "eazazahamad64@gmail.com") {
                try { startActivity(Intent(Intent.ACTION_SENDTO, android.net.Uri.parse("mailto:eazazahamad64@gmail.com?subject=" + android.net.Uri.encode("EZ Explorer")))) } catch (e: Exception) { toast("No email app found") }
            }
            line(R.drawable.ic_lock, "Private", "No ads, no account, no internet access")
            line(R.drawable.ic_clock, "What's new", "Changes in each version") { box("What's new") { b -> news.forEach { (v, s) -> put(label("Version $v", 16, true, C.accent), t = 6, b = 5); put(note(s), b = 8) }; buttons(button("OK") { b.dismiss() }) } }
            line(R.drawable.ic_doc, "Open-source licences", "zip4j and 7-Zip") { box("Licences") { b -> put(note(LICENCES)); buttons(button("OK") { b.dismiss() }) } }
        }
        card {
            line(R.drawable.ic_phone, "This phone", android.os.Build.MANUFACTURER.replaceFirstChar { it.uppercase() } + " " + android.os.Build.MODEL + ", Android " + android.os.Build.VERSION.RELEASE)
            lateinit var t: TextView
            fun size() = io.execute { val n = Thumbs.size(); main.post { t.text = "Thumbnails use ${Fmt.size(n)}. Tap to clear" } }
            t = line(R.drawable.ic_chart, "App storage", "Counting…") { t.text = "Clearing…"; io.execute { Thumbs.clear(); main.post { size() } } }
            size()
        }
    }
}
