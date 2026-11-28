package com.example

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
  companion object {
    const val CHANNEL_ID_MATCH_ROOM = "match_room_updates"
    const val EXTRA_OPEN_MATCH_ID = "extra_open_match_id"
  }

  private var pendingMatchDeepLink by mutableStateOf<String?>(null)

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    createMatchRoomNotificationChannel()
    extractMatchIdFromIntent(intent)?.let { pendingMatchDeepLink = it }

    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(Color.parseColor("#06080F")),
      navigationBarStyle = SystemBarStyle.dark(Color.parseColor("#06080F"))
    )
    setContent {
      RxTourBdHost(
        pendingMatchId = pendingMatchDeepLink,
        onConsumePendingMatchId = { pendingMatchDeepLink = null },
        onExitApp = { finish() }
      )
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    extractMatchIdFromIntent(intent)?.let { pendingMatchDeepLink = it }
  }

  private fun extractMatchIdFromIntent(intent: Intent?): String? {
    val mid = intent?.getStringExtra(EXTRA_OPEN_MATCH_ID)?.trim().orEmpty()
    return mid.ifEmpty { null }
  }

  private fun createMatchRoomNotificationChannel() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
      val existing = nm.getNotificationChannel(CHANNEL_ID_MATCH_ROOM)
      if (existing == null) {
        val channel = NotificationChannel(
          CHANNEL_ID_MATCH_ROOM,
          "Match Room Updates",
          NotificationManager.IMPORTANCE_HIGH
        ).apply {
          description = "Notifications when Room ID and Password are published for joined matches"
          enableVibration(true)
        }
        nm.createNotificationChannel(channel)
      }
    }
  }
}

class RxBridge(
  private val appContext: Context,
  private val webViewProvider: () -> WebView?,
  private val requestNotifPermCallback: () -> Unit = {}
) {
  private val executor = Executors.newSingleThreadExecutor()
  private val vaultPrefs by lazy {
    appContext.getSharedPreferences("rx_room_vault_prefs", Context.MODE_PRIVATE)
  }

  @JavascriptInterface
  fun hasNotificationPermission(): Boolean {
    val managerEnabled = NotificationManagerCompat.from(appContext).areNotificationsEnabled()
    if (!managerEnabled) return false
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    } else {
      true
    }
  }

  @JavascriptInterface
  fun requestNotificationPermission() {
    val webView = webViewProvider() ?: return
    webView.post {
      requestNotifPermCallback()
    }
  }

  @JavascriptInterface
  fun isFcmConfigured(): Boolean {
    return false
  }

  @JavascriptInterface
  fun showMatchRoomSystemNotification(matchId: String?, title: String?, message: String?): Boolean {
    val mid = matchId?.trim().orEmpty()
    if (mid.isEmpty() || !hasNotificationPermission()) return false
    return try {
      val launchIntent = Intent(appContext, MainActivity::class.java).apply {
        putExtra(MainActivity.EXTRA_OPEN_MATCH_ID, mid)
        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
      }
      val pendingIntent = PendingIntent.getActivity(
        appContext,
        mid.hashCode(),
        launchIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
      )
      val safeTitle = title?.trim().orEmpty().ifEmpty { "FF TOUR BD - Room Details" }
      val safeMsg = message?.trim().orEmpty().ifEmpty {
        "আপনার ম্যাচের Room ID ও Password প্রকাশ করা হয়েছে। বিস্তারিত দেখতে অ্যাপ ওপেন করুন।"
      }
      val notification = NotificationCompat.Builder(appContext, MainActivity.CHANNEL_ID_MATCH_ROOM)
        .setSmallIcon(R.mipmap.ic_launcher)
        .setContentTitle(safeTitle)
        .setContentText(safeMsg)
        .setStyle(NotificationCompat.BigTextStyle().bigText(safeMsg))
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setDefaults(NotificationCompat.DEFAULT_ALL)
        .setAutoCancel(true)
        .setContentIntent(pendingIntent)
        .build()
      NotificationManagerCompat.from(appContext).notify(("rx_room_" + mid).hashCode(), notification)
      true
    } catch (_: SecurityException) {
      false
    } catch (_: Exception) {
      false
    }
  }

  @JavascriptInterface
  fun copyToClipboard(label: String?, text: String?): Boolean {
    return try {
      val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
      val clip = ClipData.newPlainText(label ?: "FF TOUR BD", text ?: "")
      cm.setPrimaryClip(clip)
      true
    } catch (_: Exception) {
      false
    }
  }

  @JavascriptInterface
  fun saveMatchRoomVault(matchId: String?, roomId: String?, roomPass: String?) {
    val mid = matchId?.trim().orEmpty()
    if (mid.isEmpty()) return
    vaultPrefs.edit()
      .putString("room_id_$mid", roomId?.trim().orEmpty())
      .putString("room_pass_$mid", roomPass?.trim().orEmpty())
      .apply()
  }

  private fun normalizeBridgeMatchType(raw: String?): String {
    val low = raw?.trim()?.lowercase().orEmpty()
    return when {
      low == "2v2" || low == "cs_2v2" || low == "cs 2v2" || low.contains("2v2") -> "2v2"
      low == "squad4" || low == "squad" || low == "cs_squad" || low.contains("squad") || low.contains("4v4") -> "squad4"
      low == "duo" || low.contains("duo") -> "duo"
      else -> "solo"
    }
  }

  @JavascriptInterface
  fun registerMatchMeta(matchId: String?, matchType: String?) {
    val mid = matchId?.trim().orEmpty()
    if (mid.isEmpty()) return
    val normalizedType = normalizeBridgeMatchType(matchType)
    vaultPrefs.edit()
      .putString("match_type_$mid", normalizedType)
      .apply()
  }

  @JavascriptInterface
  fun validateAndRecordJoin(
    matchId: String?,
    matchType: String?,
    userId: String?,
    userEmail: String?,
    payloadJson: String?
  ): String {
    val res = JSONObject()
    val mid = matchId?.trim().orEmpty()
    if (mid.isEmpty()) {
      res.put("ok", false)
      res.put("error", "Invalid match ID.")
      return res.toString()
    }
    val storedRaw = vaultPrefs.getString("match_type_$mid", null)?.trim()?.lowercase()
    val effectiveType = if (!storedRaw.isNullOrEmpty()) {
      normalizeBridgeMatchType(storedRaw)
    } else {
      normalizeBridgeMatchType(matchType)
    }
    val payload = runCatching { JSONObject(payloadJson ?: "{}") }.getOrElse { JSONObject() }

    val playersArr = payload.optJSONArray("players")
    val explicitPlayers = mutableListOf<String>()
    var hasEmptyInArr = false
    if (playersArr != null) {
      for (i in 0 until playersArr.length()) {
        val nm = playersArr.optString(i, "").trim()
        if (nm.isEmpty()) {
          hasEmptyInArr = true
        } else {
          explicitPlayers.add(nm)
        }
      }
      if (hasEmptyInArr) {
        res.put("ok", false)
        res.put("error", "All required player names must be non-empty.")
        return res.toString()
      }
    }

    val p1 = payload.optString("player1Name", payload.optString("leaderName", payload.optString("ign", ""))).trim()
    val p2 = payload.optString("player2Name", payload.optString("teammateName", "")).trim()
    val p3 = payload.optString("player3Name", "").trim()
    val p4 = payload.optString("player4Name", "").trim()

    when (effectiveType) {
      "solo" -> {
        if (playersArr != null) {
          if (explicitPlayers.size != 1) {
            res.put("ok", false)
            res.put("error", "Solo match requires exactly 1 player name.")
            return res.toString()
          }
        } else {
          if (p2.isNotEmpty() || p3.isNotEmpty() || p4.isNotEmpty()) {
            res.put("ok", false)
            res.put("error", "Solo match allows only 1 player.")
            return res.toString()
          }
          if (p1.isEmpty()) {
            res.put("ok", false)
            res.put("error", "Player Name is required for Solo match.")
            return res.toString()
          }
        }
      }
      "duo", "2v2" -> {
        val label = if (effectiveType == "2v2") "CS 2v2" else "Duo"
        if (playersArr != null) {
          if (explicitPlayers.size != 2) {
            res.put("ok", false)
            res.put("error", "$label match requires exactly 2 player names.")
            return res.toString()
          }
        } else {
          if (p3.isNotEmpty() || p4.isNotEmpty()) {
            res.put("ok", false)
            res.put("error", "$label match allows only 2 players.")
            return res.toString()
          }
          if (p1.isEmpty() || p2.isEmpty()) {
            res.put("ok", false)
            res.put("error", "Both Player 1 Name and Player 2 Name are required for $label match.")
            return res.toString()
          }
        }
      }
      "squad4" -> {
        if (playersArr != null) {
          if (explicitPlayers.size != 4) {
            res.put("ok", false)
            res.put("error", "CS Squad (4 Players) requires exactly 4 player names.")
            return res.toString()
          }
        } else if (p1.isEmpty() || p2.isEmpty() || p3.isEmpty() || p4.isEmpty()) {
          res.put("ok", false)
          res.put("error", "All 4 player names (Player 1 to Player 4) are required for CS Squad.")
          return res.toString()
        }
      }
    }

    registerVerifiedJoin(userId, userEmail, mid)
    res.put("ok", true)
    res.put("matchType", effectiveType)
    return res.toString()
  }

  @JavascriptInterface
  fun registerVerifiedJoin(userId: String?, userEmail: String?, matchId: String?) {
    val mid = matchId?.trim().orEmpty()
    if (mid.isEmpty()) return
    val uid = userId?.trim().orEmpty()
    val mail = userEmail?.trim()?.lowercase().orEmpty()
    val editor = vaultPrefs.edit()
    if (uid.isNotEmpty()) editor.putBoolean("joined_${mid}_uid_$uid", true)
    if (mail.isNotEmpty()) editor.putBoolean("joined_${mid}_mail_$mail", true)
    editor.apply()
  }

  @JavascriptInterface
  fun getAuthorizedRoomCredentials(userId: String?, userEmail: String?, matchId: String?): String {
    val res = JSONObject()
    val mid = matchId?.trim().orEmpty()
    val uid = userId?.trim().orEmpty()
    val mail = userEmail?.trim()?.lowercase().orEmpty()
    if (mid.isEmpty() || (uid.isEmpty() && mail.isEmpty())) {
      res.put("authorized", false)
      res.put("joined", false)
      return res.toString()
    }
    val hasUidJoin = uid.isNotEmpty() && vaultPrefs.getBoolean("joined_${mid}_uid_$uid", false)
    val hasMailJoin = mail.isNotEmpty() && vaultPrefs.getBoolean("joined_${mid}_mail_$mail", false)
    val joined = hasUidJoin || hasMailJoin
    if (!joined) {
      res.put("authorized", false)
      res.put("joined", false)
      return res.toString()
    }
    res.put("authorized", true)
    res.put("joined", true)
    res.put("matchId", mid)
    res.put("roomId", vaultPrefs.getString("room_id_$mid", "") ?: "")
    res.put("roomPass", vaultPrefs.getString("room_pass_$mid", "") ?: "")
    return res.toString()
  }

  private val logoLock = Any()

  private fun logoStoreFile(): File {
    return File(appContext.filesDir, "tournament_category_logos.json")
  }

  private fun readLogoStoreUnlocked(): JSONObject {
    val f = logoStoreFile()
    if (!f.exists()) return JSONObject()
    return try {
      val txt = f.readText(Charsets.UTF_8)
      if (txt.isBlank()) JSONObject() else JSONObject(txt)
    } catch (_: Exception) {
      JSONObject()
    }
  }

  private fun writeLogoStoreUnlocked(obj: JSONObject): Boolean {
    return try {
      logoStoreFile().writeText(obj.toString(), Charsets.UTF_8)
      true
    } catch (_: Exception) {
      false
    }
  }

  @JavascriptInterface
  fun saveCategoryLogo(categoryId: String?, logoJson: String?): Boolean {
    val cid = categoryId?.trim().orEmpty()
    val raw = logoJson?.trim().orEmpty()
    if (cid.isEmpty() || raw.isEmpty()) return false
    return synchronized(logoLock) {
      try {
        val store = readLogoStoreUnlocked()
        store.put(cid, JSONObject(raw))
        writeLogoStoreUnlocked(store)
      } catch (_: Exception) {
        false
      }
    }
  }

  @JavascriptInterface
  fun removeCategoryLogo(categoryId: String?): Boolean {
    val cid = categoryId?.trim().orEmpty()
    if (cid.isEmpty()) return false
    return synchronized(logoLock) {
      val store = readLogoStoreUnlocked()
      if (store.has(cid)) {
        store.remove(cid)
        writeLogoStoreUnlocked(store)
      } else {
        true
      }
    }
  }

  @JavascriptInterface
  fun getCategoryLogosJson(): String {
    return synchronized(logoLock) {
      readLogoStoreUnlocked().toString()
    }
  }

  @JavascriptInterface
  fun syncServerTime() {
    executor.execute {
      val serverMs = fetchUtcFromNetwork() ?: return@execute
      val webView = webViewProvider() ?: return@execute
      webView.post {
        webView.evaluateJavascript("window.rxSetServerTime && window.rxSetServerTime($serverMs);", null)
      }
    }
  }

  private fun fetchUtcFromNetwork(): Long? {
    val endpoints = listOf(
      "https://www.google.com/generate_204",
      "https://cloudflare.com/cdn-cgi/trace"
    )
    for (endpoint in endpoints) {
      var conn: HttpURLConnection? = null
      try {
        conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
          requestMethod = "HEAD"
          connectTimeout = 4500
          readTimeout = 4500
          instanceFollowRedirects = false
          useCaches = false
        }
        conn.connect()
        val headerDate = conn.date
        if (headerDate > 1_700_000_000_000L) {
          return headerDate
        }
      } catch (_: Exception) {
      } finally {
        runCatching { conn?.disconnect() }
      }
    }
    return null
  }

  private val dbLock = Any()
  private fun dbStoreFile(): File = File(appContext.filesDir, "rx_tour_bd_database.json")

  @JavascriptInterface
  fun saveDatabase(json: String?): Boolean {
    val raw = json?.trim().orEmpty()
    if (raw.isEmpty()) return false
    return synchronized(dbLock) {
      try {
        dbStoreFile().writeText(raw, Charsets.UTF_8)
        true
      } catch (_: Exception) {
        false
      }
    }
  }

  @JavascriptInterface
  fun loadDatabase(): String {
    return synchronized(dbLock) {
      val f = dbStoreFile()
      if (!f.exists()) "" else {
        try {
          f.readText(Charsets.UTF_8)
        } catch (_: Exception) {
          ""
        }
      }
    }
  }

  private fun normalizeExternalUrl(rawUrl: String?): String {
    var s = rawUrl?.trim().orEmpty()
    if (s.isEmpty()) return ""
    if (s.startsWith("@")) {
      s = "https://t.me/" + s.substring(1).trim()
    } else if (!s.startsWith("http://", ignoreCase = true) &&
               !s.startsWith("https://", ignoreCase = true) &&
               !s.startsWith("tg://", ignoreCase = true) &&
               !s.startsWith("mailto:", ignoreCase = true)) {
      s = if (s.contains(".")) "https://$s" else "https://t.me/$s"
    }
    return s
  }

  private fun isTelegramUri(uri: Uri): Boolean {
    val scheme = uri.scheme?.lowercase().orEmpty()
    val host = uri.host?.lowercase().orEmpty()
    return scheme == "tg" || host == "t.me" || host == "www.t.me" || host == "telegram.me" || host == "telegram.dog"
  }

  private fun launchTelegramOrBrowser(context: Context, rawUrl: String?): Boolean {
    val url = normalizeExternalUrl(rawUrl)
    if (url.isEmpty()) return false
    val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false

    if (isTelegramUri(uri)) {
      val telegramPackages = listOf(
        "org.telegram.messenger",
        "org.telegram.messenger.web",
        "org.thunderdog.challegram",
        "tw.nekomimi.nekogram"
      )
      for (pkg in telegramPackages) {
        val launched = runCatching {
          val tgIntent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage(pkg)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
          }
          context.startActivity(tgIntent)
          true
        }.getOrDefault(false)
        if (launched) return true
      }

      // If tg:// scheme failed to resolve a Telegram app, convert to https://t.me/ for browser fallback
      if (uri.scheme.equals("tg", ignoreCase = true)) {
        val domain = uri.getQueryParameter("domain")?.trim().orEmpty()
        val invite = uri.getQueryParameter("invite")?.trim().orEmpty()
        val fallbackHttp = when {
          domain.isNotEmpty() -> "https://t.me/$domain"
          invite.isNotEmpty() -> "https://t.me/+$invite"
          else -> "https://t.me"
        }
        return runCatching {
          val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(fallbackHttp)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
          }
          context.startActivity(browserIntent)
          true
        }.getOrDefault(false)
      }
    }

    return runCatching {
      val intent = Intent(Intent.ACTION_VIEW, uri).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
      context.startActivity(intent)
      true
    }.getOrDefault(false)
  }

  @JavascriptInterface
  fun openTelegramOrExternal(rawUrl: String?): Boolean {
    return launchTelegramOrBrowser(appContext, rawUrl)
  }

  @JavascriptInterface
  fun downloadApkFile(apkUrl: String?, fileName: String?): Boolean {
    val urlStr = apkUrl?.trim().orEmpty()
    if (urlStr.isEmpty()) return false
    return try {
      val uri = Uri.parse(urlStr)
      val req = android.app.DownloadManager.Request(uri).apply {
        setTitle(fileName?.trim().orEmpty().ifEmpty { "FF TOUR BD Update.apk" })
        setDescription("Downloading official APK file...")
        setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        setDestinationInExternalPublicDir(android.os.Environment.DIRECTORY_DOWNLOADS, fileName?.trim().orEmpty().ifEmpty { "FF_TOUR_BD.apk" })
        allowScanningByMediaScanner()
      }
      val dm = appContext.getSystemService(Context.DOWNLOAD_SERVICE) as? android.app.DownloadManager ?: return false
      dm.enqueue(req)
      true
    } catch (_: Exception) {
      false
    }
  }
}
@Composable
fun RxTourBdHost(
  pendingMatchId: String? = null,
  onConsumePendingMatchId: () -> Unit = {},
  onExitApp: () -> Unit
) {
  val localContext = LocalContext.current
  var webViewRef by remember { mutableStateOf<WebView?>(null) }
  var webPageReady by remember { mutableStateOf(false) }
  var pendingFileCallback by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }

  val notifPermissionLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
      val wv = webViewRef ?: return@rememberLauncherForActivityResult
      wv.post {
        wv.evaluateJavascript("window.rxOnNotifPermissionResult && window.rxOnNotifPermissionResult($granted);", null)
      }
    }

  val requestNotifPerm: () -> Unit = {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      val already = ContextCompat.checkSelfPermission(
        localContext,
        Manifest.permission.POST_NOTIFICATIONS
      ) == PackageManager.PERMISSION_GRANTED
      if (!already) {
        runCatching {
          notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
      }
    }
  }

  LaunchedEffect(Unit) {
    requestNotifPerm()
  }

  LaunchedEffect(pendingMatchId, webPageReady) {
    val mid = pendingMatchId?.trim().orEmpty()
    val wv = webViewRef
    if (mid.isNotEmpty() && webPageReady && wv != null) {
      val quotedId = JSONObject.quote(mid)
      wv.post {
        wv.evaluateJavascript("window.rxOpenMatchFromNotification && window.rxOpenMatchFromNotification($quotedId);", null)
      }
      onConsumePendingMatchId()
    }
  }

  val imagePickerLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
      val callback = pendingFileCallback
      pendingFileCallback = null
      if (uri != null) {
        callback?.onReceiveValue(arrayOf(uri))
      } else {
        callback?.onReceiveValue(null)
      }
    }

  BackHandler {
    val webView = webViewRef
    if (webView != null) {
      webView.evaluateJavascript("(window.rxHandleBack ? window.rxHandleBack() : 'exit')") { result ->
        val cleaned = result?.trim('"')
        if (cleaned != "handled") {
          if (webView.canGoBack()) {
            webView.goBack()
          } else {
            onExitApp()
          }
        }
      }
    } else {
      onExitApp()
    }
  }

  Box(
    modifier =
      Modifier.fillMaxSize()
        .background(ComposeColor(0xFF06080F))
        .windowInsetsPadding(WindowInsets.safeDrawing)
  ) {
    AndroidView(
      modifier = Modifier.fillMaxSize(),
      factory = { context ->
        WebView(context).apply {
          setBackgroundColor(Color.parseColor("#06080F"))
          settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            cacheMode = WebSettings.LOAD_NO_CACHE
          }
          overScrollMode = WebView.OVER_SCROLL_NEVER
          isVerticalScrollBarEnabled = false
          isHorizontalScrollBarEnabled = false

          val rxBridge = RxBridge(
            appContext = context.applicationContext,
            webViewProvider = { webViewRef },
            requestNotifPermCallback = requestNotifPerm
          )
          addJavascriptInterface(rxBridge, "RxAndroidBridge")

          webChromeClient =
            object : WebChromeClient() {
              override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
              ): Boolean {
                pendingFileCallback?.onReceiveValue(null)
                pendingFileCallback = filePathCallback
                return try {
                  imagePickerLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                  )
                  true
                } catch (_: Exception) {
                  pendingFileCallback?.onReceiveValue(null)
                  pendingFileCallback = null
                  false
                }
              }
            }

          webViewClient =
            object : WebViewClient() {
              override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                webPageReady = true
              }

              override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
              ): Boolean {
                val uri = request?.url ?: return false
                val scheme = uri.scheme?.lowercase() ?: ""
                if (scheme == "http" || scheme == "https" || scheme == "tg" || scheme == "mailto") {
                  rxBridge.openTelegramOrExternal(uri.toString())
                  return true
                }
                return false
              }
            }

          loadUrl("file:///android_asset/index.html")
          webViewRef = this
        }
      },
      update = { webViewRef = it }
    )
  }
}
