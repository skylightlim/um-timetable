package com.skylightlim.umtimetable

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.Size
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.skylightlim.umtimetable.Motion.spring
import org.json.JSONObject
import java.util.concurrent.Executor
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The attendance QR scanner: the camera, and the lecturer's code marks the user on Spectrum with the app's
 * own sign-in, no camera app or browser in between; with other accounts signed in ([OtherAccounts]), the
 * same scan marks them too. Opened from Settings, or from auto attendance's "Couldn't mark" notification for a
 * class ([AutoAttendance]): then it names the class and why, and keeps the class's attendance page a button away.
 *
 * A rotating code lasts about 15 seconds, so Spectrum is opened ahead: while the user aims, a hidden page
 * signs in (Microsoft again, if Spectrum's session ran out), and a code read goes straight to
 * assets/attendance-mark.js there, which opens the code's link ([AttendanceCode.link]) the way the browser
 * would. Each other account's page is opened ahead the same way, in its own process ([AccountLink]), and
 * gets the same link at the same moment. A code that expired on the way is shrugged off: the next one is
 * read by itself, for whoever isn't marked yet. Frames are read with [QrDecoder]; a pinch zooms in on a
 * screen across the hall. Each try goes to [AttendanceLog] (the session, never the code's password).
 */
class ScanActivity : Activity() {
    private lateinit var ui: Ui
    private lateinit var screen: ScanScreen
    private lateinit var texture: TextureView
    private var presser: Motion.Presser? = null
    private val main = Handler(Looper.getMainLooper())

    /** The class from the notification ("WIX1001 tutorial"), what stopped auto attendance, its attendance page, the notification. */
    private var what: String? = null
    private var why: String? = null
    private var pageUrl: String? = null
    private var notification: String? = null

    // The camera, opened and closed on its own thread; frames are read on another.
    private val cameraThread = HandlerThread("scan-camera").apply { start() }
    private val cameraHandler = Handler(cameraThread.looper)
    private val readThread = HandlerThread("scan-read").apply { start() }
    private val readHandler = Handler(readThread.looper)
    /** Main thread: the screen is in front, between onResume and onPause: only then is the camera open. */
    private var resumed = false
    /** Main thread: the camera is open, or opening. */
    private var cameraOn = false
    /** Each opening's number: callbacks of an earlier one close what they get. */
    @Volatile private var generation = 0
    private var device: CameraDevice? = null // camera thread
    private var session: CameraCaptureSession? = null // camera thread
    private var request: CaptureRequest.Builder? = null // camera thread
    private var previewSurface: Surface? = null // camera thread
    private var reader: ImageReader? = null
    private var previewSize: Size? = null
    private var zoomRange = 1f..1f
    @Volatile private var zoom = 1f
    /** The camera was refused: the screen says so until it's allowed (in Android's settings, say). */
    private var blocked = false
    /** Frames are read for a code; not while one is being marked, nor once it's done. */
    @Volatile private var reading = true
    private var luma = ByteArray(0) // read thread
    private var frames = 0 // read thread

    /**
     * Who a scan marks: the user, and each other account signed in ([others], with its [link] to its page).
     * Each is [marked] once Spectrum says so; in a scan's round, [asked] and then [answer].
     */
    private class Account(val link: AccountLink?, var name: String?) {
        /** One of the other accounts ([OtherAccounts]), not the user. */
        val other get() = link != null
        var marked: JSONObject? = null
        var asked = false
        var answer: JSONObject? = null
        /** An other account's page, as its [AccountLink] says: "loading", "ready", "signedout", "unreachable". */
        var state = "loading"
    }
    private val you = Account(link = null, name = null)
    private var others = listOf<Account>()
    private val accounts get() = listOf(you) + others
    /** Gone to sign this account in again: back here, its page opens again. */
    private var signingIn: Account? = null

    // The user's Spectrum, open in a page nobody sees.
    private var web: WebView? = null
    private var loads = 0
    private var pageReady = false
    /** Why the page isn't ready: "signedout" or "unreachable"; null while it loads. */
    private var pageTrouble: String? = null
    private var lastHost = ""
    private var lastPath = ""
    /** A code read before the user's page was ready: sent once it is. */
    private var waiting: Read? = null
    /** A code is being marked. */
    private var busy = false
    /** Each code sent is a round; answers to an earlier one are dropped. */
    private var round = 0
    /** Marked: the camera's off and the screen says so. */
    private var done = false
    /** The screen says to point at the code (not a brief message, nor something to do). */
    private var aiming = false
    /** When each code's text was last answered: the same one isn't sent again for a few seconds. */
    private val answeredAt = HashMap<String, Long>()
    private val backToAim = Runnable { if (!busy && !done && cameraOn) aim() }

    private class Read(val text: String, val code: AttendanceCode)

    private val pinch by lazy {
        ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                val z = (zoom * d.scaleFactor).coerceIn(zoomRange.start, zoomRange.endInclusive)
                if (abs(z - zoom) < 0.005f) return true
                zoom = z
                cameraHandler.post { repeat() }
                screen.showZoom(z)
                return true
            }
        })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        what = intent.getStringExtra(EXTRA_WHAT)
        why = intent.getStringExtra(EXTRA_WHY)
        pageUrl = intent.getStringExtra(EXTRA_URL)
        notification = intent.getStringExtra(EXTRA_NOTIFICATION)
        // Over the camera the screen is always dark, in the chosen accent.
        ui = Ui(this, Scheme.load(this).applyTo(Palette.DARK), Fonts(this))
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.setDecorFitsSystemWindows(false)
        window.decorView.setBackgroundColor(Color.BLACK)
        window.insetsController?.setSystemBarsAppearance(0, android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)

        texture = TextureView(this).apply {
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) = openCamera()
                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = fit()
                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean { closeCamera(); return true }
                override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
            }
        }
        screen = ScanScreen(ui, what) { Haptics.back(it); finish() }
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(texture, FrameLayout.LayoutParams(-1, -1))
            addView(screen.view, FrameLayout.LayoutParams(-1, -1))
            setOnApplyWindowInsetsListener { _, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                screen.inset(bars.left, bars.top, bars.right, bars.bottom)
                WindowInsets.CONSUMED
            }
        }
        presser = Motion.Presser(root)
        setContentView(root)
        // Each other account's page opens in its own process while the user aims.
        others = OtherAccounts.all(this).map { (slot, name) ->
            lateinit var a: Account
            a = Account(AccountLink(this, slot) { state -> otherState(a, state) }, name.ifBlank { null })
            a
        }
        others.forEach { it.link?.bind() }
        screen.enter()
        aim()
        warm()
        if (!hasCamera()) requestPermissions(arrayOf(Manifest.permission.CAMERA), ASK_CAMERA)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        // Back from signing in on Spectrum's page: open it again here.
        if (pageTrouble == "signedout") warm()
        // Back from signing an account in again: its page opens again, under the name it signed in with.
        signingIn?.let { a ->
            signingIn = null
            a.link?.let { link ->
                a.name = OtherAccounts.name(this, link.slot)?.ifBlank { null } ?: a.name
                a.state = "loading"
                link.warm()
            }
            if (aiming) aim()
        }
        // Back from Android's settings with the camera allowed.
        if (blocked && hasCamera()) aim()
        openCamera()
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        closeCamera()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        web?.destroy()
        web = null
        others.forEach { it.link?.unbind() }
        cameraHandler.post { cameraThread.quitSafely() }
        readThread.quitSafely()
        super.onDestroy()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (cameraOn) pinch.onTouchEvent(ev)
        presser?.onTouch(ev)
        return super.dispatchTouchEvent(ev)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode != ASK_CAMERA) return
        if (hasCamera()) { aim(); openCamera() } else noCamera()
    }

    private fun hasCamera() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    // --- who's who ------------------------------------------------------------------------------

    /** [a] in a sentence: "you", or an other account's name ("your third account" if Spectrum didn't say it). */
    private fun who(a: Account) = a.link?.let { a.name ?: "your ${it.slot.word} account" } ?: "you"

    /** The same at a sentence's start. */
    private fun whoAtStart(a: Account) = who(a).replaceFirstChar { it.uppercase() }

    /** "you", "you and Aina Binti Rahman", "you, Aina Binti Rahman and Tan Wei Ming". */
    private fun whoAll(list: List<Account>): String {
        val names = list.map(::who)
        return if (names.size < 2) names.joinToString() else names.dropLast(1).joinToString(", ") + " and " + names.last()
    }

    /** [whoAll] short enough for a title: "you and Aina Binti Rahman", but past two, "you and 2 others" or "3 accounts". */
    private fun whoFew(list: List<Account>) = when {
        list.size <= 2 -> whoAll(list)
        you in list -> "you and ${list.size - 1} others"
        else -> "${list.size} accounts"
    }

    /** For the log: "you", "the third account" (never a name). */
    private fun logged(a: Account) = a.link?.let { "the ${it.slot.word} account" } ?: "you"

    // --- what the screen says ----------------------------------------------------------------

    /**
     * Aiming: only the camera and the pulsing frame, no words, as in Google's code scanner. A card comes up
     * only with something to do: an other account to sign in again (said before a scan finds out, one at a
     * time), or, from auto attendance's notification, why it couldn't mark the class and its page a button away.
     */
    private fun aim() {
        if (done) return
        blocked = false
        aiming = true
        val out = signedOut().firstOrNull()
        when {
            out != null -> screen.show(ScanScreen.Mood.AIM, "", "${whoAtStart(out)} needs to sign in again before a scan marks them.", "Sign in again" to { signInAgain(out) }, quiet = true)
            pageUrl != null && you.marked == null -> screen.show(ScanScreen.Mood.AIM, "", why ?: "", "Open in Spectrum" to { openSpectrum(pageUrl!!) }, quiet = true)
            else -> screen.clear()
        }
    }

    private fun noCamera() {
        blocked = true
        aiming = false
        screen.show(
            ScanScreen.Mood.TROUBLE, "The camera is off",
            "Let ${getString(R.string.app_name)} use the camera to read the lecturer's QR code. It only reads codes: nothing is kept or sent but the code's link, to Spectrum.",
            "Allow the camera" to {
                if (shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) requestPermissions(arrayOf(Manifest.permission.CAMERA), ASK_CAMERA)
                else startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            },
        )
    }

    /** Says [title] and [body] for a while, then goes back to aiming (the camera still reading). */
    private fun brief(title: String, body: String, button: Pair<String, () -> Unit>? = null, mood: ScanScreen.Mood = ScanScreen.Mood.TROUBLE) {
        aiming = false
        screen.show(mood, title, body, button, quiet = true)
        main.removeCallbacks(backToAim)
        main.postDelayed(backToAim, 4_000)
    }

    private fun openSpectrum(url: String) = startActivity(Intent(this, SpectrumWebActivity::class.java).putExtra(SpectrumWebActivity.EXTRA_URL, url))

    /** The other accounts not marked yet that Microsoft wants signed in again: a code can't mark them. */
    private fun signedOut() = others.filter { it.marked == null && it.state == "signedout" }

    /** Signs [a] in again, on its own sign-in screen (its slot's process). */
    private fun signInAgain(a: Account) {
        val slot = a.link?.slot ?: return
        signingIn = a
        startActivity(Intent(this, slot.signIn))
    }

    /** How [a]'s page is now: said on the aiming screen when it has to sign in again. */
    private fun otherState(a: Account, state: String) {
        val was = a.state
        a.state = state
        if (aiming && !busy && (state == "signedout") != (was == "signedout")) aim()
    }

    // --- a code read ---------------------------------------------------------------------------

    private fun scanned(text: String) {
        if (done || busy || isFinishing) return
        val now = SystemClock.elapsedRealtime()
        if (answeredAt[text]?.let { now - it < SAME_AGAIN } == true) return
        val code = AttendanceCode.parse(text)
        answeredAt[text] = now
        if (code == null) return brief("Not an attendance code", "That QR code isn't for a Spectrum attendance session. Point at the one your lecturer shows.")
        val read = Read(text, code)
        // An other account Microsoft wants signed in again can't be marked by a code: it's left out (the screen says so).
        val targets = accounts.filter { it.marked == null && it !in signedOut() }
        if (targets.isEmpty()) return aim()
        busy = true
        reading = false
        aiming = false
        main.removeCallbacks(backToAim)
        Haptics.tick(screen.view)
        screen.show(ScanScreen.Mood.WORKING, "Marking ${whoFew(targets)}", "Sending the code to Spectrum…", null)
        AttendanceLog.add(this, "scan: session ${code.sessid}${if (code.qrpass != null) " (the code carries a password)" else ""}${what?.let { ", for $it" } ?: ""}" +
            "${if (others.isNotEmpty()) ", marking " + targets.joinToString(", ") { logged(it) } else ""}; ${AutoAttendance.conditions(this)}")
        val r = ++round
        for (a in accounts) {
            a.asked = a in targets
            a.answer = null
        }
        if (you.asked) {
            waiting = read
            if (pageReady) send() else if (pageTrouble != null) warm()
        }
        for (a in others.filter { it.asked }) {
            main.postDelayed({ if (r == round) answered(a, read, JSONObject().put("error", "unreachable").put("detail", "no answer in time")) }, OTHER_WITHIN)
            a.link?.mark(read.code.link()) { answer -> if (r == round) answered(a, read, answer) }
        }
    }

    /** The user's page is ready: the code waiting for it goes. */
    private fun send() {
        val read = waiting ?: return
        val page = web ?: return
        waiting = null
        val r = round
        main.postDelayed({ if (r == round) answered(you, read, JSONObject().put("error", "unreachable").put("detail", "no answer in time")) }, ANSWER_WITHIN)
        AutoAttendance.ask(page, dry = false, link = read.code.link()) { answer -> main.post { if (r == round) answered(you, read, answer) } }
    }

    /** [a]'s answer to this round's code. Once every account asked has answered, the screen says how it went. */
    private fun answered(a: Account, read: Read, answer: JSONObject) {
        if (!a.asked || a.answer != null) return // late, or a second answer
        a.answer = answer
        AttendanceLog.add(this, "scan: session ${read.code.sessid}${if (a.other) ", ${logged(a)}" else ""}: $answer")
        if (answer.optBoolean("ok")) a.marked = answer
        val waitingFor = accounts.filter { it.asked && it.answer == null }
        if (waitingFor.isNotEmpty()) {
            // One has answered: said while the other's still going.
            if (a.marked != null) screen.show(ScanScreen.Mood.WORKING, "Marking ${whoFew(waitingFor)}", "Marked ${who(a)}. Sending the code to Spectrum for ${whoAll(waitingFor)}…", null)
            return
        }
        busy = false
        answeredAt[read.text] = SystemClock.elapsedRealtime()
        if (accounts.all { it.marked != null }) return marked()
        reading = true
        settle(read)
    }

    /**
     * Why the round didn't mark everyone, said for whoever's left, with a way on when there is one. Left out of
     * the round (an other account to sign in again first), it's said after the rest.
     */
    private fun settle(read: Read) {
        val left = accounts.filter { it.marked == null }
        val tried = left.filter { it.asked }
        val skipped = left.filter { !it.asked }
        val marked = accounts.filter { it.marked != null }
        val later = if (skipped.isEmpty()) "" else "${whoAll(skipped).replaceFirstChar { it.uppercase() }} ${if (skipped.size == 1) "needs" else "need"} to sign in again before a scan marks them."
        // The first other account to sign in again, for the button.
        val out = left.firstOrNull { it.other && (!it.asked || it.answer?.optString("error") == "signedout") }
        val signInOut = out?.let { a -> "Sign in again" to { signInAgain(a) } }
        // Everyone asked is marked: only those to sign in first are left.
        if (tried.isEmpty()) return brief("Marked ${whoFew(marked)}", later, signInOut, ScanScreen.Mood.AIM)
        // What to say first: something to do (a sign-in, a password) before a code that only changed on the way.
        val lead = tried.sortedBy { if (it.answer?.optString("error") == "qr") 1 else 0 }.first()
        val error = lead.answer?.optString("error").orEmpty()
        if (error == "signedout" && !lead.other && marked.isEmpty()) return signIn()
        val typeIt = "Type it in Spectrum" to { openSpectrum(AttendanceCode(read.code.sessid, null).link()) }
        val button: Pair<String, () -> Unit>? = when {
            signInOut != null -> signInOut
            left.any { !it.other && it.answer?.optString("error") == "signedout" } -> "Sign in" to { openSpectrum("${Spectrum.SITE}/my/") }
            // The session's own page is the user's: no way there for the other accounts.
            !lead.other && error !in setOf("qr", "network", "closed", "notopen", "unreachable", "blocked") -> typeIt
            else -> null
        }
        val mood = if (tried.all { it.answer?.optString("error") == "qr" }) ScanScreen.Mood.AIM else ScanScreen.Mood.TROUBLE
        // Everyone asked ran into the same and nobody's marked: the session's trouble, said as for one.
        if (marked.isEmpty() && tried.map { it.answer?.optString("error") }.distinct().size == 1 && error != "signedout") {
            val (title, body) = problem(error, lead.answer?.optString("detail"))
            return brief(title, listOf(body, later).filter { it.isNotEmpty() }.joinToString(" "), button, mood)
        }
        val title = if (marked.isNotEmpty()) "Marked ${whoFew(marked)}" else problem(error, null).first
        // Those stopped by the same said once: "Not Aina and Tan Wei Ming yet: the code changed on the way."
        val body = (tried.groupBy(::reason).map { (why, list) -> "Not ${whoAll(list)} yet: $why." } + later).filter { it.isNotEmpty() }.joinToString(" ")
        brief(title, body, button, mood)
    }

    /** What stopped a session's marking, as a title and a line: for one account, or for all alike. */
    private fun problem(error: String, detail: String?): Pair<String, String> {
        val said = detail?.takeIf { it.isNotBlank() && !it.startsWith("no ") }
        return when (error) {
            // A rotating code goes stale every few seconds: this one did on the way. The next one is read by itself.
            "qr" -> "That code just changed" to "Keep it in the frame: the next one goes by itself."
            "password" -> "It needs the password" to "Spectrum didn't take the code's password. Type the one your lecturer shows."
            "network" -> "Only on UM's Wi-Fi" to "Spectrum takes this session from the campus network only. Join UM's Wi-Fi, then scan again."
            "closed", "notopen" -> "The session isn't open" to "Spectrum isn't taking attendance for it right now. Scan again once your lecturer opens it."
            "nostatus" -> "Spectrum offered no status" to "Mark it on the session's page instead."
            "signedout" -> "Sign in again" to "Microsoft wants the account to sign in again, then scan again."
            "unreachable", "blocked" -> "Couldn't reach Spectrum" to "Check your connection, then scan again."
            else -> "Spectrum didn't take it" to (said ?: "Scan again, or mark it on the session's page.")
        }
    }

    /** Why [a] isn't marked, in a few words after "Not you yet: ". */
    private fun reason(a: Account): String {
        val answer = a.answer ?: return "no answer"
        val said = answer.optString("detail").takeIf { it.isNotBlank() && !it.startsWith("no ") }
        return when (answer.optString("error")) {
            "qr" -> "the code changed on the way. Keep it in the frame"
            "password" -> "Spectrum didn't take the code's password"
            "network" -> "Spectrum takes this session from UM's Wi-Fi only"
            "closed", "notopen" -> "Spectrum isn't taking attendance for the session now"
            "nostatus" -> "Spectrum offered no status"
            "signedout" -> if (a.other) "Microsoft wants ${who(a)} to sign in again" else "Spectrum wants you to sign in again"
            "unreachable", "blocked" -> "couldn't reach Spectrum"
            else -> said?.trimEnd('.') ?: "Spectrum didn't take it"
        }
    }

    private fun marked() {
        done = true
        reading = false
        aiming = false
        main.removeCallbacks(backToAim)
        notification?.let { getSystemService(NotificationManager::class.java).cancel(it.hashCode()) }
        val answers = accounts.mapNotNull { it.marked }
        val already = answers.all { it.optBoolean("already") }
        val statuses = answers.map { it.optString("status").ifBlank { "present" }.lowercase() }.distinct()
        val course = courseOf(you.marked?.optInt("cmid") ?: 0) ?: what?.substringBefore(' ')
        val at = SpectrumStore.hm(System.currentTimeMillis())
        val said = when {
            others.isEmpty() -> if (already) "Spectrum had your attendance for this session." else "Spectrum recorded it at $at."
            already -> "Spectrum had attendance for ${whoAll(accounts)} already."
            statuses.size > 1 -> "Spectrum recorded " + accounts.joinToString("; ") { a -> "${who(a)} as ${a.marked!!.optString("status").ifBlank { "present" }.lowercase()}" } + " at $at."
            else -> "Spectrum recorded ${whoAll(accounts)} at $at."
        }
        Haptics.threshold(screen.view, true)
        screen.show(
            ScanScreen.Mood.DONE,
            if (already) "Marked already" else if (statuses.size == 1) "Marked ${statuses[0]}" else "Marked",
            listOfNotNull(course, said).joinToString(" · "),
            "Done" to { finish() },
        )
        closeCamera()
    }

    /** The course of the attendance activity [cmid], from the last sync. */
    private fun courseOf(cmid: Int): String? {
        if (cmid <= 0) return null
        val activities = SpectrumStore.json(this, "attendance-activities")
        val courseId = activities.keys().asSequence().firstOrNull { id -> activities.optJSONArray(id)?.objects()?.any { it.optInt("cmid") == cmid } == true } ?: return null
        return SpectrumStore.array(this, "courses").objects().firstOrNull { it.optInt("id").toString() == courseId }?.optString("code")?.ifBlank { null }
    }

    private fun signIn() {
        pageTrouble = "signedout"
        aiming = false
        screen.show(ScanScreen.Mood.TROUBLE, "Sign in to Spectrum", "Spectrum wants you to sign in again. Then come back here and scan.", "Sign in" to { openSpectrum("${Spectrum.SITE}/my/") })
    }

    // --- Spectrum, opened ahead --------------------------------------------------------------

    /**
     * Opens a small Spectrum page in a page nobody sees, so the user's sign-in is fresh when a code is read:
     * the code's link is then only one request away. A code read meanwhile waits for it.
     */
    @SuppressLint("SetJavaScriptEnabled")
    private fun warm() {
        web?.destroy()
        pageReady = false
        pageTrouble = null
        val load = ++loads
        val page = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(page, true)
        web = page
        page.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                if (view !== web) return
                val u = Uri.parse(url)
                lastHost = u.host.orEmpty()
                lastPath = u.path.orEmpty()
                if (lastHost != Uri.parse(Spectrum.SITE).host || lastPath.startsWith("/login/") || lastPath.startsWith("/auth/")) return
                pageReady = true
                pageTrouble = null
                send()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (view !== web || !request.isForMainFrame || pageReady) return
                pageTrouble = "unreachable"
                waiting?.let { waiting = null; answered(you, it, JSONObject().put("error", "unreachable").put("detail", error.description.toString())) }
            }
        }
        page.loadUrl(AccountService.PAGE)
        // Not on Spectrum by then: Microsoft (or Spectrum's own login page) wants the user, or Spectrum's out of reach.
        main.postDelayed({
            if (load != loads || pageReady) return@postDelayed
            pageTrouble = if (hostIn(lastHost, "microsoftonline.com", "live.com") || lastPath.startsWith("/login/")) "signedout" else "unreachable"
            waiting?.let { waiting = null; answered(you, it, JSONObject().put("error", pageTrouble)) }
        }, PAGE_WITHIN)
    }

    // --- the camera ------------------------------------------------------------------------------

    /** Opens the back camera into the preview and the frame reader, once the preview's there and the camera's allowed. */
    private fun openCamera() {
        if (cameraOn || !resumed || done || isFinishing || !texture.isAvailable || !hasCamera()) return
        val st = texture.surfaceTexture ?: return
        val cm = getSystemService(CameraManager::class.java)
        val id = runCatching {
            cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraMetadata.LENS_FACING_BACK }
                ?: cm.cameraIdList.firstOrNull()
        }.getOrNull() ?: return cameraTrouble()
        val traits = cm.getCameraCharacteristics(id)
        val map = traits.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return cameraTrouble()
        val frameSize = choose(map.getOutputSizes(ImageFormat.YUV_420_888), null)
        val preview = choose(map.getOutputSizes(SurfaceTexture::class.java), frameSize)
        previewSize = preview
        zoomRange = traits.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.let { max(1f, it.lower)..max(1f, min(it.upper, 10f)) } ?: 1f..1f
        val autofocus = traits.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.let { modes ->
            listOf(CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO, CameraMetadata.CONTROL_AF_MODE_AUTO).firstOrNull { it in modes }
        }
        st.setDefaultBufferSize(preview.width, preview.height)
        fit()
        val frames = ImageReader.newInstance(frameSize.width, frameSize.height, ImageFormat.YUV_420_888, 2)
        frames.setOnImageAvailableListener(::frame, readHandler)
        reader = frames
        cameraOn = true
        reading = !busy
        val mine = ++generation
        cameraHandler.post {
            try {
                cm.openCamera(id, object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        if (mine != generation) return camera.close()
                        device = camera
                        val surface = Surface(st)
                        previewSurface = surface
                        startSession(camera, surface, frames, autofocus)
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        camera.close()
                        if (device === camera) device = null
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        camera.close()
                        if (device === camera) device = null
                        if (mine == generation) main.post { cameraTrouble() }
                    }
                }, cameraHandler)
            } catch (e: Exception) {
                main.post { cameraTrouble() }
            }
        }
    }

    private fun startSession(camera: CameraDevice, preview: Surface, frames: ImageReader, autofocus: Int?) {
        val outputs = listOf(OutputConfiguration(preview), OutputConfiguration(frames.surface))
        val onCamera = Executor { cameraHandler.post(it) }
        runCatching {
            camera.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outputs, onCamera, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (device !== camera) return s.close()
                    session = s
                    request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                        addTarget(preview)
                        addTarget(frames.surface)
                        autofocus?.let { set(CaptureRequest.CONTROL_AF_MODE, it) }
                    }
                    repeat()
                }

                override fun onConfigureFailed(s: CameraCaptureSession) {
                    main.post { cameraTrouble() }
                }
            }))
        }.onFailure { main.post { cameraTrouble() } }
    }

    /** Camera thread: the preview request again, at the zoom pinched to. */
    private fun repeat() {
        val r = request ?: return
        val s = session ?: return
        if (zoomRange.endInclusive > 1f) r.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
        runCatching { s.setRepeatingRequest(r.build(), null, cameraHandler) }
    }

    private fun closeCamera() {
        if (!cameraOn) return
        cameraOn = false
        generation++
        val frames = reader
        reader = null
        cameraHandler.post {
            runCatching { session?.close() }
            runCatching { device?.close() }
            runCatching { frames?.close() } // a frame being read then fails, and is dropped
            previewSurface?.release()
            session = null
            device = null
            request = null
            previewSurface = null
        }
    }

    private fun cameraTrouble() {
        if (done) return
        aiming = false
        screen.show(ScanScreen.Mood.TROUBLE, "The camera didn't open", "Another app may be using it. Close that one, then come back here.", pageUrl?.let { url -> "Open in Spectrum" to { openSpectrum(url) } }, quiet = true)
    }

    /**
     * The biggest size up to 1920 × 1080 (a code across a lecture hall needs the pixels) in [like]'s shape,
     * else 16:9, else any.
     */
    private fun choose(sizes: Array<Size>, like: Size?): Size {
        val fits = sizes.filter { it.width <= 1920 && it.height <= 1080 }.ifEmpty { sizes.toList() }
        val aspect = like?.let { it.width.toFloat() / it.height } ?: (16f / 9f)
        return fits.filter { abs(it.width.toFloat() / it.height - aspect) < 0.02f }.maxByOrNull { it.width * it.height }
            ?: fits.maxBy { it.width * it.height }
    }

    /**
     * Fills the screen with the preview without stretching it, cutting off the sides as a camera app does.
     * Turned sideways (a tablet), it's turned back too.
     */
    private fun fit() {
        val size = previewSize ?: return
        val vw = texture.width.toFloat()
        val vh = texture.height.toFloat()
        if (vw <= 0f || vh <= 0f) return
        val cx = vw / 2
        val cy = vh / 2
        val m = Matrix()
        val rotation = display?.rotation ?: Surface.ROTATION_0
        if (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) {
            val view = RectF(0f, 0f, vw, vh)
            val buffer = RectF(0f, 0f, size.height.toFloat(), size.width.toFloat()).apply { offset(cx - centerX(), cy - centerY()) }
            m.setRectToRect(view, buffer, Matrix.ScaleToFit.FILL)
            val scale = max(vh / size.height, vw / size.width)
            m.postScale(scale, scale, cx, cy)
            m.postRotate(90f * (rotation - 2), cx, cy)
        } else {
            // Upright already, but stretched to the view: back to its own shape (portrait: height × width), filling it.
            val bw = size.height.toFloat()
            val bh = size.width.toFloat()
            val scale = max(vw / bw, vh / bh)
            m.setScale(bw * scale / vw, bh * scale / vh, cx, cy)
            if (rotation == Surface.ROTATION_180) m.postRotate(180f, cx, cy)
        }
        texture.setTransform(m)
    }

    /** Read thread: the newest frame's brightness, looked through for a code (harder every other frame). */
    private fun frame(r: ImageReader) {
        val image = runCatching { r.acquireLatestImage() }.getOrNull() ?: return
        val text = try {
            if (!reading) null else {
                val plane = image.planes[0]
                val bytes = plane.buffer
                val stride = plane.rowStride
                if (luma.size < stride * image.height) luma = ByteArray(stride * image.height)
                val n = min(bytes.remaining(), luma.size)
                bytes.get(luma, 0, n)
                QrDecoder.decodeFrame(luma, stride, image.width, image.height, hard = frames++ % 2 == 1)
            }
        } catch (e: Exception) {
            null // the reader closed under it, or a frame it couldn't take
        } finally {
            image.close()
        }
        if (text != null) main.post { scanned(text) }
    }

    companion object {
        const val EXTRA_WHAT = "what"
        const val EXTRA_WHY = "why"
        const val EXTRA_URL = "url"
        const val EXTRA_NOTIFICATION = "notification"
        private const val ASK_CAMERA = 1
        /** The same code isn't sent again within this, once answered (ms). */
        private const val SAME_AGAIN = 5_000L
        private const val ANSWER_WITHIN = 30_000L
        private const val PAGE_WITHIN = 30_000L
        /** An other account's page may still be opening (in its own time, [PAGE_WITHIN]) when the code comes. */
        private const val OTHER_WITHIN = 45_000L

        fun intent(c: Context) = Intent(c, ScanActivity::class.java)

        /**
         * The scanner for class [what] ("WIX1001 tutorial"), which auto attendance couldn't mark ([why]), from
         * its notification ([key], taken away once it's marked); [url] is the class's attendance page.
         */
        fun pending(c: Context, what: String, why: String, url: String, key: String): PendingIntent = PendingIntent.getActivity(
            c, "scan-$key".hashCode(),
            intent(c).putExtra(EXTRA_WHAT, what).putExtra(EXTRA_WHY, why).putExtra(EXTRA_URL, url).putExtra(EXTRA_NOTIFICATION, key)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}

/**
 * The scanner's face over the camera: a top bar like the web screens' (the class small in the accent,
 * "Scan to mark" in Big Shoulders, a Close pill), the [Finder] frame, a zoom badge while pinching and,
 * only when there's something to say, a card at the bottom ([show]; [clear] drops it away), with a button
 * when there's something to do. The camera isn't part of it, so the debug renderer can draw it alone.
 */
class ScanScreen(private val ui: Ui, what: String?, onClose: (View) -> Unit) {
    enum class Mood { AIM, WORKING, DONE, TROUBLE }

    val view: FrameLayout
    val finder = Finder(ui)
    private val bar: LinearLayout
    private val card: LinearLayout
    private val status: TextView
    private val body: TextView
    private val button: TextView
    private val zoom: TextView
    private val close: View
    private var mood: Mood? = null
    private val hideZoom = Runnable { zoom.animate().alpha(0f).setDuration(220).start() }

    init {
        val p = ui.p
        val c = ui.context
        close = ui.row(gap = 6f).apply {
            background = ui.pressable(ui.shape(p.text, 99f), 99f)
            setPadding(ui.dp(12), 0, ui.dp(14), 0)
            contentDescription = "Close"
            addView(ui.icon(R.drawable.ic_close, p.ground, 14f))
            addView(ui.text("Close", 14f, p.ground, ui.f.bodySemi))
            setOnClickListener { onClose(this) }
        }
        bar = ui.column().apply {
            // Dark behind the words at the top, fading into the picture.
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xB3000000.toInt(), 0x00000000))
            addView(ui.row().apply {
                setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(28))
                addView(ui.column().apply {
                    addView(ui.label(what ?: "Attendance", p.accentText, 10.5f))
                    addView(ui.text("Scan to mark", 30f, p.text, ui.f.sign), ui.wide(top = 3f))
                }, ui.grow())
                addView(FrameLayout(c).apply {
                    addView(close, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(40), Gravity.CENTER))
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(48)).apply { marginStart = ui.dp(12) })
            })
        }
        status = RollText(c).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            setTextColor(p.text)
            typeface = ui.f.sign
            includeFontPadding = false
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        body = RollText(c).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            setTextColor(p.muted)
            typeface = ui.f.body
            setLineSpacing(0f, 1.25f)
            maxLines = 6
            ellipsize = TextUtils.TruncateAt.END
        }
        button = ui.text("", 15f, p.accentInk, ui.f.bodySemi).apply {
            gravity = Gravity.CENTER
            minHeight = ui.dp(48)
            setPadding(ui.dp(16), 0, ui.dp(16), 0)
            background = ui.pressable(ui.shape(p.accent, 14f), 14f)
            visibility = View.GONE
        }
        card = ui.column().apply {
            background = ui.shape(p.surface, 24f)
            setPadding(ui.dp(20), ui.dp(20), ui.dp(20), ui.dp(20))
            isClickable = true // a press on the card doesn't reach the camera behind it
            visibility = View.INVISIBLE // until there's something to say ([show])
            addView(status)
            addView(body, ui.wide(top = 8f))
            addView(button, ui.wide(top = 16f))
        }
        zoom = ui.text("1×", 13f, p.text, ui.f.monoBold).apply {
            background = ui.shape(0x99000000.toInt(), 99f)
            setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(6))
            alpha = 0f
        }
        view = FrameLayout(c).apply {
            clipChildren = false
            addView(finder, FrameLayout.LayoutParams(-1, -1))
            addView(zoom, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
            addView(bar, FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
            addView(card, FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
                val m = ui.dp(12)
                setMargins(m, 0, m, m)
            })
        }
        // The zoom badge sits just under the frame.
        finder.onHole = { hole -> zoom.translationY = hole.bottom + ui.dp(16) }
    }

    /** Room for the status and navigation bars (and a cutout). */
    fun inset(left: Int, top: Int, right: Int, bottom: Int) {
        bar.setPadding(left, top, right, 0)
        (card.layoutParams as FrameLayout.LayoutParams).apply {
            val m = ui.dp(12)
            setMargins(m + left, 0, m + right, m + bottom)
        }
        card.requestLayout()
    }

    /** The bar and the card rise in; then the status and its line roll over as they change. */
    fun enter() {
        Motion.enter(bar, ui.dp(12).toFloat())
        if (Motion.enabled) {
            close.alpha = 0f
            close.post {
                close.scaleX = 0.5f
                close.scaleY = 0.5f
                close.animate().scaleX(1f).scaleY(1f).alpha(1f).setStartDelay(160).spring(Motion.BOUNCY).start()
            }
        }
        view.post {
            (status as RollText).rolls = true
            (body as RollText).rolls = true
        }
    }

    /**
     * What's going on: the frame's [mood], a [title] and its [line], and an optional button (its label and
     * what it does): in the accent, or grey when [quiet] (another way round, while scanning is still the way).
     */
    fun show(mood: Mood, title: String, line: String, action: Pair<String, () -> Unit>?, quiet: Boolean = false) {
        // Coming back up, its words are set as they are, then the card rises with them.
        val rising = card.visibility != View.VISIBLE || cardGoing
        if (rising) {
            (status as RollText).rolls = false
            (body as RollText).rolls = false
        }
        status.text = title
        status.visibility = if (title.isEmpty()) View.GONE else View.VISIBLE
        (body.layoutParams as LinearLayout.LayoutParams).topMargin = if (title.isEmpty()) 0 else ui.dp(8)
        body.text = line
        body.visibility = if (line.isEmpty()) View.GONE else View.VISIBLE
        val was = button.visibility == View.VISIBLE && !rising
        if (action == null) button.visibility = View.GONE
        else {
            button.background = ui.pressable(ui.shape(if (quiet) ui.p.surface2 else ui.p.accent, 14f), 14f)
            button.setTextColor(if (quiet) ui.p.text else ui.p.accentInk)
            button.text = action.first
            button.contentDescription = action.first
            button.setOnClickListener { Haptics.tick(it); action.second() }
            button.visibility = View.VISIBLE
            if (!was && view.isLaidOut) Motion.pop(button, 0.9f)
        }
        (button.layoutParams as LinearLayout.LayoutParams).topMargin = if (title.isEmpty() && line.isEmpty()) 0 else ui.dp(16)
        if (rising) {
            cardGoing = false
            card.animate().cancel()
            card.alpha = 1f
            card.visibility = View.VISIBLE
            Motion.riseIn(card, ui.dp(40).toFloat())
            view.post {
                (status as RollText).rolls = true
                (body as RollText).rolls = true
            }
        }
        setMood(mood)
    }

    /** Nothing to say: the card drops away, leaving the camera and the frame ([mood]). */
    fun clear(mood: Mood = Mood.AIM) {
        setMood(mood)
        if (card.visibility != View.VISIBLE || cardGoing) return
        cardGoing = true
        if (!Motion.enabled || !card.isLaidOut) return dropped()
        card.animate().translationY(card.height / 2f).alpha(0f).setDuration(180).setInterpolator(Motion.EXIT).withEndAction { if (cardGoing) dropped() }.start()
    }

    private fun dropped() {
        cardGoing = false
        card.visibility = View.INVISIBLE
        card.translationY = 0f
        card.alpha = 1f
    }

    /** The card is dropping away ([clear]). */
    private var cardGoing = false

    private fun setMood(mood: Mood) {
        if (mood == this.mood) return
        this.mood = mood
        finder.mood(mood)
    }

    /** Every move at its end, at once (for a still of a state); with [pulseAt], the frame [pulseAt] ms into its pulse. */
    fun settle(pulseAt: Float? = null) {
        finder.settle()
        pulseAt?.let(finder::pose)
        card.animate().cancel()
        card.translationY = 0f
        card.alpha = 1f
    }

    /** The zoom pinched to, for a moment. */
    fun showZoom(z: Float) {
        zoom.text = if (z < 9.95f) "%.1f×".format(z) else "${z.toInt()}×"
        zoom.animate().cancel()
        zoom.alpha = 1f
        zoom.removeCallbacks(hideZoom)
        zoom.postDelayed(hideZoom, 900)
    }
}

/**
 * Where to hold the code: a rounded square's corners in the accent over the camera, nothing dimmed around it.
 * Aiming, the corners pulse like a heartbeat ([pulse]); marking, they close in and the square glows; done, a
 * tick pops up in an accent disc; trouble, the corners go white and shake their heads.
 */
@SuppressLint("ViewConstructor")
class Finder(private val ui: Ui) : View(ui.context) {
    private val corners = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = ui.dp(5f).toFloat()
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = ui.p.accent
    }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ui.p.accent }
    private val disc = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ui.p.accent }
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = ui.p.accentInk
    }
    private val path = Path()
    private val hole = RectF()
    /** Told where the square is, once it's laid out. */
    var onHole: ((RectF) -> Unit)? = null

    /** How far in the corners are (1: at the square's edge). */
    private var squeeze = 1f
    /** The accent glow inside the square, 0 to 1. */
    private var lit = 0f
    /** The tick's disc, 0 (none) to 1. */
    private var ticked = 0f
    /** The corners' sideways shake, px. */
    private var shake = 0f
    private var breathing: ValueAnimator? = null
    private val moves = mutableListOf<ValueAnimator>()
    private var mood = ScanScreen.Mood.AIM

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val side = min(w * 0.7f, h * 0.36f)
        val cx = w / 2f
        val cy = h * 0.42f
        hole.set(cx - side / 2, cy - side / 2, cx + side / 2, cy + side / 2)
        onHole?.invoke(hole)
    }

    override fun onDetachedFromWindow() {
        stopAll()
        super.onDetachedFromWindow()
    }

    private fun stopAll() {
        breathing?.cancel()
        breathing = null
        moves.forEach { it.cancel() }
        moves.clear()
    }

    /**
     * The frame's size [ms] into a pulse: out to [OUT] in 170 ms, in to [IN] in the next 170, back to 1 in 170,
     * then still (measured off Google's scanner on the 9 Pro: +5% and −3% every 1.5 s; here a little more, and quicker).
     */
    private fun pulse(ms: Float): Float {
        fun ease(t: Float) = 1f - (1f - t) * (1f - t) // fast, then slowing
        fun smooth(t: Float) = t * t * (3f - 2f * t)
        return when {
            ms < 170f -> 1f + (OUT - 1f) * ease(ms / 170f)
            ms < 340f -> OUT + (IN - OUT) * smooth((ms - 170f) / 170f)
            ms < 510f -> IN + (1f - IN) * ease((ms - 340f) / 170f)
            else -> 1f
        }
    }

    private companion object {
        const val PULSE_MS = 1400L
        const val OUT = 1.06f
        const val IN = 0.97f
    }

    /** For a still: the frame held [ms] into its pulse. */
    fun pose(ms: Float) {
        squeeze = pulse(ms)
        invalidate()
    }

    /** Every move at its end, the breathing at rest. */
    fun settle() {
        moves.toList().forEach { it.end() }
        breathing?.cancel()
        breathing = null
        if (mood == ScanScreen.Mood.AIM) squeeze = 1f
        invalidate()
    }

    /** Springs [from] → [to] with [spring], each step through [set]. */
    private fun move(from: Float, to: Float, spring: Motion.Spring, delay: Long = 0, set: (Float) -> Unit) {
        if (!Motion.enabled) return set(to)
        moves += ValueAnimator.ofFloat(from, to).apply {
            interpolator = spring
            duration = spring.duration
            startDelay = delay
            addUpdateListener { set(it.animatedValue as Float); invalidate() }
            start()
        }
    }

    fun mood(m: ScanScreen.Mood) {
        mood = m
        stopAll()
        when (m) {
            ScanScreen.Mood.AIM -> {
                corners.color = ui.p.accent
                move(squeeze, 1f, Motion.SETTLE) { squeeze = it }
                move(lit, 0f, Motion.QUICK) { lit = it }
                move(ticked, 0f, Motion.QUICK) { ticked = it }
                shake = 0f
                // A heartbeat, as Google's code scanner does: still, then the corners leap out, snap back in
                // past their place and settle, half a second of each [PULSE_MS].
                if (Motion.enabled) breathing = ValueAnimator.ofFloat(0f, PULSE_MS.toFloat()).apply {
                    duration = PULSE_MS
                    startDelay = 400
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = android.view.animation.LinearInterpolator()
                    addUpdateListener { squeeze = pulse(it.animatedValue as Float); invalidate() }
                    start()
                }
            }
            ScanScreen.Mood.WORKING -> {
                corners.color = ui.p.accent
                move(squeeze, 0.9f, Motion.BOUNCY) { squeeze = it }
                move(lit, 1f, Motion.SMOOTH) { lit = it }
                shake = 0f
            }
            ScanScreen.Mood.DONE -> {
                corners.color = ui.p.accent
                move(squeeze, 0.84f, Motion.SETTLE) { squeeze = it }
                move(lit, 0f, Motion.SMOOTH) { lit = it }
                move(0f, 1f, Motion.BOUNCY, delay = 60) { ticked = it }
                shake = 0f
            }
            ScanScreen.Mood.TROUBLE -> {
                corners.color = ui.p.text
                move(squeeze, 1f, Motion.SETTLE) { squeeze = it }
                move(lit, 0f, Motion.QUICK) { lit = it }
                move(ticked, 0f, Motion.QUICK) { ticked = it }
                // A no: left, right, left, settling.
                if (Motion.enabled) moves += ValueAnimator.ofFloat(0f, -1f, 0.8f, -0.5f, 0.25f, 0f).apply {
                    duration = 520
                    addUpdateListener { shake = ui.dp(9f) * (it.animatedValue as Float); invalidate() }
                    start()
                }
            }
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (hole.isEmpty) return
        val r = ui.dp(28f).toFloat()
        if (lit > 0f) {
            glow.alpha = (lit * 0.22f * 255).toInt()
            canvas.drawRoundRect(hole, r, r, glow)
        }

        canvas.save()
        canvas.translate(shake, 0f)
        canvas.scale(squeeze, squeeze, hole.centerX(), hole.centerY())
        val len = ui.dp(46f).toFloat()
        path.reset()
        path.fillType = Path.FillType.WINDING
        val (l, t, rt, b) = listOf(hole.left, hole.top, hole.right, hole.bottom)
        // Each corner: along one edge, round the corner, along the other.
        path.moveTo(l, t + len); path.lineTo(l, t + r); path.quadTo(l, t, l + r, t); path.lineTo(l + len, t)
        path.moveTo(rt - len, t); path.lineTo(rt - r, t); path.quadTo(rt, t, rt, t + r); path.lineTo(rt, t + len)
        path.moveTo(rt, b - len); path.lineTo(rt, b - r); path.quadTo(rt, b, rt - r, b); path.lineTo(rt - len, b)
        path.moveTo(l + len, b); path.lineTo(l + r, b); path.quadTo(l, b, l, b - r); path.lineTo(l, b - len)
        canvas.drawPath(path, corners)
        canvas.restore()

        if (ticked > 0.001f) {
            val cx = hole.centerX()
            val cy = hole.centerY()
            val radius = hole.width() * 0.26f
            canvas.save()
            canvas.scale(ticked, ticked, cx, cy)
            canvas.drawCircle(cx, cy, radius, disc)
            tick.strokeWidth = radius * 0.16f
            path.reset()
            path.moveTo(cx - radius * 0.42f, cy + radius * 0.02f)
            path.lineTo(cx - radius * 0.1f, cy + radius * 0.34f)
            path.lineTo(cx + radius * 0.46f, cy - radius * 0.3f)
            canvas.drawPath(path, tick)
            canvas.restore()
        }
    }
}
