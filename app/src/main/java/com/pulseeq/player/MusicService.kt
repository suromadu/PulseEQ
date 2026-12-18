package com.pulseeq.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.Virtualizer
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media.app.NotificationCompat.MediaStyle
import java.util.concurrent.Executors
import kotlin.random.Random

class MusicService : Service(),
    MediaPlayer.OnPreparedListener,
    MediaPlayer.OnCompletionListener,
    MediaPlayer.OnErrorListener {

    interface PlaybackListener {
        fun onPlaybackStateChanged(song: Song?, isPlaying: Boolean, albumArt: Bitmap?)
        fun onEffectsReady(bandFreqsHz: IntArray, minMb: Short, maxMb: Short, effectsActive: Boolean)
        fun onEqStateChanged(state: EqState)
        fun onProgressUpdate(positionMs: Int, durationMs: Int)
    }

    companion object {
        const val CHANNEL_ID = "pulseeq_playback_channel"
        const val NOTIFICATION_ID = 1001
        const val ACTION_PLAY_PAUSE = "com.pulseeq.player.ACTION_PLAY_PAUSE"
        const val ACTION_NEXT = "com.pulseeq.player.ACTION_NEXT"
        const val ACTION_PREV = "com.pulseeq.player.ACTION_PREV"
        const val ACTION_STOP = "com.pulseeq.player.ACTION_STOP"

        const val REPEAT_OFF = 0
        const val REPEAT_ALL = 1
        const val REPEAT_ONE = 2
    }

    inner class LocalBinder : Binder() {
        fun getService(): MusicService = this@MusicService
    }

    private val binder = LocalBinder()
    private val listeners = mutableSetOf<PlaybackListener>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val artExecutor = Executors.newSingleThreadExecutor()

    private var mediaPlayer: MediaPlayer? = null
    private var mediaSession: MediaSessionCompat? = null
    private lateinit var audioManager: AudioManager
    private var audioFocusRequest: AudioFocusRequest? = null
    private var hasAudioFocus = false
    private var isPrepared = false

    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var virtualizer: Virtualizer? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var attachedSessionId: Int = -1

    private var bandMinMb: Short = -1500
    private var bandMaxMb: Short = 1500
    private var bandFreqsHz: IntArray = intArrayOf(60, 230, 910, 3600, 14000)

    var eqState: EqState = EqState()
        private set

    private var playlist: List<Song> = emptyList()
    private var currentIndex: Int = -1
    var currentSong: Song? = null
        private set
    private var currentAlbumArt: Bitmap? = null
    private var isForegroundStarted = false

    private val progressRunnable = object : Runnable {
        override fun run() {
            val mp = mediaPlayer
            if (mp != null && isPrepared) {
                try {
                    val pos = mp.currentPosition
                    val dur = mp.duration.coerceAtLeast(0)
                    listeners.forEach { it.onProgressUpdate(pos, dur) }
                } catch (_: IllegalStateException) {
                }
            }
            mainHandler.postDelayed(this, 500L)
        }
    }

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> pausePlayback()
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> pausePlayback()
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                try {
                    mediaPlayer?.setVolume(0.25f, 0.25f)
                } catch (_: Exception) {
                }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                try {
                    mediaPlayer?.setVolume(1.0f, 1.0f)
                } catch (_: Exception) {
                }
            }
        }
    }

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                pausePlayback()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        eqState = EqPreferences.load(this)
        createNotificationChannel()
        initMediaSession()
        ContextCompat.registerReceiver(
            this,
            noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        mainHandler.post(progressRunnable)
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY_PAUSE -> togglePlayPause()
            ACTION_NEXT -> nextSong()
            ACTION_PREV -> previousSong()
            ACTION_STOP -> stopServiceCompletely()
        }
        return START_NOT_STICKY
    }

    fun addListener(listener: PlaybackListener) {
        listeners.add(listener)
        listener.onPlaybackStateChanged(currentSong, isPlaying(), currentAlbumArt)
        listener.onEffectsReady(bandFreqsHz, bandMinMb, bandMaxMb, equalizer != null)
        listener.onEqStateChanged(eqState)
        val mp = mediaPlayer
        if (mp != null && isPrepared) {
            try {
                listener.onProgressUpdate(mp.currentPosition, mp.duration.coerceAtLeast(0))
            } catch (_: Exception) {
            }
        }
    }

    fun removeListener(listener: PlaybackListener) {
        listeners.remove(listener)
    }

    fun isPlaying(): Boolean {
        return try {
            isPrepared && (mediaPlayer?.isPlaying == true)
        } catch (_: IllegalStateException) {
            false
        }
    }

    fun setQueueAndPlay(songs: List<Song>, index: Int) {
        if (songs.isEmpty() || index !in songs.indices) return
        playlist = songs.toList()
        currentIndex = index
        playCurrentSong()
    }

    fun updatePlaylistReference(songs: List<Song>) {
        if (playlist.isEmpty()) {
            playlist = songs.toList()
            return
        }
        val activeId = currentSong?.id ?: return
        val newIdx = songs.indexOfFirst { it.id == activeId }
        if (newIdx >= 0) {
            playlist = songs.toList()
            currentIndex = newIdx
        }
    }

    private fun ensureMediaPlayer(): MediaPlayer {
        val existing = mediaPlayer
        if (existing != null) return existing

        return MediaPlayer().apply {
            setWakeMode(applicationContext, PowerManager.PARTIAL_WAKE_LOCK)
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            setOnPreparedListener(this@MusicService)
            setOnCompletionListener(this@MusicService)
            setOnErrorListener(this@MusicService)
            mediaPlayer = this
        }
    }

    private fun playCurrentSong() {
        val song = playlist.getOrNull(currentIndex) ?: return
        currentSong = song
        currentAlbumArt = null
        isPrepared = false

        loadAlbumArtAsync(song)

        if (!requestAudioFocus()) return

        try {
            val mp = ensureMediaPlayer()
            mp.reset()
            mp.setDataSource(this, song.uri)
            mp.prepareAsync()
            notifyStateChanged()
        } catch (_: Exception) {
            isPrepared = false
            notifyStateChanged()
        }
    }

    private fun loadAlbumArtAsync(song: Song) {
        val targetId = song.id
        artExecutor.execute {
            val retriever = MediaMetadataRetriever()
            var bmp: Bitmap? = null
            try {
                retriever.setDataSource(this, song.uri)
                val bytes = retriever.embeddedPicture
                if (bytes != null) {
                    bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }
            } catch (_: Throwable) {
                bmp = null
            } finally {
                try {
                    retriever.release()
                } catch (_: Throwable) {
                }
            }
            mainHandler.post {
                if (currentSong?.id == targetId) {
                    currentAlbumArt = bmp
                    updateMediaSessionMetadata()
                    notifyStateChanged()
                    if (isForegroundStarted) {
                        updateNotification()
                    }
                }
            }
        }
    }

    override fun onPrepared(mp: MediaPlayer) {
        isPrepared = true
        attachAudioEffects(mp.audioSessionId)
        mp.start()
        updateMediaSessionMetadata()
        updateMediaSessionState(PlaybackStateCompat.STATE_PLAYING)
        showForegroundNotification()
        notifyStateChanged()
    }

    override fun onCompletion(mp: MediaPlayer) {
        if (playlist.isEmpty()) return
        when (eqState.repeatMode) {
            REPEAT_ONE -> {
                try {
                    mp.seekTo(0)
                    mp.start()
                    notifyStateChanged()
                } catch (_: Exception) {
                    playCurrentSong()
                }
            }
            REPEAT_ALL -> nextSong(autoAdvance = true)
            else -> {
                if (eqState.shuffle || currentIndex < playlist.lastIndex) {
                    nextSong(autoAdvance = true)
                } else {
                    isPrepared = true
                    updateMediaSessionState(PlaybackStateCompat.STATE_PAUSED)
                    updateNotification()
                    notifyStateChanged()
                }
            }
        }
    }

    override fun onError(mp: MediaPlayer, what: Int, extra: Int): Boolean {
        isPrepared = false
        notifyStateChanged()
        return true
    }

    fun togglePlayPause() {
        val mp = mediaPlayer
        if (currentSong == null) {
            if (playlist.isNotEmpty()) {
                currentIndex = 0
                playCurrentSong()
            }
            return
        }
        if (mp != null && isPrepared) {
            try {
                if (mp.isPlaying) {
                    pausePlayback()
                } else {
                    if (requestAudioFocus()) {
                        mp.start()
                        updateMediaSessionState(PlaybackStateCompat.STATE_PLAYING)
                        showForegroundNotification()
                        notifyStateChanged()
                    }
                }
            } catch (_: IllegalStateException) {
                playCurrentSong()
            }
        } else {
            playCurrentSong()
        }
    }

    fun pausePlayback() {
        val mp = mediaPlayer ?: return
        if (!isPrepared) return
        try {
            if (mp.isPlaying) {
                mp.pause()
                updateMediaSessionState(PlaybackStateCompat.STATE_PAUSED)
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
                isForegroundStarted = false
                updateNotification()
                notifyStateChanged()
            }
        } catch (_: IllegalStateException) {
        }
    }

    fun nextSong(autoAdvance: Boolean = false) {
        if (playlist.isEmpty()) return
        currentIndex = if (eqState.shuffle && playlist.size > 1) {
            var next = Random.nextInt(playlist.size)
            while (next == currentIndex) {
                next = Random.nextInt(playlist.size)
            }
            next
        } else {
            if (currentIndex < playlist.lastIndex) currentIndex + 1
            else if (eqState.repeatMode == REPEAT_ALL || !autoAdvance) 0
            else return
        }
        playCurrentSong()
    }

    fun previousSong() {
        if (playlist.isEmpty()) return
        val mp = mediaPlayer
        if (mp != null && isPrepared) {
            try {
                if (mp.currentPosition > 3500) {
                    mp.seekTo(0)
                    return
                }
            } catch (_: IllegalStateException) {
            }
        }
        currentIndex = if (currentIndex > 0) currentIndex - 1 else playlist.lastIndex
        playCurrentSong()
    }

    fun seekTo(positionMs: Int) {
        val mp = mediaPlayer ?: return
        if (!isPrepared) return
        try {
            mp.seekTo(positionMs.coerceIn(0, mp.duration.coerceAtLeast(0)))
            updateMediaSessionState(
                if (mp.isPlaying) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED
            )
        } catch (_: IllegalStateException) {
        }
    }

    fun toggleShuffle() {
        eqState = eqState.copy(shuffle = !eqState.shuffle)
        EqPreferences.save(this, eqState)
        listeners.forEach { it.onEqStateChanged(eqState) }
    }

    fun cycleRepeatMode() {
        val nextMode = (eqState.repeatMode + 1) % 3
        eqState = eqState.copy(repeatMode = nextMode)
        EqPreferences.save(this, eqState)
        listeners.forEach { it.onEqStateChanged(eqState) }
    }

    private fun attachAudioEffects(sessionId: Int) {
        if (sessionId == 0 || sessionId == AudioManager.ERROR) return
        if (attachedSessionId == sessionId && equalizer != null) {
            applyEqStateToEffects()
            return
        }

        releaseAudioEffects()
        attachedSessionId = sessionId

        try {
            val eq = Equalizer(0, sessionId)
            val numBands = eq.numberOfBands.toInt().coerceAtLeast(1)
            val range = eq.bandLevelRange
            if (range.size >= 2) {
                bandMinMb = range[0]
                bandMaxMb = range[1]
            }
            bandFreqsHz = IntArray(numBands) { i ->
                (eq.getCenterFreq(i.toShort()) / 1000).coerceAtLeast(1)
            }
            if (eqState.bandLevelsPercent.size != numBands) {
                val resized = IntArray(numBands) { i ->
                    eqState.bandLevelsPercent.getOrElse(i) { 50 }
                }
                eqState = eqState.copy(bandLevelsPercent = resized)
            }
            equalizer = eq
        } catch (_: Throwable) {
            equalizer = null
        }

        try {
            bassBoost = BassBoost(0, sessionId)
        } catch (_: Throwable) {
            bassBoost = null
        }

        try {
            virtualizer = Virtualizer(0, sessionId)
        } catch (_: Throwable) {
            virtualizer = null
        }

        try {
            loudnessEnhancer = LoudnessEnhancer(sessionId)
        } catch (_: Throwable) {
            loudnessEnhancer = null
        }

        applyEqStateToEffects()
        listeners.forEach {
            it.onEffectsReady(bandFreqsHz, bandMinMb, bandMaxMb, equalizer != null)
            it.onEqStateChanged(eqState)
        }
    }

    fun setEqEnabled(enabled: Boolean) {
        eqState = eqState.copy(enabled = enabled)
        EqPreferences.save(this, eqState)
        applyEqStateToEffects()
        listeners.forEach { it.onEqStateChanged(eqState) }
    }

    fun setBandPercent(bandIndex: Int, percent: Int) {
        val current = eqState.bandLevelsPercent.copyOf()
        if (bandIndex !in current.indices) return
        current[bandIndex] = percent.coerceIn(0, 100)
        eqState = eqState.copy(presetName = "Kustom", bandLevelsPercent = current)
        EqPreferences.save(this, eqState)
        applyEqStateToEffects()
        listeners.forEach { it.onEqStateChanged(eqState) }
    }

    fun applyPreset(name: String, values: IntArray) {
        val targetSize = bandFreqsHz.size
        val mapped = IntArray(targetSize) { i ->
            values.getOrElse(i) { 50 }.coerceIn(0, 100)
        }
        eqState = eqState.copy(presetName = name, bandLevelsPercent = mapped)
        EqPreferences.save(this, eqState)
        applyEqStateToEffects()
        listeners.forEach { it.onEqStateChanged(eqState) }
    }

    fun setBassBoost(percent: Int) {
        eqState = eqState.copy(bassBoost = percent.coerceIn(0, 100))
        EqPreferences.save(this, eqState)
        applyEqStateToEffects()
        listeners.forEach { it.onEqStateChanged(eqState) }
    }

    fun setVirtualizer(percent: Int) {
        eqState = eqState.copy(virtualizer = percent.coerceIn(0, 100))
        EqPreferences.save(this, eqState)
        applyEqStateToEffects()
        listeners.forEach { it.onEqStateChanged(eqState) }
    }

    fun setLoudness(percent: Int) {
        eqState = eqState.copy(loudness = percent.coerceIn(0, 100))
        EqPreferences.save(this, eqState)
        applyEqStateToEffects()
        listeners.forEach { it.onEqStateChanged(eqState) }
    }

    fun resetEq() {
        val targetSize = bandFreqsHz.size
        eqState = eqState.copy(
            enabled = true,
            presetName = "Flat",
            bandLevelsPercent = IntArray(targetSize) { 50 },
            bassBoost = 0,
            virtualizer = 0,
            loudness = 0
        )
        EqPreferences.save(this, eqState)
        applyEqStateToEffects()
        listeners.forEach { it.onEqStateChanged(eqState) }
    }

    private fun applyEqStateToEffects() {
        val enabled = eqState.enabled

        try {
            equalizer?.let { eq ->
                eq.enabled = enabled
                val count = eq.numberOfBands.toInt()
                val span = (bandMaxMb - bandMinMb).toFloat()
                for (i in 0 until count) {
                    val pct = eqState.bandLevelsPercent.getOrElse(i) { 50 }.coerceIn(0, 100)
                    val levelMb = (bandMinMb + (span * pct / 100f)).toInt()
                        .coerceIn(bandMinMb.toInt(), bandMaxMb.toInt()).toShort()
                    eq.setBandLevel(i.toShort(), levelMb)
                }
            }
        } catch (_: Throwable) {
        }

        try {
            bassBoost?.let { bb ->
                bb.enabled = enabled && eqState.bassBoost > 0
                if (bb.strengthSupported) {
                    bb.setStrength((eqState.bassBoost * 10).coerceIn(0, 1000).toShort())
                }
            }
        } catch (_: Throwable) {
        }

        try {
            virtualizer?.let { vz ->
                vz.enabled = enabled && eqState.virtualizer > 0
                if (vz.strengthSupported) {
                    vz.setStrength((eqState.virtualizer * 10).coerceIn(0, 1000).toShort())
                }
            }
        } catch (_: Throwable) {
        }

        try {
            loudnessEnhancer?.let { le ->
                le.enabled = enabled && eqState.loudness > 0
                le.setTargetGain((eqState.loudness * 10).coerceIn(0, 1000))
            }
        } catch (_: Throwable) {
        }
    }

    private fun releaseAudioEffects() {
        try { equalizer?.release() } catch (_: Throwable) {}
        try { bassBoost?.release() } catch (_: Throwable) {}
        try { virtualizer?.release() } catch (_: Throwable) {}
        try { loudnessEnhancer?.release() } catch (_: Throwable) {}
        equalizer = null
        bassBoost = null
        virtualizer = null
        loudnessEnhancer = null
        attachedSessionId = -1
    }

    private fun requestAudioFocus(): Boolean {
        val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = audioFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setOnAudioFocusChangeListener(focusChangeListener)
                .build().also { audioFocusRequest = it }
            audioManager.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                focusChangeListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN
            )
        }
        hasAudioFocus = (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        return hasAudioFocus
    }

    private fun abandonAudioFocus() {
        if (!hasAudioFocus) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(focusChangeListener)
        }
        hasAudioFocus = false
    }

    private fun initMediaSession() {
        mediaSession = MediaSessionCompat(this, "PulseEQSession").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() = togglePlayPause()
                override fun onPause() = pausePlayback()
                override fun onSkipToNext() = nextSong()
                override fun onSkipToPrevious() = previousSong()
                override fun onSeekTo(pos: Long) = seekTo(pos.toInt())
                override fun onStop() = stopServiceCompletely()
            })
            isActive = true
        }
    }

    private fun updateMediaSessionMetadata() {
        val song = currentSong ?: return
        val metadata = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, song.title)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, song.artist)
            .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, song.album)
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, song.durationMs)
            .apply {
                if (currentAlbumArt != null) {
                    putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, currentAlbumArt)
                }
            }
            .build()
        mediaSession?.setMetadata(metadata)
    }

    private fun updateMediaSessionState(state: Int) {
        val pos = try {
            if (isPrepared) mediaPlayer?.currentPosition?.toLong() ?: 0L else 0L
        } catch (_: Exception) {
            0L
        }
        val actions = PlaybackStateCompat.ACTION_PLAY or
            PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_PLAY_PAUSE or
            PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
            PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
            PlaybackStateCompat.ACTION_SEEK_TO or
            PlaybackStateCompat.ACTION_STOP

        mediaSession?.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(actions)
                .setState(state, pos, 1.0f)
                .build()
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_desc)
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun serviceActionPendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, MusicService::class.java).apply { this.action = action }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getService(this, requestCode, intent, flags)
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val playing = isPlaying()
        val playPauseIcon = if (playing) R.drawable.ic_pause else R.drawable.ic_play
        val playPauseTitle = getString(if (playing) R.string.pause else R.string.play)

        val style = MediaStyle()
            .setMediaSession(mediaSession?.sessionToken)
            .setShowActionsInCompactView(0, 1, 2)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_music_note)
            .setContentTitle(currentSong?.title ?: getString(R.string.app_name))
            .setContentText(currentSong?.artist ?: getString(R.string.unknown_artist))
            .setLargeIcon(currentAlbumArt)
            .setContentIntent(contentPi)
            .setOngoing(playing)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(R.drawable.ic_prev, getString(R.string.prev), serviceActionPendingIntent(ACTION_PREV, 1))
            .addAction(playPauseIcon, playPauseTitle, serviceActionPendingIntent(ACTION_PLAY_PAUSE, 2))
            .addAction(R.drawable.ic_next, getString(R.string.next), serviceActionPendingIntent(ACTION_NEXT, 3))
            .addAction(R.drawable.ic_close, getString(R.string.close), serviceActionPendingIntent(ACTION_STOP, 4))
            .setStyle(style)
            .build()
    }

    private fun showForegroundNotification() {
        val notification = buildNotification()
        if (!isForegroundStarted) {
            ContextCompat.startForegroundService(this, Intent(this, MusicService::class.java))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            isForegroundStarted = true
        } else {
            updateNotification()
        }
    }

    private fun updateNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun notifyStateChanged() {
        val playing = isPlaying()
        listeners.forEach { it.onPlaybackStateChanged(currentSong, playing, currentAlbumArt) }
    }

    private fun stopServiceCompletely() {
        try {
            mediaPlayer?.stop()
        } catch (_: Exception) {
        }
        isPrepared = false
        abandonAudioFocus()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        isForegroundStarted = false
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(NOTIFICATION_ID)
        notifyStateChanged()
        stopSelf()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(progressRunnable)
        try {
            unregisterReceiver(noisyReceiver)
        } catch (_: Exception) {
        }
        releaseAudioEffects()
        try {
            mediaPlayer?.release()
        } catch (_: Exception) {
        }
        mediaPlayer = null
        mediaSession?.release()
        mediaSession = null
        abandonAudioFocus()
        artExecutor.shutdownNow()
        super.onDestroy()
    }
}
