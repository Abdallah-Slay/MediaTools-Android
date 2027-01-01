package com.abdallah.mediatools
import android.app.*
import android.content.Intent
import android.media.MediaScannerConnection
import android.os.*
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.*
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

class JobService : Service() {
  companion object {
    @Volatile var progress = 0
    @Volatile var text = "⏳ Ready"
    @Volatile var pending = 0
    @Volatile private var generation = 0
    @Volatile private var proc: java.lang.Process? = null
    fun cancel() { generation++; YoutubeDL.getInstance().destroyProcessById("job"); proc?.destroy() }
  }
  private val worker = Executors.newSingleThreadExecutor()
  private val main = Handler(Looper.getMainLooper())
  private lateinit var lock: PowerManager.WakeLock
  private var ready = false
  private var last = 0L

  override fun onBind(i: Intent?): IBinder? = null
  override fun onCreate() {
    super.onCreate()
    lock = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mt:job")
    if (Build.VERSION.SDK_INT >= 26) getSystemService(NotificationManager::class.java)
      .createNotificationChannel(NotificationChannel("jobs", "Downloads", NotificationManager.IMPORTANCE_LOW))
  }
  override fun onDestroy() { if (lock.isHeld) lock.release(); worker.shutdown() }

  private fun note(): Notification {
    val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "jobs") else Notification.Builder(this)
    val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
    val stop = PendingIntent.getService(this, 1, Intent(this, JobService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
    return b.setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle("Media Tools").setContentText(text)
      .setProgress(100, progress, false).setContentIntent(open).setOnlyAlertOnce(true)
      .addAction(Notification.Action.Builder(null, "Cancel", stop).build()).build()
  }

  private fun say(p: Int, t: String, force: Boolean = false) {
    progress = p; text = t
    if (force || SystemClock.elapsedRealtime() - last > 1000) {
      last = SystemClock.elapsedRealtime()
      getSystemService(NotificationManager::class.java).notify(1, note())
    }
  }

  override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
    if (i?.action == "stop") { cancel(); if (pending == 0) stopSelf(); return START_NOT_STICKY }
    startForeground(1, note())
    val json = i?.getStringExtra("job")
    if (json == null) { stopSelf(); return START_NOT_STICKY }
    pending++; lock.acquire(6 * 3600 * 1000L)
    val gen = generation
    worker.execute {
      var result = "⛔ تم الإلغاء"
      try {
        if (gen == generation) {
          if (!ready) { say(0, "⏳ تجهيز…", true); YoutubeDL.getInstance().init(application); FFmpeg.getInstance().init(application); ready = true }
          run(JSONObject(json), gen)
          if (gen == generation) result = "✅ تم بنجاح"
        }
      } catch (e: Exception) { if (gen == generation) result = "❌ " + (e.message ?: "error").takeLast(300) }
      main.post {
        pending--; say(if (result.startsWith("✅")) 100 else 0, result, true)
        if (pending == 0) {
          if (lock.isHeld) lock.release()
          if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_DETACH)
          stopSelf()
        }
      }
    }
    return START_NOT_STICKY
  }

  private fun scan(f: File) = MediaScannerConnection.scanFile(this, arrayOf(f.path), null, null)

  private fun run(j: JSONObject, gen: Int) {
    var failed = 0; var error = ""
    fun each(items: List<String>, block: (String) -> Unit) = items.forEachIndexed { n, s ->
      if (gen == generation) {
        say(0, "⏳ ${n + 1}/${items.size}", true)
        try { block(s) } catch (e: Exception) { failed++; error = e.message ?: "error" }
      }
    }
    when (j.getString("op")) {
      "update" -> update(true)
      "convert" -> {
        val a = j.getJSONArray("files")
        if (a.length() == 0) throw Exception("اختر ملفات أولاً")
        each(List(a.length()) { a.getString(it) }) { convert(File(it), j.getString("format")) }
      }
      else -> {
        update(false)
        val links = Regex("https?://\\S+").findAll(j.getString("links")).map { it.value }.toList()
        if (links.isEmpty()) throw Exception("ضع رابطاً")
        each(links) {
          try { download(j, it) }
          catch (e: Exception) {
            if (gen != generation || e.message?.contains("403") != true) throw e
            update(true); download(j, it)
          }
        }
      }
    }
    if (failed > 0) throw Exception("فشل $failed: ${error.takeLast(250)}")
  }

  private fun download(j: JSONObject, url: String) {
    val dir = File(Environment.getExternalStorageDirectory(), "Download/MediaTools")
    dir.mkdirs()
    val started = System.currentTimeMillis()
    val r = YoutubeDLRequest(url)
    r.addOption("-o", dir.path + "/%(title).100B [%(id)s].%(ext)s")
    r.addOption(if (j.optBoolean("playlist")) "--yes-playlist" else "--no-playlist")
    r.addOption("--no-mtime")
    if (j.optString("kind") == "audio") {
      val f = j.getString("format")
      r.addOption("-x"); r.addOption("--audio-format", f); r.addOption("--audio-quality", "0")
      r.addOption("--embed-metadata")
      if (f != "wav") r.addOption("--embed-thumbnail")
    } else {
      val q = j.optString("quality", "best")
      val h = if (q == "best") "" else "[height<=$q]"
      r.addOption("-f", "bv*$h+ba/b$h/b")
      r.addOption("-S", "res,vcodec:h264,acodec:m4a")
      r.addOption("--merge-output-format", "mp4")
    }
    r.addOption("--retries", "10"); r.addOption("--fragment-retries", "10")
    val percent = Regex("""^\[download\]\s+([\d.]+)%""")
    val playlist = Regex("""Downloading item (\d+) of (\d+)""")
    val formats = Regex("""Downloading \d+ format\(s\): (\S+)""")
    var item = 0; var items = 1; var streams = 1; var stream = 0; var frac = 0f; var label = "⏳ جاري التجهيز…"
    say(0, label, true)
    try { YoutubeDL.getInstance().execute(r, "job") { _, _, line ->
      playlist.find(line)?.let { item = it.groupValues[1].toInt() - 1; items = it.groupValues[2].toInt(); stream = 0; frac = 0f }
      formats.find(line)?.let { streams = it.groupValues[1].split("+").size; stream = 0; frac = 0f }
      if (line.startsWith("[download] Destination:")) { stream++; label = "⬇ جاري التحميل" }
      percent.find(line)?.let {
        val done = (maxOf(stream, 1) - 1 + it.groupValues[1].toFloat() / 100) / streams
        frac = maxOf(frac, minOf(done, 1f) * 0.9f)
      }
      if (listOf("[Merger]", "[ExtractAudio]", "[Metadata]", "[EmbedThumbnail]", "[ThumbnailsConvertor]").any { line.startsWith(it) }) {
        frac = maxOf(frac, 0.95f); label = "⚙ جاري المعالجة"
      }
      val total = ((item + frac) / items * 100).toInt().coerceIn(0, 99)
      say(total, "$label  $total%" + if (items > 1) "  (${item + 1}/$items)" else "")
    } }
    finally { dir.listFiles()?.filter { it.lastModified() >= started - 2000 }?.forEach { scan(it) } }
  }

  private fun update(force: Boolean) {
    val prefs = getSharedPreferences("mt", MODE_PRIVATE)
    if (!force && System.currentTimeMillis() - prefs.getLong("updated", 0) < 86_400_000L) return
    say(0, "⏳ تحديث yt-dlp…", true)
    try {
      YoutubeDL.getInstance().updateYoutubeDL(application, YoutubeDL.UpdateChannel.NIGHTLY)
      prefs.edit().putLong("updated", System.currentTimeMillis()).apply()
    } catch (e: Exception) { say(0, "⚠ تعذر تحديث yt-dlp", true) }
  }

  private fun convert(src: File, f: String) {
    var out = File(src.parentFile, "${src.nameWithoutExtension}.$f"); var n = 1
    while (out.exists()) out = File(src.parentFile, "${src.nameWithoutExtension} (${n++}).$f")
    val args = when (f) {
      "mp4", "mov" -> "-c:v libx264 -crf 20 -pix_fmt yuv420p -vf scale=trunc(iw/2)*2:trunc(ih/2)*2 -c:a aac -b:a 192k"
      "mkv" -> "-c copy"
      "webm" -> "-c:v libvpx-vp9 -crf 32 -b:v 0 -c:a libopus"
      "gif" -> "-vf fps=12,scale=480:-1 -an"
      "jpg", "png", "webp" -> "-frames:v 1"
      "mp3" -> "-vn -c:a libmp3lame -b:a 320k"
      "flac" -> "-vn -c:a flac"
      "wav" -> "-vn -c:a pcm_s16le"
      "ogg" -> "-vn -c:a libvorbis -q:a 10"
      "opus" -> "-vn -c:a libopus -b:a 256k"
      else -> "-vn -c:a aac -b:a 320k"
    }.split(" ")
    val base = File(noBackupFilesDir, "youtubedl-android/packages")
    val pb = ProcessBuilder(listOf(applicationInfo.nativeLibraryDir + "/libffmpeg.so",
      "-hide_banner", "-loglevel", "error", "-n", "-i", src.path) + args + out.path)
    pb.environment()["LD_LIBRARY_PATH"] = "$base/ffmpeg/usr/lib:$base/python/usr/lib"
    val p = pb.redirectErrorStream(true).start(); proc = p
    val log = p.inputStream.bufferedReader().readText()
    if (p.waitFor() != 0) { out.delete(); throw Exception(log.takeLast(250)) }
    scan(out)
  }
}
