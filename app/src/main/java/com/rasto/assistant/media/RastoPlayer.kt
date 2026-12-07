package com.rasto.assistant.media

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.session.MediaSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** NewPipe Extractor için basit HTTP indirici (anahtarsız, hesapsız). */
class SimpleDownloader : Downloader() {
    override fun execute(request: Request): Response {
        val conn = URL(request.url()).openConnection() as HttpURLConnection
        conn.requestMethod = request.httpMethod()
        conn.connectTimeout = 15_000
        conn.readTimeout = 20_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", YouTubeAudio.DESKTOP_UA)
        request.headers().forEach { (k, vs) ->
            // Sıkıştırmayı biz çözmüyoruz; düz metin iste
            if (!k.equals("Accept-Encoding", true)) vs.forEachIndexed { i, v -> if (i == 0) conn.setRequestProperty(k, v) else conn.addRequestProperty(k, v) }
        }
        request.dataToSend()?.let { data -> conn.doOutput = true; conn.outputStream.use { it.write(data) } }
        val code = conn.responseCode
        if (code == 429) { conn.disconnect(); throw ReCaptchaException("reCaptcha Challenge requested", request.url()) }
        val body = try { (if (code >= 400) conn.errorStream else conn.inputStream)?.use { it.readBytes().toString(Charsets.UTF_8) } } catch (_: IOException) { null }
        val headers = conn.headerFields.filterKeys { it != null }
        return Response(code, conn.responseMessage ?: "", headers, body, conn.url.toString())
    }
}

/** YouTube videosunun ses akışını bulur (NewPipe Extractor, GPL-3.0). */
object YouTubeAudio {
    const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"

    data class Track(val url: String, val userAgent: String, val title: String, val author: String)

    @Volatile private var inited = false

    @Synchronized private fun init() {
        if (!inited) {
            NewPipe.init(SimpleDownloader(), Localization("tr", "TR"), ContentCountry("TR"))
            inited = true
        }
    }

    /** Engelleyici ağ işlemi: IO iş parçacığında çağır. */
    fun resolve(videoId: String): Track {
        init()
        val info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$videoId")
        val streams: List<AudioStream> = info.audioStreams.filter { it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.content.startsWith("http") }
        val best = streams.sortedWith(
            compareByDescending<AudioStream> { if (it.format == MediaFormat.M4A) 1 else 0 }.thenByDescending { it.averageBitrate }
        ).firstOrNull() ?: throw IOException("Bu videonun ses akışı bulunamadı")
        val url = best.content
        val ua = when {
            YoutubeParsingHelper.isAndroidStreamingUrl(url) -> YoutubeParsingHelper.getAndroidUserAgent(null)
            YoutubeParsingHelper.isIosStreamingUrl(url) -> YoutubeParsingHelper.getIosUserAgent(null)
            YoutubeParsingHelper.isVisionOsStreamingUrl(url) -> YoutubeParsingHelper.getVisionOsUserAgent(null)
            else -> DESKTOP_UA
        }
        return Track(url, ua, info.name ?: "", info.uploaderName ?: "")
    }
}

/**
 * RASTO'nun kendi müzik çaları: ekran kapalı/kilitliyken de arka planda çalar.
 * Medya oturumu sayesinde kulaklık tuşları ve "müziği durdur / devam et" komutları çalışır.
 * Ses odağını kendisi yönetir: "Rasto" deyince durur, iş bitince devam eder.
 */
object RastoPlayer {
    private var player: ExoPlayer? = null
    private var session: MediaSession? = null
    @Volatile var nowPlaying: String = ""
        private set

    /** Çalıyor mu (her iş parçacığından okunabilir) */
    @Volatile var isPlaying: Boolean = false
        private set
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    private fun ensure(context: Context): ExoPlayer {
        player?.let { return it }
        val p = ExoPlayer.Builder(context.applicationContext).build()
        p.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
        p.setHandleAudioBecomingNoisy(true) // kulaklık çıkarılınca dur
        p.setWakeMode(C.WAKE_MODE_NETWORK)  // ekran kapalıyken akış kesilmesin
        p.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) { isPlaying = playing }
        })
        player = p
        session = try { MediaSession.Builder(context.applicationContext, p).setId("rasto_music").build() } catch (_: Exception) { null }
        return p
    }

    /** Şarkıyı çalar. Başarılıysa null, değilse kullanıcıya söylenecek hata nedeni döner. */
    suspend fun play(context: Context, videoId: String, fallbackTitle: String): String? {
        val track = try { withContext(Dispatchers.IO) { YouTubeAudio.resolve(videoId) } } catch (e: Exception) {
            return "YouTube ses akışı alınamadı (${e.javaClass.simpleName})"
        }
        return withContext(Dispatchers.Main) {
            val p = ensure(context)
            val ds = DefaultHttpDataSource.Factory().setUserAgent(track.userAgent).setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(15_000).setReadTimeoutMs(20_000)
            val title = track.title.ifBlank { fallbackTitle }
            val item = MediaItem.Builder().setUri(track.url).setMediaId(videoId)
                .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(track.author).build()).build()
            p.setMediaSource(ProgressiveMediaSource.Factory(ds).createMediaSource(item))
            p.prepare()
            p.playWhenReady = true
            nowPlaying = title
            // Gerçekten çalmaya başladı mı? (sahte "çalıyor" deme)
            val started = CompletableDeferred<String?>()
            val l = object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) { if (isPlaying) started.complete(null) }
                override fun onPlayerError(error: PlaybackException) { started.complete("çalma hatası: ${error.errorCodeName}") }
            }
            p.addListener(l)
            val r = withTimeoutOrNull(15_000) { started.await() } ?: if (p.isPlaying) null else "akış 15 saniyede başlamadı"
            p.removeListener(l)
            r
        }
    }

    // ExoPlayer yalnızca ana iş parçacığından kullanılabilir
    fun pause() { main.post { try { player?.pause() } catch (_: Exception) { } } }
    fun resume() { main.post { try { player?.play() } catch (_: Exception) { } } }

    fun release() {
        main.post {
            try { session?.release(); player?.release() } catch (_: Exception) { }
            session = null; player = null; nowPlaying = ""; isPlaying = false
        }
    }
}
