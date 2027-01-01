package com.mkvip.manikbrowser

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ComponentCallbacks2
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.Gravity
import android.view.View
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.webkit.ProfileStore
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

class MainActivity : AppCompatActivity() {

    private lateinit var webViews: List<WebView>
    private lateinit var paneFrames: List<FrameLayout>
    private lateinit var paneContainers: List<LinearLayout>
    private lateinit var row1: LinearLayout
    private lateinit var row2: LinearLayout
    private lateinit var btnExt: Button
    private lateinit var btnEndOne: Button
    private lateinit var statusText: TextView
    private lateinit var boosterJs: String

    private val mainHandler = Handler(Looper.getMainLooper())
    private val paneLoaded = BooleanArray(4) { false }
    private val popupContainers = arrayOfNulls<FrameLayout>(4)
    private val popupWebViews = arrayOfNulls<WebView>(4)
    private var pendingPermRequest: PermissionRequest? = null

    private val borderColors = listOf("#06B6D4", "#8B5CF6", "#10B981", "#FACC15")
    private val defaultBorder = "#CBD5E1"
    private val messengerUrl = "https://www.messenger.com/login"
    private val desktopUserAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    private var selectedIndex = 3
    private var expandedIndex = -1
    private var multiProfileSupported = false
    private var docStartSupported = false
    private var offscreenSupported = false

    // Real-time DSP & Call Mic state synced across all 4 WebViews + call popups
    private var micOn = true
    private var micBoostPercent = 535
    private var audioBoostPercent = 535
    private var speakerBoostPercent = 100
    private var bassDb = 0
    private var loopAudio = true
    private var monitorAudio = true
    private var applyAll4 = true

    @Volatile private var lastAudioName: String? = null
    @Volatile private var streamAudioFile: File? = null
    @Volatile private var streamAudioMime: String = "audio/mpeg"
    @Volatile private var audioVersion = 0
    private var loadedZipName: String? = null
    private var loadedZipScripts = mutableListOf<String>()

    // Stream straight from disk via shouldInterceptRequest: supports 100 MB - 250 MB+ with near-zero RAM!
    private val maxAudioBytes = 250L * 1024L * 1024L
    private val localAudioMarker = "/__mk_local_audio__/"

    private val audioPicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            handleAudioUriAsync(uri)
        }
    }

    private val zipPicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            handleZipUriAsync(uri)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        requestAudioPermissions()
        boosterJs = assets.open("mk_booster.js").bufferedReader().use { it.readText() }

        row1 = findViewById(R.id.row1)
        row2 = findViewById(R.id.row2)
        btnExt = findViewById(R.id.btnExt)
        btnEndOne = findViewById(R.id.btnEndOne)
        statusText = findViewById(R.id.profileStatus)

        paneContainers = listOf(
            findViewById(R.id.pane1),
            findViewById(R.id.pane2),
            findViewById(R.id.pane3),
            findViewById(R.id.pane4)
        )

        paneFrames = listOf(
            findViewById(R.id.paneFrame1),
            findViewById(R.id.paneFrame2),
            findViewById(R.id.paneFrame3),
            findViewById(R.id.paneFrame4)
        )

        webViews = listOf(
            findViewById(R.id.web1),
            findViewById(R.id.web2),
            findViewById(R.id.web3),
            findViewById(R.id.web4)
        )

        multiProfileSupported = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        docStartSupported = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        offscreenSupported = WebViewFeature.isFeatureSupported(WebViewFeature.OFF_SCREEN_PRERASTER)
        if (!multiProfileSupported) {
            statusText.text = "Update Android System WebView for 4 logins"
        }

        val loginIds = listOf(R.id.login1, R.id.login2, R.id.login3, R.id.login4)
        val reloadIds = listOf(R.id.reload1, R.id.reload2, R.id.reload3, R.id.reload4)
        val expandIds = listOf(R.id.expand1, R.id.expand2, R.id.expand3, R.id.expand4)

        webViews.forEachIndexed { idx, wv ->
            configureWebView(wv, idx, isPopup = false)

            findViewById<TextView>(loginIds[idx]).setOnClickListener {
                selectPane(idx)
                closePopup(idx)
                loadPaneIfNeeded(idx, forceUrl = messengerUrl)
                Toast.makeText(this, "Account #${idx + 1}: Loading Messenger", Toast.LENGTH_SHORT).show()
            }

            findViewById<TextView>(reloadIds[idx]).setOnClickListener {
                selectPane(idx)
                if (!paneLoaded[idx]) {
                    loadPaneIfNeeded(idx, forceUrl = messengerUrl)
                } else {
                    (popupWebViews[idx] ?: wv).reload()
                }
            }

            findViewById<TextView>(expandIds[idx]).setOnClickListener {
                loadPaneIfNeeded(idx)
                toggleExpandPane(idx)
            }
        }

        selectPane(0)

        // FAST STAGGERED BOOT: Prevents 4 Chrome renderers from freezing/crashing RAM at startup!
        loadPaneIfNeeded(0)
        mainHandler.postDelayed({ loadPaneIfNeeded(1) }, 1200L)
        mainHandler.postDelayed({ loadPaneIfNeeded(2) }, 2400L)
        mainHandler.postDelayed({ loadPaneIfNeeded(3) }, 3600L)

        findViewById<Button>(R.id.btnAudio).setOnClickListener {
            audioPicker.launch("audio/*")
        }

        btnExt.setOnClickListener {
            showBoosterExtDialog()
        }

        // 1-TAP ALL CALL: Clicks Join / Answer / Start Call across ALL 4 accounts + keep alive!
        findViewById<Button>(R.id.btnAllCall).setOnClickListener {
            CallKeepAliveService.start(this, "All 4 calls active — tap to return")
            syncAllBoosterParams()
            allActiveViews().forEach { wv ->
                wv.evaluateJavascript("window.__mkJoinOrStartCall && window.__mkJoinOrStartCall();", null)
            }
            Toast.makeText(this, "All Call triggered on all 4 IDs!", Toast.LENGTH_SHORT).show()
        }

        // 1-TAP ALL AUDIO: Instantly replays cached audio across ALL 4 IDs with zero lag!
        findViewById<Button>(R.id.btnAllAudio).setOnClickListener {
            CallKeepAliveService.start(this, "All 4 audio & calls active")
            playAllAudioInstant()
        }

        // 1-TAP PICK UP: Answers incoming calls across ALL 4 accounts + syncs booster
        findViewById<Button>(R.id.btnPickUp).setOnClickListener {
            CallKeepAliveService.start(this, "Call active in background — tap to return")
            syncAllBoosterParams()
            allActiveViews().forEach { wv ->
                wv.evaluateJavascript("window.__mkPickUpCall && window.__mkPickUpCall();", null)
            }
            Toast.makeText(this, "Pick Up triggered on all 4 IDs!", Toast.LENGTH_SHORT).show()
        }

        btnEndOne.setOnClickListener {
            activeViewsFor(selectedIndex).forEach { wv ->
                wv.evaluateJavascript("window.__mkEndCall && window.__mkEndCall();", null)
            }
            closePopup(selectedIndex)
            Toast.makeText(this, "Ended call/audio on Account #${selectedIndex + 1}", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnEndAll).setOnClickListener {
            for (i in 0..3) {
                activeViewsFor(i).forEach { wv ->
                    wv.evaluateJavascript("window.__mkEndCall && window.__mkEndCall();", null)
                }
                closePopup(i)
            }
            CallKeepAliveService.stop(this)
            Toast.makeText(this, "Ended all calls & stopped audio on all 4", Toast.LENGTH_SHORT).show()
        }

        val btnMic = findViewById<Button>(R.id.btnMic)
        btnMic.setOnClickListener {
            micOn = !micOn
            syncAllBoosterParams()
            btnMic.text = if (micOn) "Mic ON" else "Mic OFF"
            Toast.makeText(
                this,
                if (micOn) "Live mic ON ($micBoostPercent%)" else "Real mic muted (audio still plays)",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun loadPaneIfNeeded(idx: Int, forceUrl: String? = null) {
        if (isDestroyed || isFinishing) return
        if (forceUrl != null) {
            paneLoaded[idx] = true
            webViews[idx].loadUrl(forceUrl)
            return
        }
        if (!paneLoaded[idx]) {
            paneLoaded[idx] = true
            webViews[idx].loadUrl(messengerUrl)
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun configureWebView(wv: WebView, idx: Int, isPopup: Boolean) {
        wv.setLayerType(View.LAYER_TYPE_HARDWARE, null)

        if (multiProfileSupported) {
            val profileName = "mk_account_${idx + 1}"
            ProfileStore.getInstance().getOrCreateProfile(profileName)
            WebViewCompat.setProfile(wv, profileName)
            val profileCookies = ProfileStore.getInstance().getProfile(profileName)?.cookieManager
            profileCookies?.setAcceptCookie(true)
            profileCookies?.setAcceptThirdPartyCookies(wv, true)
        } else {
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
        }

        if (docStartSupported) {
            WebViewCompat.addDocumentStartJavaScript(wv, boosterJs, setOf("*"))
        }

        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            userAgentString = desktopUserAgent
            if (offscreenSupported) {
                WebSettingsCompat.setOffscreenPreRaster(this, false)
            }
        }

        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val reqUrl = request?.url?.toString() ?: return super.shouldInterceptRequest(view, request)
                if (reqUrl.contains(localAudioMarker)) {
                    return serveLocalAudioStream(request)
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                view ?: return
                view.evaluateJavascript(
                    "if(!window.__mkCallBoosterInstalled){" + boosterJs + "}",
                    null
                )
                syncBoosterParamsOn(view)
                loadedZipScripts.forEach { script ->
                    view.evaluateJavascript(script, null)
                }
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest?) {
                if (request == null) return
                runOnUiThread {
                    val hasAudio = ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        Manifest.permission.RECORD_AUDIO
                    ) == PackageManager.PERMISSION_GRANTED
                    if (hasAudio) {
                        request.grant(request.resources)
                    } else {
                        pendingPermRequest = request
                        requestAudioPermissions()
                    }
                }
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                closePopup(idx)

                val popupWv = WebView(this@MainActivity)
                configureWebView(popupWv, idx, isPopup = true)

                val wrapper = FrameLayout(this@MainActivity).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                    setBackgroundColor(Color.WHITE)
                }
                wrapper.addView(
                    popupWv,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                )

                val closeBtn = TextView(this@MainActivity).apply {
                    text = "✕"
                    setTextColor(Color.WHITE)
                    textSize = 12f
                    gravity = Gravity.CENTER
                    setBackgroundColor(Color.parseColor("#CCF43F5E"))
                    val size = (26 * resources.displayMetrics.density).toInt()
                    layoutParams = FrameLayout.LayoutParams(size, size, Gravity.TOP or Gravity.END).apply {
                        setMargins(0, 6, 6, 0)
                    }
                    setOnClickListener { closePopup(idx) }
                }
                wrapper.addView(closeBtn)

                popupContainers[idx] = wrapper
                popupWebViews[idx] = popupWv
                paneFrames[idx].addView(wrapper)

                transport.webView = popupWv
                resultMsg.sendToTarget()
                return true
            }

            override fun onCloseWindow(window: WebView?) {
                if (isPopup) {
                    closePopup(idx)
                }
            }
        }

        wv.setOnTouchListener { _, _ ->
            selectPane(idx)
            loadPaneIfNeeded(idx)
            false
        }
    }

    private fun closePopup(idx: Int) {
        val wrapper = popupContainers[idx]
        val pWv = popupWebViews[idx]
        if (pWv != null) {
            try {
                pWv.evaluateJavascript("window.__mkStopInjectedAudio && window.__mkStopInjectedAudio();", null)
                pWv.stopLoading()
                pWv.loadUrl("about:blank")
                pWv.destroy()
            } catch (_: Exception) {}
        }
        if (wrapper != null) {
            paneFrames[idx].removeView(wrapper)
        }
        popupContainers[idx] = null
        popupWebViews[idx] = null
    }

    private fun activeViewsFor(idx: Int): List<WebView> {
        return listOfNotNull(webViews[idx], popupWebViews[idx])
    }

    private fun allActiveViews(): List<WebView> {
        val out = mutableListOf<WebView>()
        for (i in 0..3) {
            if (paneLoaded[i]) out.add(webViews[i])
            popupWebViews[i]?.let { out.add(it) }
        }
        return out
    }

    // Prefer 1 active audio target per account (popup if in a call popup, else main pane)
    // so Android doesn't hit hardware MediaCodec/AudioTrack decoder limits with 8 streams!
    private fun primaryAudioViews(): List<WebView> {
        val out = mutableListOf<WebView>()
        for (i in 0..3) {
            val popup = popupWebViews[i]
            if (popup != null) {
                out.add(popup)
            } else if (paneLoaded[i]) {
                out.add(webViews[i])
            }
        }
        return out
    }

    private fun selectPane(idx: Int) {
        selectedIndex = idx
        btnEndOne.text = "End #${idx + 1}"
        paneContainers.forEachIndexed { i, container ->
            val colorHex = if (i == idx) borderColors[i] else defaultBorder
            container.setBackgroundColor(Color.parseColor(colorHex))
        }
    }

    private fun toggleExpandPane(idx: Int) {
        if (expandedIndex == idx) {
            expandedIndex = -1
            row1.visibility = View.VISIBLE
            row2.visibility = View.VISIBLE
            paneContainers.forEach { it.visibility = View.VISIBLE }
        } else {
            expandedIndex = idx
            selectPane(idx)
            row1.visibility = if (idx < 2) View.VISIBLE else View.GONE
            row2.visibility = if (idx >= 2) View.VISIBLE else View.GONE
            paneContainers.forEachIndexed { i, container ->
                container.visibility = if (i == idx) View.VISIBLE else View.GONE
            }
        }
    }

    private fun targetWebViews(): List<WebView> {
        return if (applyAll4) allActiveViews() else activeViewsFor(selectedIndex)
    }

    private fun syncBoosterParamsOn(wv: WebView?) {
        wv ?: return
        val js = "window.__mkSetMicBoost && window.__mkSetMicBoost($micBoostPercent);" +
            "window.__mkSetAudioBoost && window.__mkSetAudioBoost($audioBoostPercent);" +
            "window.__mkSetSpeakerBoost && window.__mkSetSpeakerBoost($speakerBoostPercent);" +
            "window.__mkSetBassDb && window.__mkSetBassDb($bassDb);" +
            "window.__mkSetMicMuted && window.__mkSetMicMuted(${!micOn});" +
            "window.__mkSetMonitorAudio && window.__mkSetMonitorAudio($monitorAudio);" +
            "window.__mkSetLoop && window.__mkSetLoop($loopAudio);"
        wv.evaluateJavascript(js, null)
    }

    private fun syncAllBoosterParams() {
        btnExt.text = "Ext $micBoostPercent%"
        // Fast tiny JS param update only — never re-injects the full booster script!
        allActiveViews().forEach { wv -> syncBoosterParamsOn(wv) }
    }

    private fun serveLocalAudioStream(request: WebResourceRequest): WebResourceResponse? {
        val file = streamAudioFile ?: return null
        if (!file.exists() || file.length() <= 0L) return null
        val fileLength = file.length()
        val rangeHeader = request.requestHeaders?.entries
            ?.firstOrNull { it.key.equals("Range", ignoreCase = true) }
            ?.value

        val headers = mutableMapOf(
            "Accept-Ranges" to "bytes",
            "Access-Control-Allow-Origin" to "*",
            "Access-Control-Expose-Headers" to "Content-Range, Accept-Ranges, Content-Length",
            "Cache-Control" to "no-store"
        )

        return try {
            if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                val rangeValue = rangeHeader.removePrefix("bytes=").substringBefore(",").trim()
                val parts = rangeValue.split("-")
                val start = parts.getOrNull(0)?.toLongOrNull() ?: 0L
                val rawEnd = parts.getOrNull(1)?.toLongOrNull()
                val end = (rawEnd ?: (fileLength - 1)).coerceAtMost(fileLength - 1)
                val safeStart = start.coerceIn(0L, fileLength - 1)
                val contentLength = (end - safeStart + 1).coerceAtLeast(1L)

                val fis = FileInputStream(file)
                var toSkip = safeStart
                while (toSkip > 0L) {
                    val skipped = fis.skip(toSkip)
                    if (skipped <= 0L) break
                    toSkip -= skipped
                }
                val bounded = object : InputStream() {
                    private var remaining = contentLength
                    override fun read(): Int {
                        if (remaining <= 0L) return -1
                        val b = fis.read()
                        if (b >= 0) remaining--
                        return b
                    }
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        if (remaining <= 0L) return -1
                        val toRead = len.toLong().coerceAtMost(remaining).toInt()
                        val count = fis.read(b, off, toRead)
                        if (count > 0) remaining -= count
                        return count
                    }
                    override fun close() { fis.close() }
                }
                headers["Content-Range"] = "bytes $safeStart-$end/$fileLength"
                headers["Content-Length"] = contentLength.toString()
                WebResourceResponse(streamAudioMime, null, 206, "Partial Content", headers, bounded)
            } else {
                headers["Content-Length"] = fileLength.toString()
                WebResourceResponse(streamAudioMime, null, 200, "OK", headers, FileInputStream(file))
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun localStreamUrlFor(wv: WebView): String {
        val rawOrigin = try {
            val uri = Uri.parse(wv.url ?: "https://www.messenger.com")
            if (uri.scheme == "https" && !uri.host.isNullOrEmpty()) {
                "${uri.scheme}://${uri.host}"
            } else {
                "https://www.messenger.com"
            }
        } catch (_: Exception) {
            "https://www.messenger.com"
        }
        return "$rawOrigin${localAudioMarker}track?v=$audioVersion"
    }

    private fun playAllAudioInstant() {
        CallKeepAliveService.start(this, "All 4 audio & calls active")
        syncAllBoosterParams()
        val targets = primaryAudioViews()
        val file = streamAudioFile
        // Stop duplicate playback on background main panes when that account already has a call popup
        for (i in 0..3) {
            if (popupWebViews[i] != null && paneLoaded[i]) {
                webViews[i].evaluateJavascript("window.__mkStopInjectedAudio && window.__mkStopInjectedAudio();", null)
            }
        }
        if (file != null && file.exists() && file.length() > 0L) {
            targets.forEachIndexed { order, wv ->
                val delayMs = order * 90L
                mainHandler.postDelayed({
                    if (isDestroyed || isFinishing) return@postDelayed
                    val url = localStreamUrlFor(wv)
                    wv.evaluateJavascript(
                        "if(!window.__mkCallBoosterInstalled){" + boosterJs + "}" +
                        "window.__mkSetLoop && window.__mkSetLoop($loopAudio);" +
                        "window.__mkPlayStreamUrl && window.__mkPlayStreamUrl('$url', $loopAudio);",
                        null
                    )
                }, delayMs)
            }
            val label = lastAudioName ?: "audio"
            Toast.makeText(this, "All Audio ON: $label (${targets.size} IDs)", Toast.LENGTH_SHORT).show()
        } else {
            targets.forEachIndexed { order, wv ->
                mainHandler.postDelayed({
                    if (isDestroyed || isFinishing) return@postDelayed
                    wv.evaluateJavascript(
                        "if(!window.__mkCallBoosterInstalled){" + boosterJs + "}" +
                        "window.__mkPlayTestChime && window.__mkPlayTestChime();",
                        null
                    )
                }, order * 80L)
            }
            Toast.makeText(this, "Test chime played on ${targets.size} IDs (tap Audio for MP3/WAV)", Toast.LENGTH_SHORT).show()
        }
    }

    private fun playCurrentAudioToTargets() {
        if (applyAll4) {
            playAllAudioInstant()
            return
        }
        val targets = targetWebViews()
        syncAllBoosterParams()
        val file = streamAudioFile
        if (file != null && file.exists() && file.length() > 0L) {
            targets.forEach { wv ->
                val url = localStreamUrlFor(wv)
                wv.evaluateJavascript(
                    "window.__mkPlayStreamUrl && window.__mkPlayStreamUrl('$url', $loopAudio);",
                    null
                )
            }
            Toast.makeText(this, "Playing ${lastAudioName ?: "audio"} on Account #${selectedIndex + 1}", Toast.LENGTH_SHORT).show()
        } else {
            targets.forEach { it.evaluateJavascript("window.__mkPlayTestChime && window.__mkPlayTestChime();", null) }
            Toast.makeText(this, "Test chime sent! Tap Audio for MP3/WAV", Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleAudioUriAsync(uri: Uri) {
        Toast.makeText(this, "Loading audio stream...", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val rawMime = contentResolver.getType(uri)
                val mime = if (rawMime.isNullOrBlank() || rawMime == "application/octet-stream") {
                    "audio/mpeg"
                } else {
                    rawMime
                }
                val dest = File(cacheDir, "mk_stream_audio.bin")
                val tmp = File(cacheDir, "mk_stream_audio.tmp")
                var total = 0L

                contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(tmp).use { output ->
                        val buf = ByteArray(16 * 1024)
                        var len = input.read(buf)
                        while (len > 0) {
                            total += len.toLong()
                            if (total > maxAudioBytes) {
                                tmp.delete()
                                runOnUiThread {
                                    Toast.makeText(this, "Audio too large (max 250 MB)", Toast.LENGTH_LONG).show()
                                }
                                return@Thread
                            }
                            output.write(buf, 0, len)
                            len = input.read(buf)
                        }
                    }
                } ?: return@Thread

                if (dest.exists()) dest.delete()
                tmp.renameTo(dest)

                val name = uri.lastPathSegment?.substringAfterLast('/') ?: "Audio Track"
                val mb = String.format("%.1f", total / (1024.0 * 1024.0))

                runOnUiThread {
                    if (isDestroyed || isFinishing) return@runOnUiThread
                    streamAudioFile = dest
                    streamAudioMime = mime
                    lastAudioName = "$name ($mb MB)"
                    audioVersion++
                    playCurrentAudioToTargets()
                }
            } catch (_: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Could not load audio file", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun handleZipUriAsync(uri: Uri) {
        Toast.makeText(this, "Loading ZIP...", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val input = contentResolver.openInputStream(uri) ?: return@Thread
                val zipName = uri.lastPathSegment?.substringAfterLast('/') ?: "Extension.zip"
                var foundAudioName: String? = null
                var foundAudioMime = "audio/mpeg"
                var foundAudioBytes = 0L
                val tmpAudio = File(cacheDir, "mk_stream_audio.tmp")
                val destAudio = File(cacheDir, "mk_stream_audio.bin")
                val scripts = mutableListOf<String>()

                ZipInputStream(input).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        val name = entry.name
                        if (!entry.isDirectory && !name.startsWith("__MACOSX/")) {
                            val lower = name.lowercase()
                            if (foundAudioName == null && (lower.endsWith(".mp3") || lower.endsWith(".wav") || lower.endsWith(".ogg") || lower.endsWith(".m4a"))) {
                                foundAudioName = name.substringAfterLast('/')
                                foundAudioMime = when {
                                    lower.endsWith(".wav") -> "audio/wav"
                                    lower.endsWith(".ogg") -> "audio/ogg"
                                    lower.endsWith(".m4a") -> "audio/mp4"
                                    else -> "audio/mpeg"
                                }
                                var total = 0L
                                FileOutputStream(tmpAudio).use { out ->
                                    val buf = ByteArray(16 * 1024)
                                    var len = zis.read(buf)
                                    while (len > 0 && total < maxAudioBytes) {
                                        out.write(buf, 0, len)
                                        total += len.toLong()
                                        len = zis.read(buf)
                                    }
                                }
                                foundAudioBytes = total
                            } else if ((lower.endsWith("content.js") || lower.endsWith("inject.js"))) {
                                val out = ByteArrayOutputStream()
                                val buf = ByteArray(8192)
                                var len = zis.read(buf)
                                var total = 0
                                while (len > 0 && total < 200_000) {
                                    out.write(buf, 0, len)
                                    total += len
                                    len = zis.read(buf)
                                }
                                scripts.add(String(out.toByteArray(), Charsets.UTF_8))
                            }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }

                val hasAudio = foundAudioName != null && foundAudioBytes > 0L
                if (hasAudio) {
                    if (destAudio.exists()) destAudio.delete()
                    tmpAudio.renameTo(destAudio)
                }

                runOnUiThread {
                    if (isDestroyed || isFinishing) return@runOnUiThread
                    loadedZipName = zipName
                    if (scripts.isNotEmpty()) {
                        loadedZipScripts = scripts
                        allActiveViews().forEach { wv ->
                            scripts.forEach { s -> wv.evaluateJavascript(s, null) }
                        }
                    }
                    if (hasAudio) {
                        val mb = String.format("%.1f", foundAudioBytes / (1024.0 * 1024.0))
                        streamAudioFile = destAudio
                        streamAudioMime = foundAudioMime
                        lastAudioName = "$foundAudioName ($mb MB)"
                        audioVersion++
                        playCurrentAudioToTargets()
                        Toast.makeText(this, "ZIP Loaded: $zipName (playing!)", Toast.LENGTH_SHORT).show()
                    } else if (scripts.isNotEmpty()) {
                        Toast.makeText(this, "ZIP Loaded: $zipName (${scripts.size} script)", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this, "Loaded $zipName (no MP3/WAV found)", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (_: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Invalid ZIP file", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun showBoosterExtDialog() {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad)
            setBackgroundColor(Color.WHITE)
        }
        scroll.addView(root)

        val info = TextView(this).apply {
            val loadedLabel = lastAudioName ?: "None (tap Pick Audio or Load ZIP)"
            text = "Fast Mode & Call Popups: Active\nAudio Ready: $loadedLabel" +
                (if (loadedZipName != null) "\nZIP Loaded: $loadedZipName" else "")
            setTextColor(Color.parseColor("#0E7490"))
            textSize = 12f
            setPadding(0, 0, 0, 14)
        }
        root.addView(info)

        fun addSlider(label: String, max: Int, value: Int, formatVal: (Int) -> String, onCommit: (Int) -> Unit) {
            val tv = TextView(this).apply {
                text = "$label: ${formatVal(value)}"
                setTextColor(Color.parseColor("#0F172A"))
                textSize = 13f
            }
            val sb = SeekBar(this).apply {
                this.max = max
                progress = value.coerceIn(0, max)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, p: Int, fromUser: Boolean) {
                        tv.text = "$label: ${formatVal(p)}"
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                    override fun onStopTrackingTouch(seekBar: SeekBar?) {
                        onCommit(seekBar?.progress ?: value)
                        syncAllBoosterParams()
                    }
                })
            }
            root.addView(tv)
            root.addView(sb)
        }

        val maxPowerBtn = Button(this).apply {
            text = "MAX POWER (1000% + Heavy Bass)"
            isAllCaps = false
            setBackgroundColor(Color.parseColor("#7C3AED"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                micBoostPercent = 1000
                audioBoostPercent = 1000
                bassDb = 12
                syncAllBoosterParams()
                dialog.dismiss()
                Toast.makeText(this@MainActivity, "MAX POWER ON: 1000% +12dB Bass (All 4 IDs)", Toast.LENGTH_SHORT).show()
            }
        }
        root.addView(maxPowerBtn)

        addSlider("Outgoing Call Mic Boost", 1000, micBoostPercent, { "$it%" }) {
            micBoostPercent = it
        }
        addSlider("Injected Audio Boost", 1000, audioBoostPercent, { "$it%" }) {
            audioBoostPercent = it
        }
        addSlider("Incoming Speaker Boost", 1000, speakerBoostPercent, { "$it%" }) {
            speakerBoostPercent = it
        }
        addSlider("Bass Boost (Call Mic)", 32, bassDb + 12, {
            val db = it - 12
            if (db >= 0) "+$db dB" else "$db dB"
        }) {
            bassDb = it - 12
        }

        val cbAll4 = CheckBox(this).apply {
            text = "Apply Audio & Play to ALL 4 IDs"
            isChecked = applyAll4
            setTextColor(Color.parseColor("#0F172A"))
            setOnCheckedChangeListener { _, checked -> applyAll4 = checked }
        }
        root.addView(cbAll4)

        val cbLoop = CheckBox(this).apply {
            text = "Auto Loop Nonstop in Call"
            isChecked = loopAudio
            setTextColor(Color.parseColor("#0F172A"))
            setOnCheckedChangeListener { _, checked ->
                loopAudio = checked
                syncAllBoosterParams()
            }
        }
        root.addView(cbLoop)

        val cbMonitor = CheckBox(this).apply {
            text = "Hear Audio in My Speakers"
            isChecked = monitorAudio
            setTextColor(Color.parseColor("#0F172A"))
            setOnCheckedChangeListener { _, checked ->
                monitorAudio = checked
                syncAllBoosterParams()
            }
        }
        root.addView(cbMonitor)

        val dialog = AlertDialog.Builder(this)
            .setTitle("MK Call Mic Booster & ZIP")
            .setView(scroll)
            .setNegativeButton("Close", null)
            .create()

        val btnRow1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 14, 0, 0)
        }
        val pickAudioBtn = Button(this).apply {
            text = "Pick Audio"
            isAllCaps = false
            setBackgroundColor(Color.parseColor("#7C3AED"))
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(0, 0, 8, 0)
            }
            setOnClickListener {
                dialog.dismiss()
                audioPicker.launch("audio/*")
            }
        }
        val pickZipBtn = Button(this).apply {
            text = "Load ZIP"
            isAllCaps = false
            setBackgroundColor(Color.parseColor("#06B6D4"))
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(8, 0, 0, 0)
            }
            setOnClickListener {
                dialog.dismiss()
                zipPicker.launch("*/*")
            }
        }
        btnRow1.addView(pickAudioBtn)
        btnRow1.addView(pickZipBtn)
        root.addView(btnRow1)

        val btnRow2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 10, 0, 0)
        }
        val playBtn = Button(this).apply {
            text = "All Audio"
            isAllCaps = false
            setBackgroundColor(Color.parseColor("#0891B2"))
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(0, 0, 8, 0)
            }
            setOnClickListener { playAllAudioInstant() }
        }
        val stopBtn = Button(this).apply {
            text = "Stop All"
            isAllCaps = false
            setBackgroundColor(Color.parseColor("#F43F5E"))
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(8, 0, 0, 0)
            }
            setOnClickListener {
                allActiveViews().forEach {
                    it.evaluateJavascript("window.__mkStopInjectedAudio && window.__mkStopInjectedAudio();", null)
                }
                Toast.makeText(this@MainActivity, "Stopped audio on all 4", Toast.LENGTH_SHORT).show()
            }
        }
        btnRow2.addView(playBtn)
        btnRow2.addView(stopBtn)
        root.addView(btnRow2)

        dialog.show()
    }

    private fun requestAudioPermissions() {
        val list = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.MODIFY_AUDIO_SETTINGS,
            Manifest.permission.CAMERA
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val needed = list.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toTypedArray(), 101)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101) {
            val req = pendingPermRequest
            pendingPermRequest = null
            if (req != null) {
                val granted = ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
                runOnUiThread {
                    if (granted) req.grant(req.resources) else req.deny()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        allActiveViews().forEach { wv ->
            try {
                wv.onResume()
                wv.resumeTimers()
            } catch (_: Exception) {}
        }
    }

    override fun onPause() {
        // Intentionally DO NOT call wv.onPause() or wv.pauseTimers() so active Messenger calls
        // and looping audio stay alive when switching apps or locking the screen!
        super.onPause()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            // Free non-essential cache without losing any logged-in Messenger sessions!
            webViews.forEach { wv ->
                try { wv.clearCache(false) } catch (_: Exception) {}
            }
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        CallKeepAliveService.stop(this)
        for (i in 0..3) {
            closePopup(i)
            try { webViews[i].destroy() } catch (_: Exception) {}
        }
        super.onDestroy()
    }
}
