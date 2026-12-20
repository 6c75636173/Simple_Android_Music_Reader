package com.lucas.musique

import android.content.Intent
import android.content.SharedPreferences
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlin.math.cos
import kotlin.math.sin

/**
 * Service de lecture : arrière-plan, notification, égaliseur, normalisation,
 * fondu enchaîné (2 lecteurs), minuteur d'arrêt, widget, favori, compteur d'écoutes
 * et saut automatique des fichiers illisibles.
 */
class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
    private lateinit var player: ExoPlayer
    private var fader: ExoPlayer? = null // joue la fin du titre sortant pendant le fondu
    private var eq: Equalizer? = null
    private var dp: DynamicsProcessing? = null
    private var faderEq: Equalizer? = null
    private var faderDp: DynamicsProcessing? = null
    private lateinit var audioPrefs: SharedPreferences
    private val handler = Handler(Looper.getMainLooper())

    // --- état du fondu enchaîné ---
    private var xfadeMs = 0L
    private var forceGapless = false
    private var fadePhase = 0 // 0 = aucun, 1 = passage de relais (même son), 2 = fondu vers le titre suivant
    private var fadeLen = 0L
    private var fadeStart = 0L
    private var fadePrepared = false
    private var preparedId: String? = null
    private var giveUpId: String? = null
    private var countedKey: String? = null
    private var errorStreak = 0

    private val favListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> updateFavButton() }

    /** Boucle de surveillance : lente loin de la fin du titre, rapide seulement pendant le fondu. */
    private val tick = object : Runnable {
        override fun run() {
            var next = 1000L
            try {
                next = onTick()
            } catch (_: Exception) {
            }
            if (player.isPlaying || fadePhase != 0) handler.postDelayed(this, next)
        }
    }

    private val sleepStop = Runnable {
        player.pause()
        audioPrefs.edit().putLong("sleepEnd", 0L).apply()
    }

    override fun onCreate() {
        super.onCreate()
        audioPrefs = getSharedPreferences("audio", MODE_PRIVATE)
        xfadeMs = audioPrefs.getInt("xfade", 0) * 1000L
        forceGapless = audioPrefs.getBoolean("gapless", false)
        audioPrefs.edit().putLong("sleepEnd", 0L).apply()

        player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()

        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    handler.removeCallbacks(tick)
                    handler.post(tick)
                } else {
                    saveResume(player)
                }
                updateWidget()
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady) abortFade() // pause : on coupe le fondu
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                saveResume(player)
                countedKey = null
                giveUpId = null
                if (fadePhase != 0) {
                    // la transition déclenchée par le fondu lui-même arrive dans les 800 ms ;
                    // toute autre transition (saut manuel) coupe le fondu
                    if (fadePhase == 1 || SystemClock.uptimeMillis() - fadeStart > 800) abortFade()
                } else {
                    fadePrepared = false
                }
                updateWidget()
                updateFavButton()
            }

            override fun onPlayerError(error: PlaybackException) {
                // Fichier illisible ou corrompu : on prévient et on passe au suivant (5 essais max de suite)
                abortFade()
                errorStreak++
                val title = player.currentMediaItem?.mediaMetadata?.title?.toString() ?: "ce fichier"
                if (errorStreak <= 5 && player.hasNextMediaItem()) {
                    Toast.makeText(
                        applicationContext, "Fichier illisible, titre suivant : $title", Toast.LENGTH_SHORT
                    ).show()
                    player.seekToNextMediaItem()
                    player.prepare()
                    player.play()
                } else {
                    Toast.makeText(
                        applicationContext, "Lecture impossible : $title", Toast.LENGTH_LONG
                    ).show()
                    errorStreak = 0
                }
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                setupEffects(audioSessionId)
            }
        })
        setupEffects(player.audioSessionId)

        session = MediaSession.Builder(this, player)
            .setBitmapLoader(CoverBitmapLoader(this))
            .setCallback(object : MediaSession.Callback {

                override fun onConnect(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo
                ): MediaSession.ConnectionResult {
                    val cmds = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                        .add(SessionCommand(CMD_AUDIO, Bundle.EMPTY))
                        .add(SessionCommand(CMD_SLEEP, Bundle.EMPTY))
                        .add(SessionCommand(CMD_FAV, Bundle.EMPTY))
                        .build()
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(cmds)
                        .build()
                }

                override fun onCustomCommand(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    customCommand: SessionCommand,
                    args: Bundle
                ): ListenableFuture<SessionResult> {
                    when (customCommand.customAction) {
                        CMD_AUDIO -> {
                            val xf = args.getInt("xfade", 0).coerceIn(0, 12)
                            val gl = args.getBoolean("gapless", false)
                            audioPrefs.edit()
                                .putFloat("bass", args.getFloat("bass", 0f))
                                .putFloat("treble", args.getFloat("treble", 0f))
                                .putBoolean("norm", args.getBoolean("norm", false))
                                .putInt("xfade", xf)
                                .putBoolean("gapless", gl)
                                .apply()
                            xfadeMs = xf * 1000L
                            forceGapless = gl
                            if (fadeMs() == 0L && fadePhase == 0) fadePrepared = false
                            applyEffects()
                        }
                        CMD_SLEEP -> {
                            val min = args.getInt("min", 0)
                            handler.removeCallbacks(sleepStop)
                            if (min > 0) {
                                handler.postDelayed(sleepStop, min * 60_000L)
                                audioPrefs.edit()
                                    .putLong("sleepEnd", System.currentTimeMillis() + min * 60_000L)
                                    .apply()
                            } else {
                                audioPrefs.edit().putLong("sleepEnd", 0L).apply()
                            }
                        }
                        CMD_FAV -> {
                            currentPath()?.let { FavStore(this@PlaybackService).toggle(it) }
                            updateFavButton()
                        }
                    }
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }

                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>
                ): ListenableFuture<MutableList<MediaItem>> {
                    val items = mediaItems.map {
                        it.buildUpon()
                            .setUri(it.requestMetadata.mediaUri ?: it.localConfiguration?.uri)
                            .build()
                    }.toMutableList()
                    return Futures.immediateFuture(items)
                }
            })
            .build()

        getSharedPreferences("favs", MODE_PRIVATE).registerOnSharedPreferenceChangeListener(favListener)
        updateFavButton()
    }

    /** Boutons du widget : on reçoit l'action directement ici. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            MusicWidget.ACT_PLAY -> if (player.isPlaying) player.pause() else player.play()
            MusicWidget.ACT_NEXT -> player.seekToNext()
            MusicWidget.ACT_PREV -> player.seekToPrevious()
        }
        return super.onStartCommand(intent, flags, startId)
    }

    private fun currentPath(): String? =
        player.currentMediaItem?.mediaMetadata?.extras?.getString("path")

    // ------------------------------------------------------------------
    // Fondu enchaîné
    //
    // Un 2e lecteur (« fader ») joue la fin du titre qui sort pendant que le
    // lecteur principal démarre le titre suivant.
    //  - Préparation : le fader est chargé ~6 s avant, à la bonne position
    //    (évite l'à-coup sur carte SD).
    //  - Phase 1 « relais » (150 ms) : le même titre est joué par les deux
    //    lecteurs, on passe de l'un à l'autre pour cacher tout décalage.
    //  - Phase 2 « fondu » : le principal passe au titre suivant et monte en
    //    volume (sinus) pendant que le fader descend (cosinus) : puissance constante.
    //  - La durée réelle tient compte de la vitesse de lecture.
    //  - Chaque lecteur a sa PROPRE session audio (et ses propres effets).
    // ------------------------------------------------------------------

    private val handoffMs = 150L

    /** Durée de chevauchement voulue : fondu choisi, sinon 0,3 s si « sans blanc forcé ». */
    private fun fadeMs(): Long = if (xfadeMs > 0L) xfadeMs else if (forceGapless) 300L else 0L

    private fun countPlay() {
        val key = currentPath() ?: return
        if (key != countedKey && player.currentPosition >= 30_000L) {
            countedKey = key
            PlayStore(this).inc(key)
        }
    }

    /** Renvoie le délai (ms) avant la prochaine surveillance. */
    private fun onTick(): Long {
        if (player.currentPosition > 2000L) errorStreak = 0
        countPlay()
        if (fadePhase != 0) {
            stepFade()
            return if (fadePhase == 1) 20L else 40L
        }
        val fm0 = fadeMs()
        if (fm0 <= 0L || !player.isPlaying) return 1000L
        if (player.repeatMode == Player.REPEAT_MODE_ONE || !player.hasNextMediaItem()) {
            fadePrepared = false
            return 1000L
        }
        val dur = player.duration
        if (dur == C.TIME_UNSET || dur <= 0L) return 1000L
        val fm = minOf(fm0, dur / 3) // titre court : fondu proportionnel
        if (fm < 200L) return 1000L
        val id = player.currentMediaItem?.mediaId
        if (id == giveUpId) return 1000L
        val lead = minOf(6000L, dur / 3)
        val remaining = dur - player.currentPosition
        if (remaining <= fm + lead && !fadePrepared) prepareFader(dur - fm - 1000)
        if (remaining <= fm && fadePrepared) {
            if (fader?.playbackState == Player.STATE_READY) {
                startFade(fm)
                return 20L
            } else if (remaining < fm - minOf(1500L, fm / 2)) {
                // le 2e lecteur n'est pas prêt à temps : on laisse la transition normale
                fadePrepared = false
                giveUpId = id
            }
        }
        if (fadePrepared) return 40L
        val speed = player.playbackParameters.speed.coerceAtLeast(0.25f)
        val realLeft = (remaining - fm - lead) / speed
        return (realLeft / 2).toLong().coerceIn(100L, 1000L)
    }

    private fun buildFader(): ExoPlayer {
        val f = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                false // le focus audio reste géré par le lecteur principal
            )
            .build()
        // IMPORTANT : session audio SÉPARÉE. Deux lecteurs sur la même session avec des effets
        // (égaliseur...) se partagent un seul réglage de volume : le titre qui monte suivait alors
        // le volume du titre qui descend, puis revenait à la normale à la fin du fondu.
        setupFaderEffects(f.audioSessionId)
        f.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                // le 2e lecteur a échoué : on abandonne le fondu pour ce titre
                giveUpId = player.currentMediaItem?.mediaId
                abortFade()
            }
        })
        return f
    }

    private fun prepareFader(startMs: Long) {
        val item = player.currentMediaItem ?: return
        val f = fader ?: buildFader().also { fader = it }
        f.setMediaItem(item, startMs.coerceAtLeast(0L))
        f.volume = 0f
        f.playWhenReady = false
        f.prepare()
        preparedId = item.mediaId
        fadePrepared = true
    }

    private fun startFade(len: Long) {
        val f = fader ?: return
        if (preparedId != player.currentMediaItem?.mediaId) {
            fadePrepared = false
            return
        }
        fadePrepared = false
        val speed = player.playbackParameters.speed.coerceAtLeast(0.25f)
        fadeLen = ((len / speed).toLong() - handoffMs).coerceAtLeast(150L)
        f.playbackParameters = player.playbackParameters
        f.seekTo(player.currentPosition + 120)
        f.volume = 0f
        f.play()
        fadePhase = 1
        fadeStart = SystemClock.uptimeMillis()
    }

    private fun stepFade() {
        val el = SystemClock.uptimeMillis() - fadeStart
        val f = fader
        if (f == null) {
            abortFade()
            return
        }
        if (fadePhase == 1) {
            // même signal sur les deux lecteurs : fondu linéaire (somme constante)
            val t = (el.toFloat() / handoffMs).coerceIn(0f, 1f)
            f.volume = t
            player.volume = 1f - t
            if (t >= 1f) {
                fadePhase = 2
                fadeStart = SystemClock.uptimeMillis()
                f.volume = 1f
                player.volume = 0f
                player.seekToNextMediaItem()
            }
            return
        }
        // phase 2 : titres différents : puissance constante
        val t = (el.toFloat() / fadeLen).coerceIn(0f, 1f)
        val a = t * Math.PI / 2
        player.volume = sin(a).toFloat()
        f.volume = cos(a).toFloat()
        if (t >= 1f) endFade()
    }

    private fun endFade() {
        fadePhase = 0
        fadeStart = 0L
        fadePrepared = false
        player.volume = 1f
        fader?.let {
            try {
                it.stop()
                it.clearMediaItems()
            } catch (_: Exception) {
            }
        }
    }

    private fun abortFade() {
        val active = fadePhase != 0 || fadePrepared
        fadePhase = 0
        fadeStart = 0L
        fadePrepared = false
        if (!active) return
        player.volume = 1f
        fader?.let {
            try {
                it.stop()
                it.clearMediaItems()
            } catch (_: Exception) {
            }
        }
    }

    // ------------------------------------------------------------------

    /** Bouton favori (♥) dans la notification et sur l'écran verrouillé. */
    private fun updateFavButton() {
        val s = session ?: return
        val path = currentPath()
        val fav = path != null && FavStore(this).load().contains(path)
        val b = CommandButton.Builder()
            .setDisplayName(if (fav) "Retirer des favoris" else "Ajouter aux favoris")
            .setIconResId(if (fav) R.drawable.ic_favorite else R.drawable.ic_favorite_border)
            .setSessionCommand(SessionCommand(CMD_FAV, Bundle.EMPTY))
            .build()
        s.setCustomLayout(ImmutableList.of(b))
    }

    private fun updateWidget() {
        if (!MusicWidget.hasWidgets(applicationContext)) return
        val md = player.mediaMetadata
        val title = md.title?.toString() ?: "Lecteur"
        val artist = md.artist?.toString() ?: ""
        val playing = player.isPlaying
        val uri = player.currentMediaItem?.localConfiguration?.uri
        getSharedPreferences("widget", MODE_PRIVATE).edit()
            .putString("title", title)
            .putString("artist", artist)
            .putBoolean("playing", playing)
            .apply()
        Thread {
            val bmp = uri?.let { loadCoverCached(applicationContext, it, 200) }
            handler.post { MusicWidget.update(applicationContext, title, artist, playing, bmp) }
        }.start()
    }

    private fun saveResume(p: Player) {
        val id = p.currentMediaItem?.mediaId?.toLongOrNull() ?: return
        getSharedPreferences("resume", MODE_PRIVATE).edit()
            .putLong("lastId", id)
            .putLong("lastPos", p.currentPosition)
            .apply()
    }

    private fun setupEffects(id: Int) {
        try { eq?.release() } catch (_: Exception) {}
        eq = null
        try { dp?.release() } catch (_: Exception) {}
        dp = null
        try {
            eq = Equalizer(0, id).also { it.enabled = true }
        } catch (_: Exception) {
        }
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                dp = buildLeveler(id)
            } catch (_: Exception) {
            }
        }
        applyEffects()
    }

    /** Effets propres au 2e lecteur (sa session audio est distincte de celle du principal). */
    private fun setupFaderEffects(id: Int) {
        try { faderEq?.release() } catch (_: Exception) {}
        faderEq = null
        try { faderDp?.release() } catch (_: Exception) {}
        faderDp = null
        try {
            faderEq = Equalizer(0, id).also { it.enabled = true }
        } catch (_: Exception) {
        }
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                faderDp = buildLeveler(id)
            } catch (_: Exception) {
            }
        }
        applyEffects()
    }

    /** Limiteur + gain : lisse les écarts de volume entre un titre fort et un titre faible. */
    @RequiresApi(28)
    private fun buildLeveler(id: Int): DynamicsProcessing {
        val cfg = DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_TIME_RESOLUTION,
            2, false, 0, false, 0, false, 0, true
        ).build()
        val p = DynamicsProcessing(0, id, cfg)
        p.setLimiterAllChannelsTo(
            DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, -8f, 4f)
        )
        p.enabled = false
        return p
    }

    private fun applyBands(e: Equalizer?, bass: Float, treble: Float) {
        if (e == null) return
        try {
            val n = e.numberOfBands.toInt()
            val range = e.bandLevelRange
            val mn = range[0].toInt()
            val mx = range[1].toInt()
            for (i in 0 until n) {
                val t = if (n > 1) i.toFloat() / (n - 1) else 0f
                val w = bass * (1f - t) + treble * t
                val lvl = (w * (if (w >= 0f) mx else -mn)).toInt().coerceIn(mn, mx)
                e.setBandLevel(i.toShort(), lvl.toShort())
            }
        } catch (_: Exception) {
        }
    }

    private fun applyEffects() {
        val bass = audioPrefs.getFloat("bass", 0f)
        val treble = audioPrefs.getFloat("treble", 0f)
        val norm = audioPrefs.getBoolean("norm", false)
        applyBands(eq, bass, treble)
        applyBands(faderEq, bass, treble)
        try { dp?.enabled = norm } catch (_: Exception) {}
        try { faderDp?.enabled = norm } catch (_: Exception) {}
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        getSharedPreferences("favs", MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(favListener)
        session?.player?.let { saveResume(it) }
        try { eq?.release() } catch (_: Exception) {}
        try { dp?.release() } catch (_: Exception) {}
        try { faderEq?.release() } catch (_: Exception) {}
        try { faderDp?.release() } catch (_: Exception) {}
        try { fader?.release() } catch (_: Exception) {}
        fader = null
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}