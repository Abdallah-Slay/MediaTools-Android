package com.abdallah.mediatools
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.webkit.*
import org.json.*
import java.io.File

open class MainActivity : Activity() {
  protected open fun sharedUrl() = ""

  override fun onCreate(b: Bundle?) {
    super.onCreate(b)
    val web = WebView(this)
    web.settings.javaScriptEnabled = true
    web.webChromeClient = WebChromeClient()
    web.setBackgroundColor(Color.TRANSPARENT)
    web.addJavascriptInterface(Bridge(), "App")
    web.loadUrl("file:///android_asset/index.html")
    setContentView(web)
    val perms = mutableListOf<String>()
    if (Build.VERSION.SDK_INT >= 33) perms.add(android.Manifest.permission.POST_NOTIFICATIONS)
    if (Build.VERSION.SDK_INT < 30) perms.add(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
    if (perms.isNotEmpty()) requestPermissions(perms.toTypedArray(), 1)
    if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) startActivity(Intent(
      Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
  }

  inner class Bridge {
    @JavascriptInterface fun shared(): String = sharedUrl()
    @JavascriptInterface fun close() = runOnUiThread { finish() }
    @JavascriptInterface fun root(): String = Environment.getExternalStorageDirectory().path
    @JavascriptInterface fun ls(path: String): String = JSONArray(
      (File(path).listFiles() ?: emptyArray()).filter { !it.name.startsWith(".") }
        .sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
        .map { JSONObject().put("n", it.name).put("p", it.path).put("d", it.isDirectory) }).toString()
    @JavascriptInterface fun start(json: String) = runOnUiThread {
      val i = Intent(this@MainActivity, JobService::class.java).putExtra("job", json)
      if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
    }
    @JavascriptInterface fun cancel() = JobService.cancel()
    @JavascriptInterface fun state(): String = JSONObject().put("p", JobService.progress)
      .put("t", JobService.text).put("n", JobService.pending).toString()
  }
}

class ShareActivity : MainActivity() {
  override fun sharedUrl() =
    Regex("https?://\\S+").find(intent.getStringExtra(Intent.EXTRA_TEXT) ?: "")?.value ?: ""
}
