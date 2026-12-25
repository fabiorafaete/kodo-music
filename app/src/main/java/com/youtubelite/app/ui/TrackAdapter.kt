package com.youtubelite.app.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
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
import com.youtubelite.app.databinding.ItemPlaylistCardBinding
import com.youtubelite.app.databinding.ItemTrackBinding
import com.youtubelite.app.library.DownloadLibrary
import com.youtubelite.app.text.InterfaceText

class TrackAdapter(
    private val onItemClick: (Int, TrackItem) -> Unit,
    private val onItemLongClick: (TrackItem) -> Unit,
    private val onToggleSelect: (TrackItem) -> Unit,
    private val onDownloadClick: (TrackItem) -> Unit,
    private val onAddPlaylistClick: (TrackItem) -> Unit,
    private val onRemoveClick: (TrackItem) -> Unit,
    private val onOptionsClick: (TrackItem) -> Unit
) : ListAdapter<TrackItem, RecyclerView.ViewHolder>(DIFF) {

    /** The list on the screen is of songs already on the phone. Set it before the rows. */
    var onPhone: Boolean = false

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

    /** The song playing now: stands out in color and in what the screen reader says. */
    var playingUrl: String = ""
        set(value) {
            if (field == value) return
            val old = field
            field = value
            currentList.forEachIndexed { i, t -> if (t.url == old || t.url == value) notifyItemChanged(i, REFRESH) }
        }

    override fun getItemViewType(position: Int): Int =
        if (getItem(position).isDownloadedList) PLAYLIST_CARD else ROW

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == PLAYLIST_CARD) CardVH(ItemPlaylistCardBinding.inflate(inflater, parent, false))
        else TrackVH(ItemTrackBinding.inflate(inflater, parent, false))
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (holder is CardVH) holder.bind(getItem(position)) else (holder as TrackVH).bind(getItem(position))
    }

    /** A downloaded playlist, side by side with the others. */
    inner class CardVH(private val b: ItemPlaylistCardBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(item: TrackItem) {
            val ctx = b.root.context
            b.tvTrackTitle.text = item.title
            b.tvTrackMeta.text = item.channel
            b.ivThumb.showCover(item.thumbnail)
            b.llTrackBody.contentDescription =
                listOf(item.title, ctx.getString(kindLabel(item)), item.channel).joinToString(", ")
            b.llTrackBody.setOnClickListener { clicked(item) }
            ViewCompat.replaceAccessibilityAction(
                b.llTrackBody, AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK,
                ctx.getString(R.string.action_open), null
            )
            b.btnPlaylistOptions.visibility = if (DownloadLibrary.isPlaylist(item)) View.VISIBLE else View.GONE
            b.btnPlaylistOptions.contentDescription = ctx.getString(R.string.playlist_options) + ": ${item.title}"
            b.btnPlaylistOptions.setOnClickListener { onOptionsClick(item) }
        }
    }

    inner class TrackVH(private val b: ItemTrackBinding) : RecyclerView.ViewHolder(b.root) {
        private var isPlaying = false

        init {
            // The state is only read when the person reaches the row. Setting it on the View itself would send
            // an event, and the screen reader would speak on every track change.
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
            b.ivThumb.showCover(item.thumbnail)
            val kind = ctx.getString(kindLabel(item))
            b.tvTrackKind.text = kind
            b.tvTrackKind.showKindIcon(item)
            val meta = buildList {
                if (item.channel.isNotBlank()) add(item.channel)
                if (item.duration.isNotBlank()) add(item.duration)
            }.joinToString(" • ")
            b.tvTrackMeta.text = meta
            b.tvTrackMeta.visibility = if (meta.isBlank()) View.GONE else View.VISIBLE

            val canSelect = selectionMode && item.canDownload
            b.cbSelectTrack.visibility = if (canSelect) View.VISIBLE else View.GONE
            b.cbSelectTrack.setOnCheckedChangeListener(null)
            b.cbSelectTrack.isChecked = selectedUrls.contains(item.url)
            b.cbSelectTrack.contentDescription = InterfaceText.select(item.title)
            b.cbSelectTrack.setOnCheckedChangeListener { _, _ -> onToggleSelect(item) }

            b.llTrackBody.contentDescription = listOf(item.title, kind, meta).filter { it.isNotBlank() }.joinToString(", ")
            b.llTrackBody.setOnClickListener {
                if (canSelect) onToggleSelect(item) else clicked(item)
            }
            isPlaying = playing
            // Selecting is a choice of the person: here the spoken feedback is wanted.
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
                if (item.canDownload) {
                    onItemLongClick(item)
                    true
                } else {
                    false
                }
            }

            b.btnDownloadItem.visibility = if (canDownload(item)) View.VISIBLE else View.GONE
            b.btnDownloadItem.contentDescription = if (item.isPlaylist) {
                ctx.getString(R.string.download_playlist_btn) + ": ${item.title}"
            } else {
                ctx.getString(R.string.download_track_btn) + ": ${item.title}"
            }
            b.btnDownloadItem.setOnClickListener { onDownloadClick(item) }

            b.btnAddPlaylist.visibility =
                if (selectionMode || onPhone || item.isPlaylist || !item.hasVideoId) View.GONE else View.VISIBLE
            b.btnAddPlaylist.contentDescription =
                ctx.getString(R.string.add_to_playlist) + ": ${item.title}"
            b.btnAddPlaylist.setOnClickListener { onAddPlaylistClick(item) }

            b.btnRemoveItem.visibility = if (onPhone && item.isPlayable) View.VISIBLE else View.GONE
            b.btnRemoveItem.contentDescription = ctx.getString(R.string.remove_from_phone) + ": ${item.title}"
            b.btnRemoveItem.setOnClickListener { onRemoveClick(item) }
        }
    }

    private fun kindLabel(item: TrackItem): Int = when (item.kind) {
        ItemKind.MUSIC -> R.string.kind_music
        ItemKind.VIDEO -> R.string.kind_video
        ItemKind.PLAYLIST -> R.string.kind_playlist
        ItemKind.ALBUM -> R.string.kind_album
        ItemKind.ARTIST -> R.string.kind_artist
        ItemKind.LIVE -> R.string.kind_live
    }

    /** The words say the kind; the icon and the color only make it faster to find by eye. */
    private fun TextView.showKindIcon(item: TrackItem) {
        val color = ContextCompat.getColor(context, if (item.live) R.color.error_coral else R.color.accent_cyan)
        val icon = when {
            item.live -> R.drawable.ic_live
            item.isPlaylist -> R.drawable.ic_playlist
            item.video -> R.drawable.ic_video
            else -> R.drawable.ic_music_note
        }
        setTextColor(color)
        setCompoundDrawablesRelative(
            ContextCompat.getDrawable(context, icon)?.mutate()?.apply {
                val size = (14 * resources.displayMetrics.density).toInt()
                setBounds(0, 0, size, size)
                setTint(color)
            }, null, null, null
        )
    }

    private fun ImageView.showCover(address: String) {
        if (tag == address) return
        tag = address
        load(address.ifBlank { null }) { crossfade(true) }
    }

    private fun canDownload(item: TrackItem) = !selectionMode && !onPhone &&
        (item.isPlaylist || (item.canDownload && !DownloadLibrary.isLocal(item.url)))

    private fun RecyclerView.ViewHolder.clicked(item: TrackItem) {
        val pos = bindingAdapterPosition
        if (pos != RecyclerView.NO_POSITION) onItemClick(pos, item)
    }

    companion object {
        const val ROW = 0
        const val PLAYLIST_CARD = 1

        /** Updates the row in place; otherwise it would be recreated and the screen reader would lose the focus. */
        private val REFRESH = Any()

        private val DIFF = object : DiffUtil.ItemCallback<TrackItem>() {
            override fun areItemsTheSame(oldItem: TrackItem, newItem: TrackItem): Boolean =
                if (oldItem.browseId.isNotBlank()) oldItem.browseId == newItem.browseId // a renamed playlist is the same
                else oldItem.url == newItem.url && oldItem.title == newItem.title

            override fun areContentsTheSame(oldItem: TrackItem, newItem: TrackItem): Boolean =
                oldItem == newItem

            override fun getChangePayload(oldItem: TrackItem, newItem: TrackItem): Any = REFRESH
        }
    }
}
