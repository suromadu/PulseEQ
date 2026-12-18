package com.pulseeq.player

import android.Manifest
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.chip.Chip
import com.pulseeq.player.databinding.ActivityMainBinding
import java.io.File
import java.util.Locale

class MainActivity : AppCompatActivity(), MusicService.PlaybackListener {

    private lateinit var binding: ActivityMainBinding
    private lateinit var songAdapter: SongAdapter

    private var musicService: MusicService? = null
    private var isBound = false

    private val allSongs = mutableListOf<Song>()
    private val filteredSongs = mutableListOf<Song>()
    private var selectedFolder = "Semua"
    private var searchQuery = ""
    private var userSeekingProgress = false
    private var updatingEqUiProgrammatically = false
    private var activeTab = 0

    private val bandSeekBars = mutableListOf<SeekBar>()
    private val bandValueLabels = mutableListOf<TextView>()
    private var renderedBandCount = -1
    private var currentMinMb: Short = -1500
    private var currentMaxMb: Short = 1500
    private var currentBandFreqs = intArrayOf(60, 230, 910, 3600, 14000)

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as? MusicService.LocalBinder ?: return
            musicService = binder.getService()
            isBound = true
            musicService?.addListener(this@MainActivity)
            if (filteredSongs.isNotEmpty()) {
                musicService?.updatePlaylistReference(filteredSongs)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            musicService = null
            isBound = false
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (hasAudioPermission()) {
            binding.layoutPermission.visibility = View.GONE
            scanLocalAudio()
        } else {
            binding.layoutPermission.visibility = View.VISIBLE
            binding.tvEmptyState.visibility = View.GONE
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupRecyclerView()
        setupTabs()
        setupControls()
        setupEqualizerUi()

        val serviceIntent = Intent(this, MusicService::class.java)
        bindService(serviceIntent, serviceConnection, Context.BIND_AUTO_CREATE)

        if (hasAudioPermission()) {
            scanLocalAudio()
        } else {
            binding.layoutPermission.visibility = View.VISIBLE
            requestRequiredPermissions()
        }
    }

    override fun onDestroy() {
        if (isBound) {
            musicService?.removeListener(this)
            unbindService(serviceConnection)
            isBound = false
        }
        super.onDestroy()
    }

    private fun requiredAudioPermission(): String {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
    }

    private fun hasAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            requiredAudioPermission()
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestRequiredPermissions() {
        val perms = mutableListOf(requiredAudioPermission())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permissionLauncher.launch(perms.toTypedArray())
    }

    private fun setupRecyclerView() {
        songAdapter = SongAdapter { _, position ->
            musicService?.setQueueAndPlay(filteredSongs, position)
            switchTab(1)
        }
        binding.rvSongs.layoutManager = LinearLayoutManager(this)
        binding.rvSongs.adapter = songAdapter
    }

    private fun setupTabs() {
        binding.tabLibrary.setOnClickListener { switchTab(0) }
        binding.tabPlayer.setOnClickListener { switchTab(1) }
        binding.tabEq.setOnClickListener { switchTab(2) }
        binding.miniPlayer.setOnClickListener { switchTab(1) }
        switchTab(0)
    }

    private fun switchTab(index: Int) {
        activeTab = index
        binding.layoutLibrary.visibility = if (index == 0) View.VISIBLE else View.GONE
        binding.layoutNowPlaying.visibility = if (index == 1) View.VISIBLE else View.GONE
        binding.layoutEqualizer.visibility = if (index == 2) View.VISIBLE else View.GONE

        val activeColor = ContextCompat.getColor(this, R.color.accent)
        val idleColor = ContextCompat.getColor(this, R.color.text_muted)

        binding.ivTabLibrary.setColorFilter(if (index == 0) activeColor else idleColor)
        binding.tvTabLibrary.setTextColor(if (index == 0) activeColor else idleColor)

        binding.ivTabPlayer.setColorFilter(if (index == 1) activeColor else idleColor)
        binding.tvTabPlayer.setTextColor(if (index == 1) activeColor else idleColor)

        binding.ivTabEq.setColorFilter(if (index == 2) activeColor else idleColor)
        binding.tvTabEq.setTextColor(if (index == 2) activeColor else idleColor)

        updateMiniPlayerVisibility()
    }

    private fun updateMiniPlayerVisibility() {
        val hasSong = musicService?.currentSong != null
        binding.miniPlayer.visibility = if (hasSong && activeTab != 1) View.VISIBLE else View.GONE
    }

    private fun setupControls() {
        binding.btnGrantPermission.setOnClickListener { requestRequiredPermissions() }

        binding.btnRefresh.setOnClickListener {
            if (hasAudioPermission()) scanLocalAudio() else requestRequiredPermissions()
        }

        binding.etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString()?.trim().orEmpty()
                applyFilters()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        binding.btnPlayPause.setOnClickListener { musicService?.togglePlayPause() }
        binding.btnMiniPlayPause.setOnClickListener { musicService?.togglePlayPause() }
        binding.btnNext.setOnClickListener { musicService?.nextSong() }
        binding.btnMiniNext.setOnClickListener { musicService?.nextSong() }
        binding.btnPrev.setOnClickListener { musicService?.previousSong() }
        binding.btnShuffle.setOnClickListener { musicService?.toggleShuffle() }
        binding.btnRepeat.setOnClickListener { musicService?.cycleRepeatMode() }

        binding.seekBarProgress.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val dur = musicService?.currentSong?.durationMs ?: 0L
                    val previewMs = (dur * progress / 1000L)
                    binding.tvCurrentTime.text = Song.formatDuration(previewMs)
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                userSeekingProgress = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                userSeekingProgress = false
                val dur = musicService?.currentSong?.durationMs ?: 0L
                val targetMs = (dur * (seekBar?.progress ?: 0) / 1000L).toInt()
                musicService?.seekTo(targetMs)
            }
        })
    }

    private fun setupEqualizerUi() {
        binding.chipGroupPresets.removeAllViews()
        EqPreferences.PRESETS.forEach { (presetName, values) ->
            val chip = createStyledChip(presetName).apply {
                setOnClickListener {
                    if (!updatingEqUiProgrammatically) {
                        musicService?.applyPreset(presetName, values)
                    }
                }
            }
            binding.chipGroupPresets.addView(chip)
        }

        buildBandSliders(currentBandFreqs)

        binding.switchEq.setOnCheckedChangeListener { _, isChecked ->
            if (!updatingEqUiProgrammatically) {
                musicService?.setEqEnabled(isChecked)
            }
        }

        binding.btnEqReset.setOnClickListener {
            musicService?.resetEq()
        }

        binding.seekBassBoost.setOnSeekBarChangeListener(simpleSeekListener { p, fromUser ->
            binding.tvBassValue.text = "$p%"
            if (fromUser && !updatingEqUiProgrammatically) musicService?.setBassBoost(p)
        })

        binding.seekVirtualizer.setOnSeekBarChangeListener(simpleSeekListener { p, fromUser ->
            binding.tvVirtValue.text = "$p%"
            if (fromUser && !updatingEqUiProgrammatically) musicService?.setVirtualizer(p)
        })

        binding.seekLoudness.setOnSeekBarChangeListener(simpleSeekListener { p, fromUser ->
            binding.tvLoudnessValue.text = String.format(Locale.US, "%.1f dB", p / 10f)
            if (fromUser && !updatingEqUiProgrammatically) musicService?.setLoudness(p)
        })
    }

    private fun buildBandSliders(freqsHz: IntArray) {
        if (renderedBandCount == freqsHz.size) {
            updateBandLabelsOnly(freqsHz)
            return
        }
        renderedBandCount = freqsHz.size
        bandSeekBars.clear()
        bandValueLabels.clear()
        binding.eqBandsContainer.removeAllViews()

        freqsHz.forEachIndexed { idx, freq ->
            val row = LinearLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (idx > 0) topMargin = dp(10)
                }
                gravity = Gravity.CENTER_VERTICAL
                orientation = LinearLayout.HORIZONTAL
            }

            val freqTv = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(64), LinearLayout.LayoutParams.WRAP_CONTENT)
                text = formatFreq(freq)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                textSize = 13f
                tag = "freq_$idx"
            }

            val sb = SeekBar(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                max = 100
                progress = 50
                progressTintList = ContextCompat.getColorStateList(this@MainActivity, R.color.accent)
                thumbTintList = ContextCompat.getColorStateList(this@MainActivity, R.color.accent)
                progressBackgroundTintList = ContextCompat.getColorStateList(this@MainActivity, R.color.stroke_subtle)
                setOnSeekBarChangeListener(simpleSeekListener { p, fromUser ->
                    bandValueLabels.getOrNull(idx)?.text = formatDbFromPercent(p)
                    if (fromUser && !updatingEqUiProgrammatically) {
                        musicService?.setBandPercent(idx, p)
                    }
                })
            }

            val dbTv = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(62), LinearLayout.LayoutParams.WRAP_CONTENT)
                gravity = Gravity.END
                text = "0.0 dB"
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.accent))
                textSize = 12f
            }

            row.addView(freqTv)
            row.addView(sb)
            row.addView(dbTv)
            binding.eqBandsContainer.addView(row)

            bandSeekBars.add(sb)
            bandValueLabels.add(dbTv)
        }
    }

    private fun updateBandLabelsOnly(freqsHz: IntArray) {
        freqsHz.forEachIndexed { idx, freq ->
            val tv = binding.eqBandsContainer.findViewWithTag<TextView>("freq_$idx")
            tv?.text = formatFreq(freq)
        }
    }

    private fun formatFreq(freqHz: Int): String {
        return if (freqHz >= 1000) {
            val khz = freqHz / 1000f
            if (khz % 1f == 0f) "${khz.toInt()} kHz"
            else String.format(Locale.US, "%.1f kHz", khz)
        } else {
            "$freqHz Hz"
        }
    }

    private fun formatDbFromPercent(percent: Int): String {
        val spanMb = (currentMaxMb - currentMinMb).toFloat()
        val mb = currentMinMb + (spanMb * percent.coerceIn(0, 100) / 100f)
        val db = mb / 100f
        return when {
            db > 0.05f -> String.format(Locale.US, "+%.1f dB", db)
            db < -0.05f -> String.format(Locale.US, "%.1f dB", db)
            else -> "0.0 dB"
        }
    }

    private fun simpleSeekListener(onChanged: (Int, Boolean) -> Unit): SeekBar.OnSeekBarChangeListener {
        return object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                onChanged(progress, fromUser)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        }
    }

    private fun createStyledChip(label: String): Chip {
        return Chip(this).apply {
            text = label
            isCheckable = true
            isCheckedIconVisible = false
            chipBackgroundColor = ContextCompat.getColorStateList(this@MainActivity, R.color.chip_bg_selector)
            setTextColor(ContextCompat.getColorStateList(this@MainActivity, R.color.chip_text_selector))
            chipStrokeWidth = 0f
            ensureAccessibleTouchTarget(dp(38))
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun scanLocalAudio() {
        allSongs.clear()
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = mutableListOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Audio.Media.RELATIVE_PATH)
            } else {
                @Suppress("DEPRECATION")
                add(MediaStore.Audio.Media.DATA)
            }
        }.toTypedArray()

        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= 5000"
        val sortOrder = "${MediaStore.Audio.Media.TITLE} ASC"

        try {
            contentResolver.query(collection, projection, selection, null, sortOrder)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val relPathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
                } else -1
                @Suppress("DEPRECATION")
                val dataCol = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                } else -1

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val title = cursor.getString(titleCol)?.takeIf { it.isNotBlank() } ?: "Tanpa Judul"
                    val rawArtist = cursor.getString(artistCol)
                    val artist = if (rawArtist.isNullOrBlank() || rawArtist == "<unknown>") {
                        getString(R.string.unknown_artist)
                    } else rawArtist
                    val album = cursor.getString(albumCol).orEmpty()
                    val duration = cursor.getLong(durCol)

                    val folder = if (relPathCol >= 0) {
                        val rel = cursor.getString(relPathCol).orEmpty().trim('/')
                        rel.substringAfterLast('/', rel).ifBlank { "Internal" }
                    } else if (dataCol >= 0) {
                        val path = cursor.getString(dataCol).orEmpty()
                        File(path).parentFile?.name ?: "Internal"
                    } else {
                        "Internal"
                    }

                    val uri = ContentUris.withAppendedId(collection, id)
                    allSongs.add(Song(id, title, artist, album, folder, duration, uri))
                }
            }
        } catch (_: SecurityException) {
            binding.layoutPermission.visibility = View.VISIBLE
            return
        }

        buildFolderChips()
        applyFilters()
    }

    private fun buildFolderChips() {
        val folders = linkedSetOf(getString(R.string.all_folders))
        allSongs.map { it.folder }.sorted().forEach { folders.add(it) }
        if (selectedFolder !in folders) selectedFolder = getString(R.string.all_folders)

        binding.chipGroupFolders.removeAllViews()
        folders.forEach { folderName ->
            val chip = createStyledChip(folderName).apply {
                isChecked = folderName == selectedFolder
                setOnClickListener {
                    selectedFolder = folderName
                    applyFilters()
                }
            }
            binding.chipGroupFolders.addView(chip)
        }
    }

    private fun applyFilters() {
        val allLabel = getString(R.string.all_folders)
        val q = searchQuery.lowercase(Locale.getDefault())

        filteredSongs.clear()
        for (song in allSongs) {
            val matchFolder = (selectedFolder == allLabel || song.folder == selectedFolder)
            val matchQuery = q.isEmpty() ||
                song.title.lowercase(Locale.getDefault()).contains(q) ||
                song.artist.lowercase(Locale.getDefault()).contains(q) ||
                song.folder.lowercase(Locale.getDefault()).contains(q)
            if (matchFolder && matchQuery) {
                filteredSongs.add(song)
            }
        }

        val currentSongId = musicService?.currentSong?.id ?: -1L
        songAdapter.submitList(filteredSongs, currentSongId)
        musicService?.updatePlaylistReference(filteredSongs)

        binding.tvHeaderSubtitle.text = "${filteredSongs.size} lagu lokal"
        binding.tvEmptyState.visibility =
            if (filteredSongs.isEmpty() && hasAudioPermission()) View.VISIBLE else View.GONE
    }

    override fun onPlaybackStateChanged(song: Song?, isPlaying: Boolean, albumArt: Bitmap?) {
        val iconRes = if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        binding.btnPlayPause.setImageResource(iconRes)
        binding.btnMiniPlayPause.setImageResource(iconRes)

        if (song != null) {
            binding.tvPlayerTitle.text = song.title
            binding.tvPlayerArtist.text = "${song.artist} • ${song.folder}"
            binding.tvMiniTitle.text = song.title
            binding.tvMiniArtist.text = song.artist
            binding.tvTotalTime.text = Song.formatDuration(song.durationMs)
            songAdapter.updateActiveSong(song.id)
        } else {
            binding.tvPlayerTitle.text = getString(R.string.nothing_playing)
            binding.tvPlayerArtist.text = getString(R.string.unknown_artist)
            binding.tvTotalTime.text = "0:00"
            binding.tvCurrentTime.text = "0:00"
            binding.seekBarProgress.progress = 0
        }

        if (albumArt != null) {
            binding.ivNowPlayingArt.setImageBitmap(albumArt)
            binding.ivNowPlayingArt.visibility = View.VISIBLE
            binding.ivNowPlayingArtPlaceholder.visibility = View.GONE
        } else {
            binding.ivNowPlayingArt.visibility = View.GONE
            binding.ivNowPlayingArtPlaceholder.visibility = View.VISIBLE
        }

        updateMiniPlayerVisibility()
    }

    override fun onEffectsReady(
        bandFreqsHz: IntArray,
        minMb: Short,
        maxMb: Short,
        effectsActive: Boolean
    ) {
        currentBandFreqs = bandFreqsHz
        currentMinMb = minMb
        currentMaxMb = maxMb
        buildBandSliders(bandFreqsHz)
        binding.tvEqStatus.text = if (effectsActive) {
            "Audio engine aktif (${bandFreqsHz.size}-band hardware EQ)"
        } else {
            getString(R.string.eq_waiting)
        }
        musicService?.let { onEqStateChanged(it.eqState) }
    }

    override fun onEqStateChanged(state: EqState) {
        updatingEqUiProgrammatically = true

        if (binding.switchEq.isChecked != state.enabled) {
            binding.switchEq.isChecked = state.enabled
        }
        binding.tvPlayerEqBadge.text = if (state.enabled) "EQ: ${state.presetName}" else "EQ: Nonaktif"

        for (i in 0 until binding.chipGroupPresets.childCount) {
            val chip = binding.chipGroupPresets.getChildAt(i) as? Chip ?: continue
            val shouldCheck = chip.text.toString() == state.presetName
            if (chip.isChecked != shouldCheck) {
                chip.isChecked = shouldCheck
            }
        }

        bandSeekBars.forEachIndexed { idx, sb ->
            val pct = state.bandLevelsPercent.getOrElse(idx) { 50 }
            if (sb.progress != pct) {
                sb.progress = pct
            }
            bandValueLabels.getOrNull(idx)?.text = formatDbFromPercent(pct)
        }

        if (binding.seekBassBoost.progress != state.bassBoost) {
            binding.seekBassBoost.progress = state.bassBoost
        }
        binding.tvBassValue.text = "${state.bassBoost}%"

        if (binding.seekVirtualizer.progress != state.virtualizer) {
            binding.seekVirtualizer.progress = state.virtualizer
        }
        binding.tvVirtValue.text = "${state.virtualizer}%"

        if (binding.seekLoudness.progress != state.loudness) {
            binding.seekLoudness.progress = state.loudness
        }
        binding.tvLoudnessValue.text = String.format(Locale.US, "%.1f dB", state.loudness / 10f)

        val activeColor = ContextCompat.getColor(this, R.color.accent)
        val idleColor = ContextCompat.getColor(this, R.color.text_muted)
        binding.btnShuffle.setColorFilter(if (state.shuffle) activeColor else idleColor)

        when (state.repeatMode) {
            MusicService.REPEAT_ONE -> {
                binding.btnRepeat.setImageResource(R.drawable.ic_repeat_one)
                binding.btnRepeat.setColorFilter(activeColor)
            }
            MusicService.REPEAT_ALL -> {
                binding.btnRepeat.setImageResource(R.drawable.ic_repeat)
                binding.btnRepeat.setColorFilter(activeColor)
            }
            else -> {
                binding.btnRepeat.setImageResource(R.drawable.ic_repeat)
                binding.btnRepeat.setColorFilter(idleColor)
            }
        }

        updatingEqUiProgrammatically = false
    }

    override fun onProgressUpdate(positionMs: Int, durationMs: Int) {
        if (userSeekingProgress || durationMs <= 0) return
        val progress = ((positionMs.toLong() * 1000L) / durationMs.toLong()).toInt().coerceIn(0, 1000)
        binding.seekBarProgress.progress = progress
        binding.tvCurrentTime.text = Song.formatDuration(positionMs.toLong())
        binding.tvTotalTime.text = Song.formatDuration(durationMs.toLong())
    }
}
