package com.pulseeq.player

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.pulseeq.player.databinding.ItemSongBinding

class SongAdapter(
    private val onSongClick: (Song, Int) -> Unit
) : RecyclerView.Adapter<SongAdapter.SongViewHolder>() {

    private val items = mutableListOf<Song>()
    private var activeSongId: Long = -1L

    fun submitList(newItems: List<Song>, currentSongId: Long) {
        items.clear()
        items.addAll(newItems)
        activeSongId = currentSongId
        notifyDataSetChanged()
    }

    fun updateActiveSong(currentSongId: Long) {
        if (activeSongId == currentSongId) return
        activeSongId = currentSongId
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SongViewHolder {
        val binding = ItemSongBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return SongViewHolder(binding)
    }

    override fun onBindViewHolder(holder: SongViewHolder, position: Int) {
        holder.bind(items[position], position)
    }

    override fun getItemCount(): Int = items.size

    inner class SongViewHolder(
        private val binding: ItemSongBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(song: Song, position: Int) {
            val ctx = binding.root.context
            val isActive = song.id == activeSongId

            binding.tvSongTitle.text = song.title
            binding.tvSongSubtitle.text = "${song.artist} • ${song.folder}"
            binding.tvSongDuration.text = Song.formatDuration(song.durationMs)

            val titleColor = if (isActive) R.color.accent else R.color.text_primary
            val iconTint = if (isActive) R.color.accent else R.color.text_secondary
            binding.tvSongTitle.setTextColor(ContextCompat.getColor(ctx, titleColor))
            binding.ivTrackIcon.setColorFilter(ContextCompat.getColor(ctx, iconTint))

            binding.root.setOnClickListener {
                onSongClick(song, position)
            }
        }
    }
}
