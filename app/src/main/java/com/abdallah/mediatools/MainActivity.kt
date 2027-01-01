package com.abdallah.mediatools
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.webkit.*
import org.json.*
import java.io.File

class MainActivity : Activity() {
  @Volatile private var shared = ""

  override fun onCreate(b: Bundle?) {
    super.onCreate(b)
    val web = WebView(this)
    web.settings.javaScriptEnabled = true
    web.webChromeClient = WebChromeClient()
    web.addJavascriptInterface(Bridge(), "App")
    web.loadUrl("file:///android_asset/index.html")
    setContentView(web)
    if (b == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) take(intent)
    val perms = mutableListOf<String>()
    if (Build.VERSION.SDK_INT >= 33) perms.add(android.Manifest.permission.POST_NOTIFICATIONS)
    if (Build.VERSION.SDK_INT < 30) perms.add(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
    if (perms.isNotEmpty()) requestPermissions(perms.toTypedArray(), 1)
    if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) startActivity(Intent(
      Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
  }

  override fun onNewIntent(i: Intent) { super.onNewIntent(i); take(i) }

  private fun take(i: Intent) {
    if (i.action != Intent.ACTION_SEND) return
    shared = Regex("https?://\\S+").find(i.getStringExtra(Intent.EXTRA_TEXT) ?: "")?.value ?: ""
  }

  private fun send(json: String) {
    val i = Intent(this, JobService::class.java).putExtra("job", json)
    if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
  }

  inner class Bridge {
    @JavascriptInterface fun root(): String = Environment.getExternalStorageDirectory().path
    @JavascriptInterface fun ls(path: String): String = JSONArray(
      (File(path).listFiles() ?: emptyArray()).filter { !it.name.startsWith(".") }
        .sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
        .map { JSONObject().put("n", it.name).put("p", it.path).put("d", it.isDirectory) }).toString()
    @JavascriptInterface fun start(json: String) = runOnUiThread { send(json) }
    @JavascriptInterface fun cancel() = JobService.cancel()
    @JavascriptInterface fun state(): String {
      val s = shared; shared = ""
      return JSONObject().put("p", JobService.progress).put("t", JobService.text)
        .put("n", JobService.pending).put("url", s).toString()
    }
  }
}
