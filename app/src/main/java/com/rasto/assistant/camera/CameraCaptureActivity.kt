package com.rasto.assistant.camera

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.rasto.assistant.RastoApp
import com.rasto.assistant.core.ActivityLauncher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Kamera aracı ile kamera ekranı arasındaki köprü: istek → sonuç. */
object CameraBridge {
    sealed class Result {
        data class Saved(val uri: Uri, val name: String, val mime: String) : Result()
        data class Failed(val reason: String) : Result()
    }

    internal var pending: CompletableDeferred<Result>? = null
    @Volatile internal var activeRecording: Recording? = null
    @Volatile internal var stopRequested = false

    val isRecording: Boolean get() = activeRecording != null

    /** Kamera ekranını açar, (geri sayım + çekim) sonucunu bekler. Video için kayıt BAŞLADIĞINDA döner. */
    suspend fun capture(context: Context, front: Boolean, delaySec: Int, video: Boolean, durationSec: Int?): Result {
        if (isRecording) return Result.Failed("zaten bir video kaydı sürüyor")
        val d = CompletableDeferred<Result>()
        pending = d
        stopRequested = false
        val i = Intent(context, CameraCaptureActivity::class.java)
            .putExtra("front", front).putExtra("delay", delaySec).putExtra("video", video)
            .putExtra("duration", durationSec ?: 0)
        val o = ActivityLauncher.launch(context, i, "RASTO kamera")
        if (o != ActivityLauncher.Outcome.OPENED && o != ActivityLauncher.Outcome.OPENED_LOCKED && o != ActivityLauncher.Outcome.UNVERIFIED) {
            pending = null
            return Result.Failed(if (o == ActivityLauncher.Outcome.NOTIFIED) "kamera ekranı arka planda açılamadı, bildirimden dokun" else "kamera ekranı açılamadı")
        }
        return withTimeoutOrNull((delaySec + 25) * 1000L) { d.await() } ?: Result.Failed("kamera zaman aşımına uğradı").also { pending = null }
    }

    fun stopRecording(): Boolean {
        val r = activeRecording ?: return false
        stopRequested = true
        try { r.stop() } catch (_: Exception) { }
        return true
    }

    internal fun finish(r: Result) { pending?.complete(r); pending = null }
}

/**
 * RASTO'nun kendi kamera ekranı (CameraX): geri sayım, sesli sayma, fotoğraf/video, galeriye kayıt.
 * Ekran kilitliyken de açılır (kilidi açmaz; yalnızca kamera görünür).
 */
class CameraCaptureActivity : ComponentActivity() {
    private val countdown = mutableStateOf("")
    private val status = mutableStateOf("Kamera hazırlanıyor…")
    private val recording = mutableStateOf(false)

    @SuppressLint("MissingPermission")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val front = intent.getBooleanExtra("front", false)
        val delaySec = intent.getIntExtra("delay", 0)
        val video = intent.getBooleanExtra("video", false)
        val duration = intent.getIntExtra("duration", 0)
        val previewView = PreviewView(this)

        setContent {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                AndroidView({ previewView }, Modifier.fillMaxSize())
                if (countdown.value.isNotBlank()) Text(countdown.value, color = Color.White, fontSize = 120.sp, modifier = Modifier.align(Alignment.Center))
                Text(status.value, color = Color.White, fontSize = 16.sp, modifier = Modifier.align(Alignment.TopCenter).padding(top = 48.dp).background(Color(0x88000000)).padding(8.dp))
                if (recording.value) Button(
                    onClick = { CameraBridge.stopRecording() },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE53935)),
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 48.dp)
                ) { Text("Kaydı durdur") }
            }
        }

        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val provider = try { providerFuture.get() } catch (e: Exception) { fail("kamera açılamadı"); return@addListener }
            val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val imageCapture = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build()
            val recorder = Recorder.Builder().setQualitySelector(QualitySelector.from(Quality.HD)).build()
            val videoCapture = VideoCapture.withOutput(recorder)
            try {
                provider.unbindAll()
                if (video) provider.bindToLifecycle(this, selector, preview, videoCapture)
                else provider.bindToLifecycle(this, selector, preview, imageCapture)
            } catch (e: Exception) { fail("bu kamera kullanılamıyor (${e.javaClass.simpleName})"); return@addListener }

            lifecycleScope.launch {
                status.value = if (video) "Video" else if (front) "Selfie" else "Fotoğraf"
                delay(600) // önizleme ve odak otursun
                for (n in delaySec downTo 1) {
                    countdown.value = n.toString()
                    // Sesli geri sayım (kısa sürelerde her saniye, uzunlarda son 5 saniye)
                    if (n <= 5 || delaySec <= 10) launch { try { RastoApp.c.tts.speak(n.toString()) } catch (_: Exception) { } } else RastoApp.c.tts.beep()
                    delay(1000)
                }
                countdown.value = ""
                if (video) startVideo(videoCapture, duration) else takePhoto(imageCapture)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun stamp() = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())

    private fun takePhoto(ic: ImageCapture) {
        status.value = "Çekiliyor…"
        val name = "RASTO_${stamp()}.jpg"
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= 29) put(MediaStore.MediaColumns.RELATIVE_PATH, "DCIM/RASTO")
        }
        val opts = ImageCapture.OutputFileOptions.Builder(contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv).build()
        try { RastoApp.c.tts.beep() } catch (_: Exception) { }
        ic.takePicture(opts, ContextCompat.getMainExecutor(this), object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(out: ImageCapture.OutputFileResults) {
                val uri = out.savedUri
                // Doğrulama: dosya gerçekten kaydedildi mi?
                val ok = uri != null && try { contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize > 0 } == true } catch (_: Exception) { false }
                if (ok) { status.value = "Kaydedildi ✓"; CameraBridge.finish(CameraBridge.Result.Saved(uri!!, name, "image/jpeg")) }
                else CameraBridge.finish(CameraBridge.Result.Failed("fotoğraf dosyası kaydedilemedi"))
                lifecycleScope.launch { delay(900); finish() }
            }
            override fun onError(e: ImageCaptureException) { fail("kamera hatası (${e.imageCaptureError})") }
        })
    }

    @SuppressLint("MissingPermission")
    private fun startVideo(vc: VideoCapture<Recorder>, duration: Int) {
        val name = "RASTO_${stamp()}.mp4"
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= 29) put(MediaStore.MediaColumns.RELATIVE_PATH, "DCIM/RASTO")
        }
        val out = MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI).setContentValues(cv).build()
        // Sesli video: mikrofon RASTO'nun uyandırma dinlemesiyle paylaşılır; kayıt sırasında uyandırma duraklar
        val pending = vc.output.prepareRecording(this, out).apply {
            if (ContextCompat.checkSelfPermission(this@CameraCaptureActivity, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) withAudioEnabled()
        }
        var reported = false
        CameraBridge.activeRecording = pending.start(ContextCompat.getMainExecutor(this)) { ev ->
            when (ev) {
                is VideoRecordEvent.Start -> {
                    recording.value = true; status.value = "● Kayıt"
                    if (!reported) { reported = true; CameraBridge.finish(CameraBridge.Result.Saved(Uri.EMPTY, name, "video/mp4")) }
                    if (duration > 0) lifecycleScope.launch { delay(duration * 1000L); CameraBridge.stopRecording() }
                }
                is VideoRecordEvent.Finalize -> {
                    recording.value = false
                    CameraBridge.activeRecording = null
                    if (ev.hasError()) {
                        status.value = "Kayıt hatası"
                        if (!reported) { reported = true; CameraBridge.finish(CameraBridge.Result.Failed("video kaydedilemedi (${ev.error})")) }
                    } else {
                        status.value = "Video kaydedildi ✓"
                        // Paylaşım için gerçek dosyayı bağlama yaz
                        try {
                            RastoApp.c.convo.lastFiles = listOf(com.rasto.assistant.tools.FoundFile(name, null, ev.outputResults.outputUri, 0, System.currentTimeMillis(), "video/mp4"))
                            RastoApp.c.tts.let { kotlinx.coroutines.MainScope().launch { it.speak("Video kaydedildi.") } }
                        } catch (_: Exception) { }
                    }
                    lifecycleScope.launch { delay(900); finish() }
                }
            }
        }
    }

    private fun fail(reason: String) {
        status.value = "Hata: $reason"
        CameraBridge.finish(CameraBridge.Result.Failed(reason))
        lifecycleScope.launch { delay(1500); finish() }
    }

    override fun onDestroy() {
        // Ekran kapatılırsa kayıt da düzgün biter
        if (isFinishing) CameraBridge.stopRecording()
        if (CameraBridge.pending != null) CameraBridge.finish(CameraBridge.Result.Failed("kamera ekranı kapatıldı"))
        super.onDestroy()
    }
}
