package br.com.orbita.app

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import java.io.File

/** Uma música, um vídeo ou outro arquivo a abrir: do aparelho ou entregue por outro app. */
class Peca(val name: String, val uri: Uri, val file: File? = null) {
    constructor(f: File) : this(f.name, Uri.fromFile(File(f.path)), f)   // fromFile: nomes com # ou % também abrem
}

fun clock(ms: Long): String { val s = maxOf(0, ms) / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }

/** Onde a pessoa parou em cada PDF e vídeo. Nada do que está oculto é anotado. */
object Paradas {
    private fun p(c: Context) = c.getSharedPreferences("paradas", Context.MODE_PRIVATE)
    private fun key(f: Peca) = Integer.toHexString((f.file?.path ?: f.uri.toString()).hashCode()) + "_" + (f.file?.length() ?: 0)
    fun get(c: Context, f: Peca) = p(c).getLong(key(f), 0)
    fun put(c: Context, f: Peca, v: Long) { val s = p(c); if (s.all.size > 400) s.edit().clear().apply(); if (v > 0) s.edit().putLong(key(f), v).apply() else s.edit().remove(key(f)).apply() }
}

/** A música que está tocando. Continua com a tela apagada ou em outro app; a do Reservado para ao fechar. */
@OptIn(UnstableApi::class)
object Som {
    var player: ExoPlayer? = null; private set
    var list: List<Peca> = emptyList(); private set
    var secret = false; private set
    var error: String? = null; private set
    var title = ""; private set
    var artist = ""; private set
    var art: Bitmap? = null; private set
    val watchers = LinkedHashSet<() -> Unit>()
    val now get() = player?.let { list.getOrNull(it.currentMediaItemIndex) }
    private val main = Handler(Looper.getMainLooper())
    private val reader = java.util.concurrent.Executors.newSingleThreadExecutor()
    // A internet pode demorar: a capa é procurada à parte, sem atrasar o nome da próxima música.
    private val covers = java.util.concurrent.Executors.newSingleThreadExecutor()
    /** Volume do que está saindo agora, para a tela acompanhar. Lido do próprio som, sem microfone. */
    @Volatile var level = 0f; private set
    private class Medidor : androidx.media3.exoplayer.audio.TeeAudioProcessor.AudioBufferSink {
        private var enc = 0
        override fun flush(rate: Int, channels: Int, encoding: Int) { enc = encoding }
        override fun handleBuffer(b: java.nio.ByteBuffer) {
            if (enc != C.ENCODING_PCM_16BIT) return
            val d = b.duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN); var sum = 0.0; var n = 0; var i = d.position()
            while (i + 1 < d.limit()) { val v = d.getShort(i) / 32768.0; sum += v * v; n++; i += 16 }
            if (n > 0) level = minOf(1.0, Math.sqrt(sum / n) * 3.2).toFloat()
        }
    }
    private fun factory(c: Context) = object : androidx.media3.exoplayer.DefaultRenderersFactory(c) {
        override fun buildAudioSink(c: Context, float: Boolean, params: Boolean): androidx.media3.exoplayer.audio.AudioSink =
            androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(c).setEnableFloatOutput(float).setEnableAudioTrackPlaybackParams(params).setAudioProcessors(arrayOf(androidx.media3.exoplayer.audio.TeeAudioProcessor(Medidor()))).build()
    }
    // Pausada e esquecida: desliga sozinha, para nada ficar rodando à toa.
    private val idle = Runnable { stop() }

    fun play(c: Context, l: List<Peca>, at: Int, hidden: Boolean) {
        stop()
        val app = c.applicationContext
        list = l; secret = hidden; error = null
        player = ExoPlayer.Builder(app, factory(app)).build().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            setHandleAudioBecomingNoisy(true); setWakeMode(C.WAKE_MODE_LOCAL)
            setMediaItems(l.map { MediaItem.fromUri(it.uri) }, at.coerceIn(l.indices), 0)
            repeatMode = app.getSharedPreferences("orbita", 0).getInt("repetir", Player.REPEAT_MODE_OFF)
            addListener(object : Player.Listener {
                override fun onMediaItemTransition(i: MediaItem?, why: Int) { error = null; about(app); tell() }
                override fun onIsPlayingChanged(on: Boolean) { main.removeCallbacks(idle); if (!on) main.postDelayed(idle, 600_000); tell() }
                override fun onPlaybackStateChanged(s: Int) = tell()
                override fun onPlayWhenReadyChanged(on: Boolean, why: Int) = tell()
                override fun onShuffleModeEnabledChanged(on: Boolean) = tell()
                override fun onRepeatModeChanged(m: Int) = tell()
                override fun onPlayerError(e: PlaybackException) { android.util.Log.w("Orbita", "música não tocou", e); error = "Não deu para tocar este arquivo"; tell() }
            })
            prepare(); play()
        }
        about(app)
        if (!hidden) runCatching { app.startForegroundService(Intent(app, Musica::class.java)) }
        tell()
    }

    private fun about(c: Context) {
        val f = now ?: return
        current = f; title = f.name.substringBeforeLast('.'); artist = ""; art = null; level = 0f
        reader.execute {
            val i = Data.about(c, f)
            main.post { if (now === f) { i.title?.let { title = it }; artist = listOfNotNull(i.artist, i.album).joinToString(" · "); art = i.art; tell()
                if (i.art == null) { val hidden = secret; covers.execute { if (now(f)) runCatching { Capas.find(c, f, i, hidden, 900) }.getOrNull()?.let { b -> main.post { if (now === f) { art = b; tell() } } } } } } }
        }
    }

    @Volatile private var current: Peca? = null
    /** Quem passou várias músicas depressa não espera a capa de cada uma. */
    private fun now(f: Peca) = current === f
    fun toggle() { val p = player ?: return; if (p.playbackState == Player.STATE_IDLE) p.prepare(); if (p.playbackState == Player.STATE_ENDED) p.seekTo(0, 0); if (p.isPlaying) p.pause() else p.play() }
    fun next() { player?.let { if (it.hasNextMediaItem()) { it.seekToNextMediaItem(); it.prepare(); it.play() } } }
    fun previous() { player?.let { if (it.currentPosition > 4000 || !it.hasPreviousMediaItem()) it.seekTo(0) else it.seekToPreviousMediaItem(); it.prepare(); it.play() } }
    fun stop() { main.removeCallbacks(idle); val p = player ?: return; player = null; p.release(); list = emptyList(); art = null; current = null; tell() }
    private fun tell() { watchers.toList().forEach { it() } }
}

/** Mantém a música com a tela apagada e mostra os botões no aviso do Android. Só existe enquanto há música. */
class Musica : Service() {
    private var session: MediaSession? = null
    private val watch = { show() }
    private var shown = ""

    override fun onBind(i: Intent?) = null
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("musica", "Música tocando", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        session = MediaSession(this, "Orbita").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { if (Som.player?.isPlaying == false) Som.toggle() }
                override fun onPause() { Som.player?.pause() }
                override fun onSkipToNext() = Som.next()
                override fun onSkipToPrevious() = Som.previous()
                override fun onSeekTo(p: Long) { Som.player?.seekTo(p); show(true) }
                override fun onStop() = Som.stop()
            })
            isActive = true
        }
        Som.watchers += watch
    }
    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        when (i?.action) { "tocar" -> Som.toggle(); "proximo" -> Som.next(); "anterior" -> Som.previous(); "parar" -> Som.stop() }
        show(true); return START_NOT_STICKY
    }
    override fun onTaskRemoved(i: Intent?) { if (Som.player?.isPlaying != true) Som.stop() }
    override fun onDestroy() { Som.watchers -= watch; session?.release(); session = null; super.onDestroy() }

    private fun button(what: String, name: String, icon: Int) = Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, icon), name,
        PendingIntent.getService(this, what.hashCode(), Intent(this, Musica::class.java).setAction(what), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build()

    private fun show(force: Boolean = false) {
        val p = Som.player; val s = session
        if (p == null || s == null || Som.secret) {
            // Quem foi chamado como serviço de primeiro plano precisa aparecer antes de sair, senão o Android fecha o app.
            if (shown.isEmpty()) front(Notification.Builder(this, "musica").setSmallIcon(android.R.drawable.ic_media_play).setContentTitle("Órbita").build())
            stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return
        }
        val key = "${Som.title}|${Som.artist}|${p.isPlaying}|${Som.art != null}|${p.currentMediaItemIndex}|${p.playbackState}"
        if (!force && key == shown) return
        shown = key
        s.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, Som.title).putString(MediaMetadata.METADATA_KEY_ARTIST, Som.artist)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, p.duration.coerceAtLeast(0)).apply { Som.art?.let { putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) } }.build())
        s.setPlaybackState(PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or
            PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_STOP)
            .setState(if (p.isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, p.currentPosition, 1f).build())
        front(Notification.Builder(this, "musica").setSmallIcon(android.R.drawable.ic_media_play).setContentTitle(Som.title).setContentText(Som.artist).setLargeIcon(Som.art)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), PendingIntent.FLAG_IMMUTABLE))
            .setVisibility(Notification.VISIBILITY_PUBLIC).setOngoing(p.isPlaying)
            .addAction(button("anterior", "Anterior", android.R.drawable.ic_media_previous))
            .addAction(if (p.isPlaying) button("tocar", "Pausar", android.R.drawable.ic_media_pause) else button("tocar", "Tocar", android.R.drawable.ic_media_play))
            .addAction(button("proximo", "Próxima", android.R.drawable.ic_media_next))
            .addAction(button("parar", "Fechar", android.R.drawable.ic_menu_close_clear_cancel))
            .setStyle(Notification.MediaStyle().setMediaSession(s.sessionToken).setShowActionsInCompactView(0, 1, 2)).build())
    }
    private fun front(n: Notification) = runCatching { if (Build.VERSION.SDK_INT >= 29) startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) else startForeground(7, n) }
        .onFailure { android.util.Log.w("Orbita", "aviso da música", it) }
}

/** Barra de andamento, igual na música e no vídeo. */
private class Andamento(a: Activity, tint: Int = GOLD, val seek: (Long) -> Unit) : LinearLayout(a) {
    private val from = a.label("0:00", 12f, SOFT); private val to = a.label("0:00", 12f, SOFT)
    var held = false; private set
    val bar = SeekBar(a).apply {
        val gold = android.content.res.ColorStateList.valueOf(tint); progressTintList = gold; thumbTintList = gold
        progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0xFF777777.toInt())
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, v: Int, user: Boolean) { if (user) { from.text = clock(v.toLong()); if (!held) seek(v.toLong()) } }
            override fun onStartTrackingTouch(s: SeekBar) { held = true }
            override fun onStopTrackingTouch(s: SeekBar) { held = false; seek(s.progress.toLong()) }
        })
    }
    init { gravity = Gravity.CENTER_VERTICAL; addView(from); addView(bar, LayoutParams(0, WRAP_CONTENT, 1f)); addView(to) }
    fun set(at: Long, all: Long) {
        if (held) return
        val d = all.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
        if (bar.max != d) { bar.max = d; bar.keyProgressIncrement = maxOf(1, minOf(10_000, d / 20)) }
        bar.progress = at.toInt(); from.text = clock(at); to.text = if (all > 0) clock(all) else "--:--"
    }
}

/** A tela da música: nome, capa (ou as fitas, sem capa), andamento e botões. */
@OptIn(UnstableApi::class)
class TelaMusica(private val a: Activity, private val back: () -> Unit) : FrameLayout(a) {
    private val art = Palco(a).apply { level = { Som.level } }
    private val mark = a.label("TOCANDO AGORA", 12f, ROSA).apply { letterSpacing = .12f }
    private val name = a.label("", 28f).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END; setTypeface(typeface, android.graphics.Typeface.BOLD) }
    private val who = a.label("", 16f, SOFT).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
    private val time = Andamento(a, ROSA) { Som.player?.seekTo(it) }
    private val play = Botao(a, Botao.Forma.PAUSAR, "Tocar ou pausar") { Som.toggle() }
    private val mix = Botao(a, Botao.Forma.MISTURAR, "Misturar") { Som.player?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled } }
    private val again = Botao(a, Botao.Forma.REPETIR, "Repetir") { Som.player?.let {
        it.repeatMode = when (it.repeatMode) { Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ONE; Player.REPEAT_MODE_ONE -> Player.REPEAT_MODE_ALL; else -> Player.REPEAT_MODE_OFF }
        a.getSharedPreferences("orbita", 0).edit().putInt("repetir", it.repeatMode).apply() } }
    /** Diz com palavras o que o botão de repetir está fazendo. */
    private val how = a.label("", 14f, SOFT).apply { gravity = Gravity.CENTER; setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(4)); setOnClickListener { again.performClick() } }
    private val watch = { show() }
    private val beat = object : Runnable { override fun run() { tick(); postDelayed(this, 500) } }
    private var wide: Boolean? = null

    init {
        setBackgroundColor(FUNDO); play.isFocusedByDefault = true; mix.acesa = ROSA; again.acesa = ROSA; play.tinta = FUNDO
        fun box(line: Int) = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(ROSA); if (line != 0) setStroke(a.dp(3), line) }
        play.background = android.graphics.drawable.StateListDrawable().apply { addState(intArrayOf(android.R.attr.state_focused), box(-1)); addState(intArrayOf(), box(0)) }
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); post { build() } }

    /** Em pé: nome, capa e botões. Deitado ou na TV: capa de um lado, o resto do outro. */
    private fun build() {
        val side = width > height
        if (wide == side) return
        wide = side
        for (v in listOf(art, mark, name, who, time, play, mix, again, how)) (v.parent as? android.view.ViewGroup)?.removeView(v)
        removeAllViews()
        val keys = LinearLayout(a).apply {
            gravity = Gravity.CENTER
            fun put(v: View, s: Int) = addView(v, LinearLayout.LayoutParams(a.dp(s), a.dp(s)).apply { marginStart = a.dp(2); marginEnd = a.dp(2) })
            put(mix, 46); put(Botao(a, Botao.Forma.ANTERIOR, "Anterior") { Som.previous() }, 54); put(play, 64); put(Botao(a, Botao.Forma.PROXIMO, "Próxima") { Som.next() }, 54); put(again, 46)
        }
        fun col(v: LinearLayout.() -> Unit) = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; v() }
        fun LinearLayout.line(v: View, up: Int = 0, down: Int = 0) = addView(v, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = a.dp(up); bottomMargin = a.dp(down) })
        val names = col { line(mark); line(name, 6); line(who, 4) }
        val controls = col { line(time, 8, 10); line(keys); line(how) }
        // Celular deitado tem pouca altura: tudo um pouco mais junto.
        val low = side && height < a.dp(420); name.textSize = if (low) 22f else 28f
        val gap = a.dp(if (width > a.dp(500)) 40 else 22)
        addView(if (side) LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(a.dp(46), a.dp(if (low) 6 else 20), a.dp(20), a.dp(if (low) 6 else 12)); addView(art, LinearLayout.LayoutParams(0, MATCH_PARENT, 1.1f))
            addView(col { line(names); line(controls, if (low) 0 else 14) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = a.dp(16) })
        } else col {
            // As fitas vão de uma beirada à outra; o resto tem margem.
            setPadding(0, a.dp(64), 0, a.dp(18)); names.setPadding(gap, 0, gap, 0); controls.setPadding(gap - a.dp(8), 0, gap - a.dp(8), 0)
            line(names); addView(art, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = a.dp(12) }); line(controls)
        }, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(Botao(a, Botao.Forma.VOLTAR, "Voltar", back), LayoutParams(a.dp(48), a.dp(48), Gravity.TOP or Gravity.START).apply { setMargins(a.dp(6), a.dp(6), 0, 0) })
        play.requestFocus(); show()
    }

    private fun show() {
        val p = Som.player ?: return back()
        name.text = Som.title; who.text = Som.error ?: Som.artist; who.visibility = if (who.text.isEmpty()) GONE else VISIBLE; who.setTextColor(if (Som.error != null) 0xFFE57373.toInt() else SOFT)
        play.forma = if (p.playWhenReady && p.playbackState != Player.STATE_ENDED && Som.error == null) Botao.Forma.PAUSAR else Botao.Forma.TOCAR
        mix.ligado = p.shuffleModeEnabled; again.ligado = p.repeatMode != Player.REPEAT_MODE_OFF; again.forma = if (p.repeatMode == Player.REPEAT_MODE_ONE) Botao.Forma.REPETIR1 else Botao.Forma.REPETIR
        val folder = Som.list.mapNotNull { it.file?.parent }.distinct().size == 1
        how.text = when (p.repeatMode) { Player.REPEAT_MODE_ONE -> "Repetindo só esta música"; Player.REPEAT_MODE_ALL -> "Repetindo a " + (if (folder) "pasta" else "lista") + " toda (${Som.list.size})"; else -> "Sem repetir" }
        how.setTextColor(if (p.repeatMode == Player.REPEAT_MODE_OFF) SOFT else ROSA); again.contentDescription = "Repetir. Agora: ${how.text}"
        art.art = Som.art; art.moving = p.isPlaying
        tick()
    }
    private fun tick() { Som.player?.let { time.set(it.currentPosition, it.duration) } }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); Som.watchers += watch; post(beat) }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); Som.watchers -= watch; removeCallbacks(beat) }
    private companion object { const val FUNDO = 0xFF141112.toInt() }
}

/** O player de vídeo: tela cheia, botões que somem sozinhos, toque duplo para avançar ou voltar 10 segundos. */
@OptIn(UnstableApi::class)
class TelaVideo(private val a: Activity, private val list: List<Peca>, private var at: Int, private val secret: Boolean, private val back: () -> Unit, private val share: ((Peca) -> Unit)?) : FrameLayout(a) {
    private val screen = SurfaceView(a)
    private val name = a.label("", 15f).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }
    private val note = a.label("", 16f).apply { gravity = Gravity.CENTER; visibility = GONE; setPadding(a.dp(32), 0, a.dp(32), a.dp(130)) }
    private val time = Andamento(a) { player.seekTo(it); awake() }
    private val play = Botao(a, Botao.Forma.PAUSAR, "Tocar ou pausar") { toggle() }
    private val top = LinearLayout(a); private val bottom = LinearLayout(a)
    private var ratio = 0f; private var fill = false; private var turned = false
    private val hide = Runnable { if (player.isPlaying && !time.held) bars(false) }
    private val beat = object : Runnable { override fun run() { time.set(player.currentPosition, player.duration); postDelayed(this, 400) } }
    private val now get() = list[at]
    private val player: ExoPlayer = ExoPlayer.Builder(a.applicationContext).build().apply {
        setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        setHandleAudioBecomingNoisy(true)
    }

    init {
        Som.player?.pause()
        setBackgroundColor(-0x1000000); keepScreenOn = true
        addView(screen, LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER)); addView(note, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        fun LinearLayout.put(v: View, s: Int = 46) = addView(v, LinearLayout.LayoutParams(a.dp(s), a.dp(s)).apply { marginStart = a.dp(3); marginEnd = a.dp(3) })
        fun shade(up: Boolean) = android.graphics.drawable.GradientDrawable(if (up) android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM else android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xCC000000.toInt(), 0))
        top.apply {
            gravity = Gravity.CENTER_VERTICAL; background = shade(true); setPadding(a.dp(6), a.dp(6), a.dp(6), a.dp(24))
            put(Botao(a, Botao.Forma.VOLTAR, "Voltar", back)); addView(name, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            put(Botao(a, Botao.Forma.AJUSTAR, "Preencher a tela") { fill = !fill; fit(); awake() })
            if (!a.isTv()) put(Botao(a, Botao.Forma.GIRAR, "Girar") { turned = true; turn(resources.configuration.orientation != android.content.res.Configuration.ORIENTATION_LANDSCAPE); awake() })
            if (share != null) put(Botao(a, Botao.Forma.COMPARTILHAR, "Compartilhar") { player.pause(); share.invoke(now) })
        }
        bottom.apply {
            orientation = LinearLayout.VERTICAL; background = shade(false); setPadding(a.dp(16), a.dp(28), a.dp(16), a.dp(12))
            addView(time, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(LinearLayout(a).apply {
                gravity = Gravity.CENTER
                if (list.size > 1) put(Botao(a, Botao.Forma.ANTERIOR, "Anterior") { step(-1) })
                put(Botao(a, Botao.Forma.MENOS10, "Voltar 10 segundos") { jump(-10_000) }, 52); put(play, 60); put(Botao(a, Botao.Forma.MAIS10, "Avançar 10 segundos") { jump(10_000) }, 52)
                if (list.size > 1) put(Botao(a, Botao.Forma.PROXIMO, "Próximo") { step(1) })
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        addView(top, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP)); addView(bottom, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        player.setVideoSurfaceView(screen)
        player.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(s: VideoSize) { if (s.width > 0 && s.height > 0) { ratio = s.width * s.pixelWidthHeightRatio / s.height; fit(); if (!turned) turn(ratio > 1) } }
            override fun onIsPlayingChanged(on: Boolean) { shape(); if (on) awake() else bars(true) }
            override fun onPlayWhenReadyChanged(on: Boolean, why: Int) = shape()
            override fun onPlaybackStateChanged(s: Int) { shape(); if (s == Player.STATE_ENDED) { if (!secret) Paradas.put(a, now, 0); if (at < list.size - 1) step(1) else bars(true) } }
            override fun onPlayerError(e: PlaybackException) { android.util.Log.w("Orbita", "vídeo não abriu", e); say("Não deu para abrir este vídeo.") }
            override fun onTracksChanged(t: Tracks) {
                val video = t.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
                if (video.isNotEmpty() && video.none { it.isSupported }) say("Este aparelho não sabe mostrar a imagem deste vídeo.")
            }
        })
        load(); post(beat); play.requestFocus()
    }

    private fun say(t: String) { note.text = t + if (share != null) "\nToque em Compartilhar, no alto da tela, e em \"Abrir em outro app\"." else ""; note.visibility = VISIBLE; bars(true) }
    private fun shape() { play.forma = if (player.playWhenReady && player.playbackState != Player.STATE_ENDED) Botao.Forma.PAUSAR else Botao.Forma.TOCAR }
    private fun load() {
        note.visibility = GONE; name.text = now.name; ratio = 0f
        player.setMediaItem(MediaItem.fromUri(now.uri), if (secret) 0 else Paradas.get(a, now)); player.prepare(); player.play()
    }
    /** Guarda onde parou, menos no comecinho e no fim. */
    private fun keep() { if (secret) return; val d = player.duration; val p = player.currentPosition; if (d > 0) Paradas.put(a, now, if (p > 10_000 && p < d - 10_000) p else 0) }
    private fun step(by: Int) { if (at + by in list.indices) { if (player.playbackState != Player.STATE_ENDED) keep(); at += by; load(); awake() } }
    private fun jump(by: Long) { player.seekTo((player.currentPosition + by).coerceIn(0, maxOf(0, player.duration))); awake() }
    private fun toggle() { if (player.playbackState == Player.STATE_ENDED) player.seekTo(0); if (player.playbackState == Player.STATE_IDLE) player.prepare(); if (player.playWhenReady && player.playbackState != Player.STATE_ENDED) player.pause() else player.play(); awake() }
    private fun turn(wide: Boolean) { if (!a.isTv()) a.requestedOrientation = if (wide) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT }

    private fun fit() {
        if (ratio <= 0 || width == 0) return
        val tall = width / ratio < height
        // Preencher corta as beiradas; ajustar mostra o quadro inteiro.
        val byWidth = tall != fill
        val w = if (byWidth) width else (height * ratio).toInt(); val h = if (byWidth) (width / ratio).toInt() else height
        screen.layoutParams = LayoutParams(w, h, Gravity.CENTER)
    }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); post { fit() } }

    private fun bars(on: Boolean) { val v = if (on) VISIBLE else GONE; if (top.visibility == v) return; top.visibility = v; bottom.visibility = v; if (on) play.requestFocus() }
    private fun awake() { bars(true); removeCallbacks(hide); postDelayed(hide, 3500) }

    private val touch = android.view.GestureDetector(a, object : android.view.GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { if (top.visibility == VISIBLE) bars(false) else awake(); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean { if (e.x < width / 3f) jump(-10_000) else if (e.x > width * 2 / 3f) jump(10_000) else toggle(); return true }
    })
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent) = touch.onTouchEvent(e) || true

    /** Controle remoto com os botões escondidos: esquerda e direita andam 10 segundos; OK pausa. */
    fun key(code: Int): Boolean {
        when (code) {
            android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { toggle(); return true }
            android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { jump(10_000); return true }
            android.view.KeyEvent.KEYCODE_MEDIA_REWIND -> { jump(-10_000); return true }
        }
        if (top.visibility == VISIBLE) { awake(); return false }
        when (code) {
            android.view.KeyEvent.KEYCODE_DPAD_LEFT -> jump(-10_000)
            android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> jump(10_000)
            android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_ENTER -> toggle()
            android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN -> awake()
            else -> return false
        }
        return true
    }
    fun pause() { keep(); player.pause() }
    fun close() { keep(); removeCallbacks(beat); removeCallbacks(hide); player.release(); if (!a.isTv()) a.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
}
