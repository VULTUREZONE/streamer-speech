package com.ice.streamerspeech

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.view.LayoutInflater
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import com.google.gson.JsonParser
import com.ice.streamerspeech.databinding.ActivityMainBinding
import com.ice.streamerspeech.databinding.DialogConnectBinding
import com.ice.streamerspeech.databinding.DialogSettingsBinding
import com.ice.streamerspeech.databinding.ItemChatterBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity(), TtsService.Listener {

    private lateinit var binding: ActivityMainBinding
    private lateinit var configManager: ConfigManager
    private lateinit var adapter: ChatAdapter
    private lateinit var googleSignInClient: GoogleSignInClient
    private lateinit var ytOAuthClient: YouTubeOAuthClient
    private lateinit var statsPoller: StreamStatsPoller
    private var currentLiveState = "OFFLINE"
    private var currentViewers: Int? = null
    private val obsServer = ObsOverlayServer(8765)

    private val twitchClient = TwitchChatClient { msg -> runOnUiThread { onIncomingMessage(msg) } }
    private val kickClient = KickChatClient { msg -> runOnUiThread { onIncomingMessage(msg) } }
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val chattersMap = LinkedHashMap<String, ChatterInfo>()

    private var ttsService: TtsService? = null
    private var bound = false
    private var autoScroll = true
    private var demoIdx = 0
    private var connectDialogBinding: DialogConnectBinding? = null
    private var lastQueueSize = 0
    private var usingOAuthNow = false
    private var syncingSwitches = false

    private val serviceConn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as TtsService.LocalBinder
            ttsService = binder.getService()
            ttsService?.listener = this@MainActivity
            bound = true
            syncUiFromConfig()
            reconnectAll()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            ttsService?.listener = null
            ttsService = null
            bound = false
        }
    }

    private val googleSignInLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val task = GoogleSignIn.getSignedInAccountFromIntent(result.data)
        try {
            val acct: GoogleSignInAccount = task.getResult(ApiException::class.java)
            updateGoogleAccountUi(acct)
            Toast.makeText(this, "Signed in: ${acct.email}", Toast.LENGTH_SHORT).show()
        } catch (e: ApiException) {
            Toast.makeText(this, "Sign-in failed (${e.statusCode}). Check Client ID & SHA-1.", Toast.LENGTH_LONG).show()
        }
    }

    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        try {
            val json = configManager.toJson(configManager.load())
            contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray()) }
            Toast.makeText(this, "Config exported!", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Export failed: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        try {
            val json = contentResolver.openInputStream(uri)?.bufferedReader()?.readText() ?: return@registerForActivityResult
            val parsed = configManager.fromJson(json) ?: return@registerForActivityResult
            configManager.save(parsed)
            ttsService?.updateConfig(parsed)
            syncUiFromConfig()
            adapter.refreshStates()
            Toast.makeText(this, "Config imported!", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Import failed: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        configManager = ConfigManager(this)

        val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
            .requestScopes(Scope("https://www.googleapis.com/auth/youtube.readonly"))
            .build()
        googleSignInClient = GoogleSignIn.getClient(this, gso)

        statsPoller = StreamStatsPoller { isLiveExplicit, viewers ->
            runOnUiThread {
                if (viewers != null) currentViewers = viewers
                when (isLiveExplicit) {
                    true -> setLiveStatus("LIVE", currentViewers)
                    false -> setLiveStatus("OFFLINE", currentViewers)
                    null -> if (currentLiveState == "LIVE" && currentViewers != null) {
                        setLiveStatus("LIVE", currentViewers)
                    }
                }
            }
        }

        ytOAuthClient = YouTubeOAuthClient(
            context = this,
            onMessage = { msg -> onIncomingMessage(msg) },
            onStatus = { status ->
                Toast.makeText(this, status, Toast.LENGTH_SHORT).show()
                if (status.contains("connected", ignoreCase = true)) {
                    setLiveStatus("LIVE", currentViewers)
                }
            }
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 101)
        }

        obsServer.start()
        val svcIntent = Intent(this, TtsService::class.java)
        ContextCompat.startForegroundService(this, svcIntent)
        bindService(svcIntent, serviceConn, Context.BIND_AUTO_CREATE)

        setupRecyclerView()
        setupWebView()
        setupControls()
        handleShareIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND || intent.type != "text/plain") return
        val shared = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim() ?: return
        if (shared.isEmpty()) return
        val urlMatch = Regex("https?://\\S+").find(shared)?.value ?: shared
        val extracted = extractYouTubeId(urlMatch)
        if (extracted.length == 11 || extracted.startsWith("@")) {
            val cfg = configManager.load()
            cfg.youtubeId = urlMatch
            cfg.useYouTubeOAuth = false
            configManager.save(cfg)
            Toast.makeText(this, "YouTube link loaded: $extracted", Toast.LENGTH_SHORT).show()
            reconnectAll()
        } else {
            Toast.makeText(this, "Not a valid YouTube link or @handle", Toast.LENGTH_SHORT).show()
        }
        intent.action = null
    }

    private fun setupRecyclerView() {
        adapter = ChatAdapter(
            onPlayClick = { msg -> ttsService?.speakNow(msg) },
            onSkipUserClick = { msg ->
                ttsService?.skipUser(msg.author)
                obsServer.triggerClearOrSkip()
                Toast.makeText(this, "Skipped ${msg.author}", Toast.LENGTH_SHORT).show()
            },
            onMuteClick = { msg -> toggleMuteUser(msg.author) },
            onUserTap = { msg -> showUserQuickActions(msg) },
            isMuted = { author -> configManager.isUserMuted(author, configManager.load()) },
            isFocused = { author ->
                val f = configManager.load().focusUser
                !f.isNullOrBlank() && f.equals(author, ignoreCase = true)
            }
        )
        val lm = LinearLayoutManager(this)
        lm.stackFromEnd = true
        binding.rvChat.layoutManager = lm
        binding.rvChat.adapter = adapter

        binding.rvChat.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                val atBottom = !rv.canScrollVertically(1)
                autoScroll = atBottom
                binding.btnJumpLive.visibility = if (atBottom) View.GONE else View.VISIBLE
            }
        })
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val wv = binding.ytWebView
        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = true
        wv.settings.mediaPlaybackRequiresUserGesture = true
        wv.addJavascriptInterface(YouTubeBridge(), "YTBridge")
        wv.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                val currentUrl = url ?: ""
                if ((currentUrl.contains("/watch?v=") || currentUrl.contains("/live/")) && !currentUrl.contains("live_chat")) {
                    val vid = extractYouTubeId(currentUrl)
                    if (vid.length == 11) {
                        statsPoller.start(vid)
                        setLiveStatus("CONNECTING", null)
                        view?.loadUrl("https://www.youtube.com/live_chat?is_popout=1&v=$vid")
                        return
                    }
                }
                if (currentUrl.contains("live_chat")) {
                    try {
                        val js = assets.open("yt_chat.js").bufferedReader().readText()
                        view?.evaluateJavascript(js, null)
                    } catch (_: Exception) {
                    }
                    return
                }
                if (currentUrl.contains("/@") && currentUrl.contains("/live")) {
                    // Check if YouTube rendered a live video canonical URL or if channel is offline
                    val checkJs = """
                        (function() {
                            var canon = document.querySelector('link[rel="canonical"]');
                            var href = canon ? (canon.getAttribute('href') || '') : '';
                            if (href.indexOf('watch?v=') !== -1) return href;
                            var html = document.documentElement ? document.documentElement.innerHTML : '';
                            var m = html.match(/"videoId":"([a-zA-Z0-9_-]{11})"/);
                            var liveFlag = html.indexOf('"isLive":true') !== -1 || html.indexOf('"isLiveNow":true') !== -1;
                            if (m && liveFlag) return 'https://www.youtube.com/watch?v=' + m[1];
                            return 'OFFLINE';
                        })();
                    """.trimIndent()
                    view?.evaluateJavascript(checkJs) { res ->
                        val cleaned = res?.trim()?.trim('"') ?: "OFFLINE"
                        if (cleaned.startsWith("http")) {
                            val vid = extractYouTubeId(cleaned)
                            if (vid.length == 11) {
                                statsPoller.start(vid)
                                setLiveStatus("CONNECTING", null)
                                view.loadUrl("https://www.youtube.com/live_chat?is_popout=1&v=$vid")
                                return@evaluateJavascript
                            }
                        }
                        if (currentLiveState == "CONNECTING") {
                            setLiveStatus("OFFLINE", null)
                            Toast.makeText(
                                this@MainActivity,
                                "Channel offline (for unlisted stream, paste direct link)",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            }
        }
    }

    private fun setupControls() {
        binding.btnDrawer.setOnClickListener {
            binding.drawerLayout.openDrawer(GravityCompat.START)
        }
        binding.btnChatters.setOnClickListener { showUniqueChattersDialog() }
        binding.btnConnect.setOnClickListener { showConnectDialog() }
        binding.tvFocusPill.setOnClickListener { setFocusUser(null) }
        binding.btnJumpLive.setOnClickListener {
            autoScroll = true
            binding.rvChat.scrollToPosition((adapter.itemCount - 1).coerceAtLeast(0))
            binding.btnJumpLive.visibility = View.GONE
        }

        // Bottom player controls
        binding.btnAutoPlay.setOnClickListener { ttsService?.toggleAutoRead() }
        binding.btnSkip.setOnClickListener {
            ttsService?.skipCurrent()
            obsServer.triggerClearOrSkip()
        }
        binding.btnSkipUser.setOnClickListener {
            ttsService?.skipCurrentUser()
            obsServer.triggerClearOrSkip()
        }
        binding.btnClearQueue.setOnClickListener {
            ttsService?.clearQueue()
            obsServer.triggerClearOrSkip()
        }

        // OBS Copy Link
        binding.btnCopyObsLink.setOnClickListener {
            val url = obsServer.getOverlayUrl()
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("OBS Overlay Link", url))
            Toast.makeText(this, "OBS link copied!", Toast.LENGTH_SHORT).show()
        }

        // Slide Switches inside Side Drawer
        binding.swPhoneVoice.setOnCheckedChangeListener { _, checked ->
            if (syncingSwitches) return@setOnCheckedChangeListener
            val cfg = configManager.load()
            cfg.phoneVoiceOn = checked
            configManager.save(cfg)
            ttsService?.setPhoneVoiceEnabled(checked)
        }
        binding.swObsChat.setOnCheckedChangeListener { _, checked ->
            if (syncingSwitches) return@setOnCheckedChangeListener
            val cfg = configManager.load()
            cfg.obsChatOn = checked
            configManager.save(cfg)
            obsServer.chatOn = checked
        }
        binding.swObsVoice.setOnCheckedChangeListener { _, checked ->
            if (syncingSwitches) return@setOnCheckedChangeListener
            val cfg = configManager.load()
            cfg.obsVoiceOn = checked
            configManager.save(cfg)
            obsServer.voiceOn = checked
        }
        binding.swAutoRead.setOnCheckedChangeListener { _, checked ->
            if (syncingSwitches) return@setOnCheckedChangeListener
            val svc = ttsService ?: return@setOnCheckedChangeListener
            if (svc.autoRead != checked) svc.toggleAutoRead()
        }
        binding.swPriority.setOnCheckedChangeListener { _, checked ->
            if (syncingSwitches) return@setOnCheckedChangeListener
            val cfg = configManager.load()
            cfg.priorityQueue = checked
            configManager.save(cfg)
            ttsService?.updateConfig(cfg)
        }

        val roleSwitchListener = {
            if (!syncingSwitches) {
                val cfg = configManager.load()
                cfg.allowOwner = binding.swOwner.isChecked
                cfg.allowMod = binding.swMod.isChecked
                cfg.allowMember = binding.swMember.isChecked
                cfg.allowSuperChat = binding.swSuper.isChecked
                cfg.allowViewer = binding.swViewer.isChecked
                configManager.save(cfg)
                ttsService?.updateConfig(cfg)
            }
        }
        binding.swOwner.setOnCheckedChangeListener { _, _ -> roleSwitchListener() }
        binding.swMod.setOnCheckedChangeListener { _, _ -> roleSwitchListener() }
        binding.swMember.setOnCheckedChangeListener { _, _ -> roleSwitchListener() }
        binding.swSuper.setOnCheckedChangeListener { _, _ -> roleSwitchListener() }
        binding.swViewer.setOnCheckedChangeListener { _, _ -> roleSwitchListener() }

        // Quick menu rows inside Drawer
        binding.menuConnect.setOnClickListener {
            binding.drawerLayout.closeDrawer(GravityCompat.START)
            showConnectDialog()
        }
        binding.menuChatters.setOnClickListener {
            binding.drawerLayout.closeDrawer(GravityCompat.START)
            showUniqueChattersDialog()
        }
        binding.menuSettings.setOnClickListener {
            binding.drawerLayout.closeDrawer(GravityCompat.START)
            showSettingsDialog()
        }
        binding.menuDemo.setOnClickListener {
            binding.drawerLayout.closeDrawer(GravityCompat.START)
            pushDemoMessages()
        }
    }

    private fun syncUiFromConfig() {
        val cfg = configManager.load()
        syncingSwitches = true
        binding.swPhoneVoice.isChecked = cfg.phoneVoiceOn
        binding.swObsChat.isChecked = cfg.obsChatOn
        binding.swObsVoice.isChecked = cfg.obsVoiceOn
        binding.swPriority.isChecked = cfg.priorityQueue
        binding.swOwner.isChecked = cfg.allowOwner
        binding.swMod.isChecked = cfg.allowMod
        binding.swMember.isChecked = cfg.allowMember
        binding.swSuper.isChecked = cfg.allowSuperChat
        binding.swViewer.isChecked = cfg.allowViewer
        ttsService?.let { binding.swAutoRead.isChecked = it.autoRead }
        syncingSwitches = false

        obsServer.chatOn = cfg.obsChatOn
        obsServer.voiceOn = cfg.obsVoiceOn
        obsServer.speechRate = cfg.speechRate
        obsServer.pitch = cfg.pitch
        binding.tvObsLink.text = obsServer.getOverlayUrl()

        if (!cfg.focusUser.isNullOrBlank()) {
            binding.tvFocusPill.visibility = View.VISIBLE
            binding.tvFocusPill.text = "Focus: ${cfg.focusUser} ×"
        } else {
            binding.tvFocusPill.visibility = View.GONE
        }
        updateStatusLabels()
    }

    private fun updateStatusLabels() {
        val mode = if (usingOAuthNow) "API Private/Mem" else "Public (0 quota)"
        binding.tvDrawerStatus.text = "$mode • Q:$lastQueueSize"
    }

    private fun setFocusUser(username: String?) {
        val cfg = configManager.load()
        cfg.focusUser = username
        configManager.save(cfg)
        ttsService?.updateConfig(cfg)
        syncUiFromConfig()
        adapter.refreshStates()
        Toast.makeText(this, if (username != null) "Focused on $username" else "Focus cleared", Toast.LENGTH_SHORT).show()
    }

    private fun toggleMuteUser(author: String) {
        val cfg = configManager.load()
        val existing = cfg.mutedUsers.firstOrNull { it.equals(author, ignoreCase = true) }
        if (existing != null) {
            cfg.mutedUsers.remove(existing)
            Toast.makeText(this, "Unmuted $author", Toast.LENGTH_SHORT).show()
        } else {
            cfg.mutedUsers.add(author)
            ttsService?.skipUser(author)
            Toast.makeText(this, "Muted $author", Toast.LENGTH_SHORT).show()
        }
        configManager.save(cfg)
        ttsService?.updateConfig(cfg)
        adapter.refreshStates()
    }


    private fun showCustomNameDialog(author: String) {
        val cfg = configManager.load()
        val key = author.trim()
        val current = cfg.customNames.entries.firstOrNull {
            it.key.equals(key, ignoreCase = true)
        }?.value ?: configManager.cleanUsernameForSpeech(author, cfg)

        val input = android.widget.EditText(this).apply {
            hint = "How TTS should say this name"
            setText(current)
            setSelection(text.length)
            setPadding(48, 32, 48, 24)
        }
        AlertDialog.Builder(this)
            .setTitle("Pronounce $author as")
            .setMessage("Leave blank to reset to automatic splitting.")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val valText = input.text.toString().trim()
                val existingKey = cfg.customNames.keys.firstOrNull { it.equals(key, ignoreCase = true) }
                if (valText.isEmpty()) {
                    if (existingKey != null) cfg.customNames.remove(existingKey)
                    Toast.makeText(this, "Reset pronunciation for $author", Toast.LENGTH_SHORT).show()
                } else {
                    if (existingKey != null) cfg.customNames.remove(existingKey)
                    cfg.customNames[key] = valText
                    Toast.makeText(this, "$author → $valText", Toast.LENGTH_SHORT).show()
                }
                configManager.save(cfg)
                ttsService?.updateConfig(cfg)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showUserQuickActions(msg: ChatMessage) {
        val cfg = configManager.load()
        val muted = configManager.isUserMuted(msg.author, cfg)
        val isFocused = cfg.focusUser.equals(msg.author, ignoreCase = true)
        val count = chattersMap[msg.author.lowercase()]?.count ?: 1

        val options = arrayOf(
            "▶ Play this message now",
            if (isFocused) "✕ Stop focusing ${msg.author}" else "★ Focus (read ONLY ${msg.author})",
            "⏭ Skip queued messages from ${msg.author}",
            if (muted) "🔊 Unmute ${msg.author}" else "🔇 Mute ${msg.author}",
            "🎤 Pronounce name as..."
        )

        AlertDialog.Builder(this)
            .setTitle("${msg.author} • $count msg${if (count > 1) "s" else ""}")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> ttsService?.speakNow(msg)
                    1 -> setFocusUser(if (isFocused) null else msg.author)
                    2 -> {
                        ttsService?.skipUser(msg.author)
                        obsServer.triggerClearOrSkip()
                        Toast.makeText(this, "Skipped ${msg.author}", Toast.LENGTH_SHORT).show()
                    }
                    3 -> toggleMuteUser(msg.author)
                    4 -> showCustomNameDialog(msg.author)
                }
            }
            .show()
    }

    private fun showUniqueChattersDialog() {
        if (chattersMap.isEmpty()) {
            Toast.makeText(this, "No chatters yet.", Toast.LENGTH_SHORT).show()
            return
        }
        val scroll = ScrollView(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 8, 0, 8)
        }
        scroll.addView(container)

        val sorted = chattersMap.values.sortedByDescending { it.count }
        val cfg = configManager.load()
        sorted.forEach { info ->
            val ib = ItemChatterBinding.inflate(LayoutInflater.from(this), container, false)
            val muted = configManager.isUserMuted(info.author, cfg)
            ib.tvChatterName.text = if (muted) "${info.author} (MUTED)" else info.author
            ib.tvChatterMeta.text = "${info.platform.badge} • ${info.count} msg${if (info.count > 1) "s" else ""}"
            ib.btnChatterMute.setColorFilter(
                ContextCompat.getColor(this, if (muted) R.color.accent_red else R.color.text_secondary)
            )
            ib.btnChatterPlay.setOnClickListener { ttsService?.speakNow(info.latestMessage) }
            ib.btnChatterSkip.setOnClickListener {
                ttsService?.skipUser(info.author)
                obsServer.triggerClearOrSkip()
                Toast.makeText(this, "Skipped ${info.author}", Toast.LENGTH_SHORT).show()
            }
            ib.btnChatterMute.setOnClickListener {
                toggleMuteUser(info.author)
                val nowMuted = configManager.isUserMuted(info.author, configManager.load())
                ib.tvChatterName.text = if (nowMuted) "${info.author} (MUTED)" else info.author
                ib.btnChatterMute.setColorFilter(
                    ContextCompat.getColor(this, if (nowMuted) R.color.accent_red else R.color.text_secondary)
                )
            }
            ib.root.setOnClickListener { setFocusUser(info.author) }
            container.addView(ib.root)
        }

        AlertDialog.Builder(this)
            .setTitle("Unique Chatters (${chattersMap.size})")
            .setView(scroll)
            .setPositiveButton("Close", null)
            .show()
    }

    private fun onIncomingMessage(msg: ChatMessage) {
        binding.tvEmpty.visibility = View.GONE
        val key = msg.author.lowercase()
        val existing = chattersMap[key]
        if (existing != null) {
            existing.count += 1
            existing.latestMessage = msg
        } else {
            chattersMap[key] = ChatterInfo(msg.author, msg.platform, 1, msg)
        }
        binding.tvUniqueUsers.text = chattersMap.size.toString()

        adapter.addMessage(msg)
        if (autoScroll) {
            binding.rvChat.scrollToPosition((adapter.itemCount - 1).coerceAtLeast(0))
        }

        val cfg = configManager.load()
        val formatted = configManager.formatForSpeech(msg, cfg)
        obsServer.publishMessage(msg, formatted)
        ttsService?.enqueue(msg)
    }

    private fun extractYouTubeId(input: String): String {
        val s = input.trim()
        if (s.isEmpty()) return s
        // Handle direct @handle (e.g. @VULTUREZONE)
        if (s.startsWith("@")) return s.substringBefore("/").substringBefore("?").trim()
        // Handle full channel handle URL (e.g. https://www.youtube.com/@VULTUREZONE/live)
        Regex("youtube\\.com/(@[A-Za-z0-9_.-]+)", RegexOption.IGNORE_CASE)
            .find(s)?.groupValues?.getOrNull(1)?.let { return it }
        val patterns = listOf(
            Regex("v=([a-zA-Z0-9_-]{11})"),
            Regex("youtu\\.be/([a-zA-Z0-9_-]{11})"),
            Regex("live/([a-zA-Z0-9_-]{11})"),
            Regex("shorts/([a-zA-Z0-9_-]{11})"),
            Regex("embed/([a-zA-Z0-9_-]{11})"),
            Regex("studio\\.youtube\\.com/video/([a-zA-Z0-9_-]{11})")
        )
        for (p in patterns) {
            val m = p.find(s)
            if (m != null) return m.groupValues[1]
        }
        return s
    }

    private fun startOAuthIfSignedIn(reason: String) {
        val cfg = configManager.load()
        val acct = GoogleSignIn.getLastSignedInAccount(this)?.account
        if (acct == null) {
            Toast.makeText(this, "$reason — Sign in with Google for Private/Members.", Toast.LENGTH_LONG).show()
            return
        }
        val targetId = extractYouTubeId(cfg.youtubeId)
        if (targetId.length != 11) {
            Toast.makeText(this, "Google Login mode needs a direct video link or 11-char ID (not @handle)", Toast.LENGTH_LONG).show()
            return
        }
        usingOAuthNow = true
        updateStatusLabels()
        binding.ytWebView.loadUrl("about:blank")
        Toast.makeText(this, "Switching to Google Login mode...", Toast.LENGTH_SHORT).show()
        ytOAuthClient.start(acct, targetId)
    }

    private fun reconnectAll() {
        val cfg = configManager.load()
        statsPoller.stop()
        ytOAuthClient.stop()
        usingOAuthNow = false
        updateStatusLabels()

        if (cfg.useYouTubeOAuth) {
            startOAuthIfSignedIn("OAuth forced")
        } else if (cfg.youtubeId.isNotBlank()) {
            val yt = extractYouTubeId(cfg.youtubeId)
            if (yt.startsWith("@")) {
                setLiveStatus("CONNECTING", null)
                binding.ytWebView.loadUrl("https://www.youtube.com/$yt/live")
            } else {
                setLiveStatus("CONNECTING", null)
                if (yt.length == 11) statsPoller.start(yt)
                binding.ytWebView.loadUrl("https://www.youtube.com/live_chat?is_popout=1&v=$yt")
            }
        }

        if (cfg.twitchChannel.isNotBlank()) twitchClient.connect(cfg.twitchChannel) else twitchClient.disconnect()
        if (cfg.kickChatroomId.isNotBlank()) kickClient.connect(cfg.kickChatroomId) else kickClient.disconnect()
    }

    private fun updateGoogleAccountUi(acct: GoogleSignInAccount?) {
        val d = connectDialogBinding ?: return
        if (acct != null) {
            d.tvGoogleAccount.text = "Signed in: ${acct.email}"
            d.btnGoogleSignIn.text = "Switch Google Account"
            d.btnGoogleSignOut.visibility = View.VISIBLE
        } else {
            d.tvGoogleAccount.text = "Not signed in (Public streams use 0 quota)"
            d.btnGoogleSignIn.text = "Sign in with Google"
            d.btnGoogleSignOut.visibility = View.GONE
        }
    }

    private fun showConnectDialog() {
        val cfg = configManager.load()
        val d = DialogConnectBinding.inflate(layoutInflater)
        connectDialogBinding = d

        d.etYouTube.setText(cfg.youtubeId)
        d.cbAutoFallback.isChecked = cfg.autoFallbackOAuth
        d.cbUseOAuth.isChecked = cfg.useYouTubeOAuth
        d.etTwitch.setText(cfg.twitchChannel)
        d.etKick.setText(cfg.kickChatroomId)
        updateGoogleAccountUi(GoogleSignIn.getLastSignedInAccount(this))

        d.btnGoogleSignIn.setOnClickListener {
            googleSignInLauncher.launch(googleSignInClient.signInIntent)
        }
        d.btnGoogleSignOut.setOnClickListener {
            googleSignInClient.signOut().addOnCompleteListener {
                statsPoller.stop()
                ytOAuthClient.stop()
                usingOAuthNow = false
                updateStatusLabels()
                updateGoogleAccountUi(null)
                Toast.makeText(this, "Signed out", Toast.LENGTH_SHORT).show()
            }
        }

        AlertDialog.Builder(this)
            .setTitle("Connect Live Chats")
            .setView(d.root)
            .setPositiveButton("Connect") { _, _ ->
                cfg.youtubeId = d.etYouTube.text.toString().trim()
                cfg.autoFallbackOAuth = d.cbAutoFallback.isChecked
                cfg.useYouTubeOAuth = d.cbUseOAuth.isChecked
                cfg.twitchChannel = d.etTwitch.text.toString().trim()
                cfg.kickChatroomId = d.etKick.text.toString().trim()
                configManager.save(cfg)
                ttsService?.updateConfig(cfg)
                reconnectAll()
            }
            .setNegativeButton("Cancel", null)
            .setOnDismissListener { connectDialogBinding = null }
            .show()
    }

    private fun showSettingsDialog() {
        val cfg = configManager.load()
        val d = DialogSettingsBinding.inflate(layoutInflater)

        val voices = ttsService?.getAvailableVoices() ?: emptyList()
        val voiceLabels = listOf("System Default") + voices.map { "${it.locale.displayLanguage} (${it.name})" }
        d.spVoice.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, voiceLabels)
        val selIdx = voices.indexOfFirst { it.name == cfg.voiceName }
        d.spVoice.setSelection(if (selIdx >= 0) selIdx + 1 else 0)

        fun updateSpeedLabel(p: Int) { d.tvSpeedLabel.text = "Speed: ${"%.1f".format(0.7f + p * 0.1f)}x" }
        fun updatePitchLabel(p: Int) { d.tvPitchLabel.text = "Pitch: ${"%.1f".format(0.5f + p * 0.1f)}x" }

        val speedProg = ((cfg.speechRate - 0.7f) / 0.1f).toInt().coerceIn(0, 13)
        val pitchProg = ((cfg.pitch - 0.5f) / 0.1f).toInt().coerceIn(0, 10)
        d.sbSpeed.progress = speedProg
        d.sbPitch.progress = pitchProg
        updateSpeedLabel(speedProg)
        updatePitchLabel(pitchProg)

        d.sbSpeed.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) = updateSpeedLabel(p)
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
        d.sbPitch.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) = updatePitchLabel(p)
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        d.cbReadUser.isChecked = cfg.readUsername
        d.cbPersonality.isChecked = cfg.personalityVoice
        d.cbSkipLinks.isChecked = cfg.skipLinksAndCommands
        d.cbPriority.isChecked = cfg.priorityQueue
        d.etMaxChars.setText(cfg.maxChars.toString())
        d.etMutedKeywords.setText(cfg.mutedKeywords.joinToString(", "))
        d.etMutedUsers.setText(cfg.mutedUsers.joinToString(", "))

        d.btnExportJson.setOnClickListener { exportLauncher.launch("streamerspeech-config.json") }
        d.btnImportJson.setOnClickListener { importLauncher.launch(arrayOf("application/json", "*/*")) }

        AlertDialog.Builder(this)
            .setTitle("Voice & Filter Settings")
            .setView(d.root)
            .setPositiveButton("Save") { _, _ ->
                val vPos = d.spVoice.selectedItemPosition
                cfg.voiceName = if (vPos > 0) voices[vPos - 1].name else ""
                cfg.speechRate = 0.7f + d.sbSpeed.progress * 0.1f
                cfg.pitch = 0.5f + d.sbPitch.progress * 0.1f
                cfg.readUsername = d.cbReadUser.isChecked
                cfg.personalityVoice = d.cbPersonality.isChecked
                cfg.skipLinksAndCommands = d.cbSkipLinks.isChecked
                cfg.priorityQueue = d.cbPriority.isChecked
                cfg.maxChars = d.etMaxChars.text.toString().toIntOrNull()?.coerceIn(20, 500) ?: 140
                cfg.mutedKeywords = d.etMutedKeywords.text.toString().split(",").map { it.trim() }.filter { it.isNotEmpty() }.toMutableSet()
                cfg.mutedUsers = d.etMutedUsers.text.toString().split(",").map { it.trim() }.filter { it.isNotEmpty() }.toMutableSet()
                configManager.save(cfg)
                ttsService?.updateConfig(cfg)
                syncUiFromConfig()
                adapter.refreshStates()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun pushDemoMessages() {
        val samples = listOf(
            ChatMessage("d_${demoIdx++}", Platform.YOUTUBE, "RahulGaming", "Bhai OP clutch tha!", timeFmt.format(Date())),
            ChatMessage("d_${demoIdx++}", Platform.YOUTUBE, "ModAman", "Guys like aur subscribe karo!", timeFmt.format(Date()), isMod = true),
            ChatMessage("d_${demoIdx++}", Platform.TWITCH, "ShadowPlays", "What a crazy game!", timeFmt.format(Date()), isMember = true),
            ChatMessage("d_${demoIdx++}", Platform.KICK, "ZaidOP", "Bhai ek shoutout de do!", timeFmt.format(Date()), isSuperChat = true, superAmount = "₹100"),
            ChatMessage("d_${demoIdx++}", Platform.YOUTUBE, "RahulGaming", "Ek aur test message from Rahul!", timeFmt.format(Date()))
        )
        samples.forEach { onIncomingMessage(it) }
    }

    override fun onStateChanged(
        nowSpeaking: ChatMessage?,
        queueSize: Int,
        autoRead: Boolean,
        mutedAll: Boolean
    ) {
        runOnUiThread {
            lastQueueSize = queueSize
            updateStatusLabels()
            syncingSwitches = true
            binding.swAutoRead.isChecked = autoRead
            syncingSwitches = false
            adapter.activeMessageId = nowSpeaking?.id
            binding.tvNowSpeaking.text = when {
                nowSpeaking != null -> "[${nowSpeaking.platform.badge}] ${nowSpeaking.author}: ${nowSpeaking.text}"
                !autoRead -> "Paused • Q:$queueSize"
                else -> "Listening • Q:$queueSize"
            }
            binding.btnAutoPlay.setImageResource(if (autoRead) R.drawable.ic_pause else R.drawable.ic_play)
        }
    }

    inner class YouTubeBridge {
        @JavascriptInterface
        fun onMessage(json: String) {
            try {
                val obj = JsonParser.parseString(json).asJsonObject
                val msg = ChatMessage(
                    id = obj.get("id")?.asString ?: "yt_${System.currentTimeMillis()}",
                    platform = Platform.YOUTUBE,
                    author = obj.get("author")?.asString ?: "Viewer",
                    text = obj.get("message")?.asString ?: return,
                    timestamp = timeFmt.format(Date()),
                    isOwner = obj.get("isOwner")?.asBoolean ?: false,
                    isMod = obj.get("isMod")?.asBoolean ?: false,
                    isMember = obj.get("isMember")?.asBoolean ?: false,
                    isSuperChat = obj.get("isSuperChat")?.asBoolean ?: false,
                    superAmount = obj.get("superAmount")?.asString ?: "",
                    avatarUrl = obj.get("avatarUrl")?.asString ?: ""
                )
                runOnUiThread { onIncomingMessage(msg) }
            } catch (_: Exception) {
            }
        }

        @JavascriptInterface
        fun onNeedAuth(reason: String) {
            runOnUiThread {
                setLiveStatus("OFFLINE", null)
                if (configManager.load().autoFallbackOAuth) {
                    startOAuthIfSignedIn(reason)
                }
            }
        }

        @JavascriptInterface
        fun onStatus(msg: String) {
            runOnUiThread {
                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                if (msg.contains("connected", ignoreCase = true)) {
                    setLiveStatus("LIVE", currentViewers)
                } else if (msg.contains("disabled", ignoreCase = true)) {
                    setLiveStatus("OFFLINE", null)
                }
            }
        }
    }

    private fun setLiveStatus(state: String, viewers: Int? = currentViewers) {
        currentLiveState = state
        currentViewers = viewers
        val pill = binding.tvLiveStatusPill
        when (state) {
            "LIVE" -> {
                val vText = if (viewers != null) " • 👁 $viewers" else ""
                pill.text = "● LIVE$vText"
                pill.setTextColor(ContextCompat.getColor(this, R.color.accent_green))
            }
            "CONNECTING" -> {
                pill.text = "● WAIT"
                pill.setTextColor(ContextCompat.getColor(this, R.color.accent_gold))
            }
            else -> {
                pill.text = "● OFFLINE"
                pill.setTextColor(ContextCompat.getColor(this, R.color.text_muted))
            }
        }
    }

    override fun onDestroy() {
        obsServer.stop()
        statsPoller.shutdown()
        ytOAuthClient.stop()
        twitchClient.disconnect()
        kickClient.disconnect()
        try {
            binding.ytWebView.stopLoading()
            binding.ytWebView.destroy()
        } catch (_: Exception) {
        }
        if (bound) {
            ttsService?.listener = null
            unbindService(serviceConn)
            bound = false
        }
        super.onDestroy()
    }
}
