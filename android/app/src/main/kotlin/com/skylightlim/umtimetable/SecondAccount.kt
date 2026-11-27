package com.skylightlim.umtimetable

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * A second SiswaMail account, signed in only so that one scan of the lecturer's QR code ([ScanActivity])
 * marks it as well as the user. The app never syncs it or reads its Spectrum: no token, no courses, no
 * notifications, no auto attendance. All it keeps of it is the name Spectrum's page shows once signed in,
 * so Settings and the scanner can say who it is.
 *
 * Its web pages run in a process of their own (":second": [SecondSignInActivity] and [SecondAccountService]),
 * where WebView keeps a folder of its own ([SUFFIX]): its cookies, and so its Spectrum and Microsoft
 * sign-ins, never mix with the user's, which stay in the app's main process.
 */
object SecondAccount {
    /** The second process's WebView folders: app_webview_second, and its cache in cache/webview_second. */
    const val SUFFIX = "second"
    private const val FILE = "second-account.json"

    private fun file(c: Context) = File(c.filesDir, FILE)

    /** Whether one is signed in. */
    fun signedIn(c: Context) = file(c).exists()

    /** Its name as Spectrum shows it ("" when the page didn't say); null with none signed in. */
    fun name(c: Context): String? = runCatching { JSONObject(file(c).readText()).optString("name") }.getOrNull()

    /** Second process: signed in as [name]. */
    internal fun save(c: Context, name: String) =
        file(c).writeText(JSONObject().put("name", name).put("since", System.currentTimeMillis()).toString())

    private var inProcess = false

    /**
     * Run first by everything in the second process, before it makes any WebView: its pages get their own
     * folder. Without it, they'd take the main process's and Android would stop the app.
     */
    @Synchronized
    fun intoProcess() {
        if (inProcess) return
        inProcess = true
        WebView.setDataDirectorySuffix(SUFFIX)
    }

    /**
     * Signed out on this phone, from the main process (Settings' Remove, or the user's own Sign out): the second
     * process ends if it's running, then the account's name, cookies, storage and cache go.
     */
    fun forget(c: Context) {
        val process = "${c.packageName}:$SUFFIX"
        c.getSystemService(ActivityManager::class.java).runningAppProcesses
            ?.filter { it.processName == process }?.forEach { Process.killProcess(it.pid) }
        file(c).delete()
        File(c.dataDir, "app_webview_$SUFFIX").deleteRecursively()
        File(c.cacheDir, "webview_$SUFFIX").deleteRecursively()
    }
}

/**
 * Signs in the second account ([SecondAccount]), in the second process: Spectrum's own sign-in, through
 * Microsoft, in a page with the second account's cookies only. Once Spectrum's page is past the sign-in,
 * its footer ("You are logged in as …", Moodle's logininfo) gives the account's name: nothing else is read.
 */
class SecondSignInActivity : WebScreen() {
    private var done = false
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        SecondAccount.intoProcess()
        super.onCreate(savedInstanceState)
        setUp(
            "Second account", "Sign in", "Cancel",
            "Sign in with the other SiswaMail. It's only marked when you scan a QR code: the app doesn't sync or read its Spectrum. At \"Stay signed in?\" choose Yes.",
        )
        web.loadUrl(SecondAccountService.PAGE)
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun pageFinished(url: String) {
        val u = Uri.parse(url)
        val path = u.path.orEmpty()
        if (done || u.host != Uri.parse(Spectrum.SITE).host || path.startsWith("/login/") || path.startsWith("/auth/")) return
        done = true
        web.evaluateJavascript(NAME) { raw ->
            val name = runCatching { JSONArray("[$raw]").optString(0) }.getOrDefault("").replace(Regex("\\s+"), " ").trim().take(80)
            SecondAccount.save(this, name)
            CookieManager.getInstance().flush()
            web.visibility = View.INVISIBLE
            title.text = "Signed in"
            status.text = "${name.ifEmpty { "The second account" }} is marked with you when you scan."
            main.postDelayed({
                setResult(RESULT_OK)
                finish()
            }, 1_400)
        }
    }

    private companion object {
        /** The name in Moodle's footer, "You are logged in as <a href=…/user/profile.php?id=…>Name</a>". */
        const val NAME = """(() => { const a = document.querySelector('.logininfo a[href*="/user/profile.php"]'); return a ? a.textContent : ''; })()"""
    }
}

/**
 * The second account's hidden Spectrum page, in the second process, for the scanner in the main one
 * ([SecondAccountLink]). Bound, it opens a small Spectrum page with the second account's sign-in (Microsoft
 * signs it in again when Spectrum's session has run out), so a scanned code's link is one request away; then
 * it marks with each link sent, by the same script as the user's ([AutoAttendance.ask]). It tells the scanner
 * how the page is: "loading", "ready", or why not, "signedout" (Microsoft wants the account's owner) or
 * "unreachable". One link at a time: a newer one waiting replaces an older.
 */
class SecondAccountService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val messenger = Messenger(Handler(Looper.getMainLooper()) { m -> take(m); true })
    private var web: WebView? = null
    private var loads = 0
    private var ready = false
    private var trouble: String? = null
    private var lastHost = ""
    private var lastPath = ""
    /** Told how the page is: the scanner. */
    private var client: Messenger? = null
    /** The link waiting to be marked: its number and who asked. */
    private var waiting: Triple<String, Int, Messenger?>? = null
    private var asking = false

    override fun onCreate() {
        SecondAccount.intoProcess()
        super.onCreate()
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        web?.destroy()
        web = null
        super.onDestroy()
    }

    private fun take(m: Message) {
        when (m.what) {
            // Opened again unless it's ready: a page still on Microsoft's sign-in from before the account signed in again would wait it out.
            WARM -> {
                client = m.replyTo
                if (!ready) warm() else tell()
            }
            MARK -> {
                val link = m.data?.getString(LINK) ?: return
                waiting?.let { (_, id, to) -> reply(to, id, JSONObject().put("error", "failed").put("detail", "a newer code came")) }
                waiting = Triple(link, m.arg1, m.replyTo)
                if (ready) send() else if (trouble != null) warm()
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun warm() {
        web?.destroy()
        ready = false
        trouble = null
        asking = false
        val load = ++loads
        val page = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(page, true)
        web = page
        page.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                if (view !== web || ready) return
                val u = Uri.parse(url)
                lastHost = u.host.orEmpty()
                lastPath = u.path.orEmpty()
                if (lastHost != Uri.parse(Spectrum.SITE).host || lastPath.startsWith("/login/") || lastPath.startsWith("/auth/")) return
                ready = true
                tell()
                send()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (view !== web || !request.isForMainFrame || ready) return
                fail("unreachable", error.description.toString())
            }
        }
        tell()
        page.loadUrl(PAGE)
        // Not on Spectrum by then: Microsoft (or Spectrum's own login page) wants the account's owner, or Spectrum's out of reach.
        main.postDelayed({
            if (load != loads || ready || trouble != null) return@postDelayed
            fail(if (hostIn(lastHost, "microsoftonline.com", "live.com") || lastPath.startsWith("/login/")) "signedout" else "unreachable", null)
        }, PAGE_WITHIN)
    }

    private fun fail(why: String, detail: String?) {
        trouble = why
        tell()
        waiting?.let { (_, id, to) ->
            waiting = null
            reply(to, id, JSONObject().put("error", why).apply { detail?.let { put("detail", it) } })
        }
    }

    private fun send() {
        val page = web ?: return
        val (link, id, to) = waiting ?: return
        if (!ready || asking) return
        waiting = null
        asking = true
        val load = loads
        AutoAttendance.ask(page, dry = false, link = link) { answer ->
            main.post {
                if (load != loads) return@post
                asking = false
                reply(to, id, answer)
                send()
            }
        }
    }

    private fun tell() {
        val to = client ?: return
        runCatching { to.send(Message.obtain(null, STATE).apply { data = Bundle().apply { putString(KEY, if (ready) "ready" else trouble ?: "loading") } }) }
    }

    private fun reply(to: Messenger?, id: Int, answer: JSONObject) {
        to ?: return
        runCatching { to.send(Message.obtain(null, ANSWER, id, 0).apply { data = Bundle().apply { putString(KEY, answer.toString()) } }) }
    }

    companion object {
        /** The page kept open, and where the sign-in starts: one of Spectrum's smallest, a list of links. */
        val PAGE = "${Spectrum.SITE}/user/preferences.php"
        /** Messages: from the scanner, open the page (and be told how it is) and mark a link; to it, how the page is and an answer. */
        const val WARM = 1
        const val MARK = 2
        const val STATE = 3
        const val ANSWER = 4
        const val LINK = "link"
        const val KEY = "value"
        private const val PAGE_WITHIN = 30_000L
    }
}

/**
 * The scanner's line to the second account's page ([SecondAccountService]), bound while the scanner is open.
 * [onState] hears how that page is ("loading", "ready", "signedout", "unreachable"); [mark] sends a code's link
 * and hands Spectrum's answer back, on the main thread. The process ending says "unreachable", and Android
 * starts it again.
 */
class SecondAccountLink(private val context: Context, private val onState: (String) -> Unit) {
    private var service: Messenger? = null
    private var asks = 0
    /** The answer awaited: its ask's number and who gets it. */
    private var pending: Pair<Int, (JSONObject) -> Unit>? = null
    /** A link sent before the service was there. */
    private var queued: String? = null
    private val incoming = Messenger(Handler(Looper.getMainLooper()) { m ->
        when (m.what) {
            SecondAccountService.STATE -> onState(m.data?.getString(SecondAccountService.KEY) ?: "loading")
            SecondAccountService.ANSWER -> pending?.takeIf { it.first == m.arg1 }?.let { (_, done) ->
                pending = null
                done(runCatching { JSONObject(m.data?.getString(SecondAccountService.KEY) ?: "") }.getOrElse { JSONObject().put("error", "failed").put("detail", "unreadable answer") })
            }
        }
        true
    })
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service = Messenger(binder)
            post(SecondAccountService.WARM, null)
            queued?.let { queued = null; post(SecondAccountService.MARK, it) }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service = null
            onState("unreachable")
            pending?.let { (_, done) ->
                pending = null
                done(JSONObject().put("error", "unreachable").put("detail", "the second account's page closed"))
            }
        }
    }

    fun bind() = context.bindService(Intent(context, SecondAccountService::class.java), connection, Context.BIND_AUTO_CREATE)

    fun unbind() {
        pending = null
        runCatching { context.unbindService(connection) }
    }

    /** Opens the page again (after the account signed in again), and says how it is. */
    fun warm() = post(SecondAccountService.WARM, null)

    /** Marks the second account with [link]; [done] gets Spectrum's answer. A newer [mark] drops an older one's answer. */
    fun mark(link: String, done: (JSONObject) -> Unit) {
        pending = ++asks to done
        if (service == null) queued = link else post(SecondAccountService.MARK, link)
    }

    private fun post(what: Int, link: String?) {
        val to = service ?: return
        runCatching {
            to.send(Message.obtain(null, what, asks, 0).apply {
                replyTo = incoming
                if (link != null) data = Bundle().apply { putString(SecondAccountService.LINK, link) }
            })
        }
    }
}
