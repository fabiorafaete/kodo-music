package com.youtubelite.app.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.youtubelite.app.R
import com.youtubelite.app.data.ItemKind
import com.youtubelite.app.data.TrackItem
import com.youtubelite.app.databinding.ItemTrackBinding

class TrackAdapter(
    private val onItemClick: (Int, TrackItem) -> Unit,
    private val onItemLongClick: (TrackItem) -> Unit,
    private val onToggleSelect: (TrackItem) -> Unit,
    private val onDownloadClick: (TrackItem) -> Unit,
    private val onAddPlaylistClick: (TrackItem) -> Unit
) : ListAdapter<TrackItem, TrackAdapter.TrackVH>(DIFF) {

    var selectionMode: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                notifyItemRangeChanged(0, itemCount, REFRESH)
            }
        }

    var selectedUrls: Set<String> = emptySet()
        set(value) {
            if (field == value) return
            val old = field
            field = value
            currentList.forEachIndexed { i, t ->
                if ((t.url in old) != (t.url in value)) notifyItemChanged(i, REFRESH)
            }
        }

    /** Música tocando agora: ganha destaque na cor e na fala do leitor de tela. */
    var playingUrl: String = ""
        set(value) {
            if (field == value) return
            val old = field
            field = value
            currentList.forEachIndexed { i, t -> if (t.url == old || t.url == value) notifyItemChanged(i, REFRESH) }
        }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TrackVH {
        val binding = ItemTrackBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return TrackVH(binding)
    }

    override fun onBindViewHolder(holder: TrackVH, position: Int) {
        holder.bind(getItem(position))
    }

    inner class TrackVH(private val b: ItemTrackBinding) : RecyclerView.ViewHolder(b.root) {
        private var isPlaying = false

        init {
            // O estado só é lido quando a pessoa chega na linha. Publicá-lo na própria View geraria um
            // aviso, e o leitor de tela falaria a cada troca de faixa.
            ViewCompat.setAccessibilityDelegate(b.llTrackBody, object : AccessibilityDelegateCompat() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    if (isPlaying && !selectionMode) info.stateDescription = host.context.getString(R.string.now_playing_state)
                }
            })
        }

        fun bind(item: TrackItem) {
            val ctx = b.root.context
            val playing = item.isPlayable && item.url == playingUrl
            b.tvTrackTitle.text = item.title
            b.tvTrackTitle.setTextColor(
                ContextCompat.getColor(ctx, if (playing) R.color.accent_cyan else R.color.text_primary)
            )
            if (b.ivThumb.tag != item.thumbnail) {
                b.ivThumb.tag = item.thumbnail
                b.ivThumb.load(item.thumbnail.ifBlank { null }) { crossfade(true) }
            }
            val kind = ctx.getString(
                when (item.kind) {
                    ItemKind.MUSIC -> R.string.kind_music
                    ItemKind.PLAYLIST -> R.string.kind_playlist
                    ItemKind.ALBUM -> R.string.kind_album
                    ItemKind.ARTIST -> R.string.kind_artist
                }
            )
            b.tvTrackKind.text = kind
            b.tvTrackKind.setCompoundDrawablesRelative(
                ContextCompat.getDrawable(ctx, if (item.isPlaylist) R.drawable.ic_playlist else R.drawable.ic_music_note)
                    ?.mutate()?.apply {
                        val size = (14 * ctx.resources.displayMetrics.density).toInt()
                        setBounds(0, 0, size, size)
                        setTint(ContextCompat.getColor(ctx, R.color.accent_cyan))
                    }, null, null, null
            )
            val meta = buildList {
                if (item.channel.isNotBlank()) add(item.channel)
                if (item.duration.isNotBlank()) add(item.duration)
            }.joinToString(" • ")
            b.tvTrackMeta.text = meta
            b.tvTrackMeta.visibility = if (meta.isBlank()) View.GONE else View.VISIBLE

            val canSelect = selectionMode && item.isPlayable
            b.cbSelectTrack.visibility = if (canSelect) View.VISIBLE else View.GONE
            b.cbSelectTrack.setOnCheckedChangeListener(null)
            b.cbSelectTrack.isChecked = selectedUrls.contains(item.url)
            b.cbSelectTrack.contentDescription = "Selecionar ${item.title}"
            b.cbSelectTrack.setOnCheckedChangeListener { _, _ -> onToggleSelect(item) }

            b.llTrackBody.contentDescription = listOf(item.title, kind, meta).filter { it.isNotBlank() }.joinToString(", ")
            b.llTrackBody.setOnClickListener {
                if (canSelect) onToggleSelect(item) else clicked(item)
            }
            isPlaying = playing
            // Marcar é escolha da pessoa: aqui o aviso falado é desejado.
            ViewCompat.setStateDescription(
                b.llTrackBody,
                if (!canSelect) null
                else ctx.getString(if (item.url in selectedUrls) R.string.selected_state else R.string.not_selected_state)
            )
            ViewCompat.replaceAccessibilityAction(
                b.llTrackBody,
                AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK,
                ctx.getString(
                    when {
                        canSelect -> R.string.action_select
                        item.isPlaylist -> R.string.action_open
                        else -> R.string.action_play
                    }
                ),
                null
            )
            b.llTrackBody.setOnLongClickListener {
                if (!item.isPlaylist) {
                    onItemLongClick(item)
                    true
                } else {
                    false
                }
            }

            b.btnDownloadItem.visibility = if (selectionMode || (item.url.isBlank() && !item.isPlaylist)) View.GONE else View.VISIBLE
            b.btnDownloadItem.contentDescription = if (item.isPlaylist) {
                ctx.getString(R.string.download_playlist_btn) + ": ${item.title}"
            } else {
                ctx.getString(R.string.download_track_btn) + ": ${item.title}"
            }
            b.btnDownloadItem.setOnClickListener { onDownloadClick(item) }

            b.btnAddPlaylist.visibility =
                if (selectionMode || item.isPlaylist || !item.hasVideoId) View.GONE else View.VISIBLE
            b.btnAddPlaylist.contentDescription =
                ctx.getString(R.string.add_to_playlist) + ": ${item.title}"
            b.btnAddPlaylist.setOnClickListener { onAddPlaylistClick(item) }
        }
    }

    private fun TrackVH.clicked(item: TrackItem) {
        val pos = bindingAdapterPosition
        if (pos != RecyclerView.NO_POSITION) onItemClick(pos, item)
    }

    companion object {
        /** Atualiza a linha no lugar; sem isto ela seria recriada e o leitor de tela perderia o foco. */
        private val REFRESH = Any()

        private val DIFF = object : DiffUtil.ItemCallback<TrackItem>() {
            override fun areItemsTheSame(oldItem: TrackItem, newItem: TrackItem): Boolean =
                oldItem.url == newItem.url && oldItem.title == newItem.title

            override fun areContentsTheSame(oldItem: TrackItem, newItem: TrackItem): Boolean =
                oldItem == newItem
        }
    }
}
