package com.skylightlim.umtimetable

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.ClipData
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The app's process start: [Crashes] watches every process (the main one, and the other accounts' slots). */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Crashes.install(this)
    }
}

/**
 * The app's own crashes, written down as they happen (files/crashes, the last ten), and Android's record of how
 * the app's processes ended ([ApplicationExitInfo]: crashes, ANRs, and kills, with an ANR's or native crash's
 * trace), for Send feedback ([Feedback]).
 */
object Crashes {
    private const val DIR = "crashes"
    private const val KEEP = 10
    private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    fun install(c: Context) {
        val app = c.applicationContext
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching { write(app, thread, e) }
            before?.uncaughtException(thread, e)
        }
    }

    private fun write(c: Context, thread: Thread, e: Throwable) {
        val dir = File(c.filesDir, DIR).apply { mkdirs() }
        val now = System.currentTimeMillis()
        val (code, name) = Updater.installed(c)
        File(dir, "crash-$now.txt").writeText(
            "${stamp(now)} · ${Application.getProcessName()} · thread ${thread.name} · $name ($code)\n${e.stackTraceToString()}",
        )
        dir.listFiles()?.sortedByDescending { it.name }?.drop(KEEP)?.forEach { it.delete() }
    }

    private fun stamp(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(STAMP)

    /** All of it, newest first: the crashes written down, then Android's record of the last 16 exits. */
    fun report(c: Context): String = buildString {
        val crashes = File(c.filesDir, DIR).listFiles()?.sortedByDescending { it.name }.orEmpty()
        append("Crashes written down by the app: ${crashes.size}\n\n")
        for (f in crashes) append(f.readText()).append("\n\n")
        append("Android's record of the app's last exits:\n\n")
        val exits = runCatching { c.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(c.packageName, 0, 16) }.getOrDefault(emptyList())
        for (x in exits) {
            append("${stamp(x.timestamp)} · ${x.processName} · ${reason(x.reason)} · importance ${x.importance}${x.description?.let { " · $it" }.orEmpty()}\n")
            if (x.reason == ApplicationExitInfo.REASON_ANR || x.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) {
                runCatching { x.traceInputStream?.use { it.readNBytes(64 * 1024).decodeToString() } }.getOrNull()?.let { append(it).append("\n") }
            }
        }
    }

    private fun reason(r: Int) = when (r) {
        ApplicationExitInfo.REASON_CRASH -> "crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
        ApplicationExitInfo.REASON_ANR -> "not responding (ANR)"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "low memory"
        ApplicationExitInfo.REASON_EXIT_SELF -> "exited"
        ApplicationExitInfo.REASON_SIGNALED -> "signalled"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "stopped by the user"
        ApplicationExitInfo.REASON_USER_STOPPED -> "force-stopped"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "a dependency died"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "too much resource use"
        ApplicationExitInfo.REASON_FREEZER -> "frozen"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "failed to start"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "a permission changed"
        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "updated"
        ApplicationExitInfo.REASON_OTHER -> "other"
        else -> "reason $r"
    }
}

/**
 * Settings' Send feedback: the phone's email app, writing to the app's maker, with what's needed to trace a
 * problem attached: the whole attendance log, the crash reports ([Crashes]) and the app's own log (Android lets an
 * app read only its own), and the app's version and the phone under the message. Sign-in tokens, QR codes'
 * passwords and session keys are taken out first. With no email app, the address is copied instead.
 */
object Feedback {
    private const val TO = "chenyulim105@gmail.com"
    internal const val DIR = "feedback"

    /** Tokens, passwords and session keys in a log's links and lines, blanked: "token=…". */
    private val SECRET = Regex("""(?i)\b(wstoken|token|privatetoken|qrpass|studentpassword|password|sesskey)(=|":\s*")[^&\s"']+""")

    internal fun scrub(text: String) = SECRET.replace(text) { it.groupValues[1] + it.groupValues[2] + "…" }

    /** The attachments, written afresh to cache/feedback (scrubbed): the attendance log, crash reports, the app's log. */
    internal fun prepare(c: Context): List<File> {
        val dir = File(c.cacheDir, DIR).apply { deleteRecursively(); mkdirs() }
        return listOfNotNull(
            AttendanceLog.file(c)?.takeIf { it.exists() }?.let { save(dir, "attendance-log.txt", it.readText()) },
            save(dir, "crash-reports.txt", runCatching { Crashes.report(c) }.getOrElse { "Couldn't read the crash reports: $it" }),
            save(dir, "app-log.txt", runCatching { appLog() }.getOrElse { "Couldn't read the app's log: $it" }),
        )
    }

    fun send(c: Context) {
        val app = c.getString(R.string.app_name)
        val (code, name) = Updater.installed(c)
        val files = prepare(c)
        val uris = ArrayList(files.map { Uri.parse("content://${c.packageName}.feedback/${it.name}") })
        val subject = "$app feedback"
        val body = "\n\n—\n$app $name ($code) · Android ${Build.VERSION.RELEASE} · ${Build.MANUFACTURER} ${Build.MODEL}" +
            "\nAttached: ${files.joinToString { it.name }} (sign-in tokens and passwords taken out)"
        val mail = Intent(Intent.ACTION_SEND_MULTIPLE).setType("text/plain")
            .putExtra(Intent.EXTRA_EMAIL, arrayOf(TO))
            .putExtra(Intent.EXTRA_SUBJECT, subject)
            .putExtra(Intent.EXTRA_TEXT, body)
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        if (uris.isNotEmpty()) mail.clipData = ClipData.newRawUri("", uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        // Only email apps: the selector picks the app, the intent is what it gets.
        val emailOnly = Intent(mail).apply { selector = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")) }
        for (intent in listOf(emailOnly, Intent.createChooser(mail, "Send feedback").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))) {
            try {
                c.startActivity(intent)
                return
            } catch (_: android.content.ActivityNotFoundException) {
            }
        }
        c.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Email", TO))
        android.widget.Toast.makeText(c, "No email app here: $TO is copied.", android.widget.Toast.LENGTH_LONG).show()
    }

    private fun save(dir: File, name: String, text: String) = File(dir, name).apply { writeText(scrub(text)) }

    /** The app's own log as it stands (the last 5000 lines): what it said about syncs, attendance and errors. */
    private fun appLog(): String {
        val p = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-t", "5000").redirectErrorStream(true).start()
        return p.inputStream.bufferedReader().use { it.readText() }.also { p.waitFor() }
    }
}

/** Send feedback's attachments (cache/feedback), to the email app it opens, read only, by permission per message. */
class FeedbackFiles : ContentProvider() {
    override fun onCreate() = true

    private fun file(uri: Uri): File? {
        val name = uri.lastPathSegment ?: return null
        val dir = File(context!!.cacheDir, Feedback.DIR)
        return File(dir, name).takeIf { it.parentFile == dir && it.exists() }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
        ParcelFileDescriptor.open(file(uri) ?: throw java.io.FileNotFoundException(uri.toString()), ParcelFileDescriptor.MODE_READ_ONLY)

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        val f = file(uri) ?: return null
        return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { addRow(arrayOf(f.name, f.length())) }
    }

    override fun getType(uri: Uri) = "text/plain"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
