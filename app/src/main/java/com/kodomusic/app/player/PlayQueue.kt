package com.kodomusic.app.player

import android.net.Uri
import androidx.media3.common.Player
import com.kodomusic.app.data.ListSource
import com.kodomusic.app.data.QueueSnapshot
import com.kodomusic.app.data.SearchPage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The queue of the player: grows with the list it came from, is saved and comes back in the next launch. */
class PlayQueue(
    private val player: Player,
    private val store: QueueStore,
    private val scope: CoroutineScope,
    private val loadPage: suspend (ListSource, String) -> SearchPage
) {
    var source: ListSource? = null
        private set
    private var nextCursor = ""
    private var extending: Job? = null

    /** The list the songs came from, and where its next page starts. */
    fun setSource(source: ListSource?, cursor: String) {
        this.source = source
        nextCursor = cursor
        extending?.cancel()
        extending = null
        save()
        extendIfNeeded()
    }

    fun onTrackChanged() {
        save()
        extendIfNeeded()
    }

    /** Near the end of the list, fetches the next page of the same source. */
    private fun extendIfNeeded() {
        val from = source ?: return
        val cursor = nextCursor
        if (cursor.isBlank() || extending?.isActive == true) return
        if (player.mediaItemCount - player.currentMediaItemIndex > EXTEND_WHEN_LEFT) return
        if (player.mediaItemCount >= MAX_QUEUE) return
        extending = scope.launch {
            val page = withContext(Dispatchers.IO) { loadPage(from, cursor) }
            if (!page.ok || source != from || nextCursor != cursor) return@launch
            nextCursor = if (page.hasMore) page.nextCursor else ""
            val known = (0 until player.mediaItemCount).mapTo(HashSet()) { player.getMediaItemAt(it).mediaId }
            // A broadcast never ends: in the middle of songs it would stop the queue there.
            val live = TrackMediaItems.isLive(player.currentMediaItem)
            player.addMediaItems(
                page.items.filter { it.isPlayable && it.live == live }.map(TrackMediaItems::toMediaItem)
                    .filter { known.add(it.mediaId) }
            )
            save()
        }
    }

    /** Broadcasts are not kept: the next launch brings back the last songs. */
    fun save() {
        if (TrackMediaItems.isLive(player.currentMediaItem)) return
        val count = player.mediaItemCount
        if (count == 0) return
        store.save(
            QueueSnapshot(
                tracks = (0 until count).map { TrackMediaItems.toTrack(player.getMediaItemAt(it)) },
                index = player.currentMediaItemIndex,
                positionMs = ResumeRules.positionToSave(player.currentPosition, player.duration),
                source = source,
                nextCursor = nextCursor
            )
        )
    }

    /** The person closed the player: nothing is left, now or in the next launch. */
    fun clear() {
        extending?.cancel()
        extending = null
        source = null
        nextCursor = ""
        player.clearMediaItems()
        store.clear()
    }

    /** Only the moment of the current song, which may be in a TV. */
    fun saveMoment(positionMs: Long, durationMs: Long) {
        val item = player.currentMediaItem ?: return
        if (TrackMediaItems.isLive(item)) return
        store.saveMoment(TrackMediaItems.toTrack(item).url, ResumeRules.positionToSave(positionMs, durationMs))
    }

    /** Leaves the last queue ready without playing. Returns the address of the current song. */
    fun restore(): Uri? {
        val saved = store.load() ?: return null
        source = saved.source
        nextCursor = saved.nextCursor
        player.setMediaItems(saved.tracks.map(TrackMediaItems::toMediaItem), saved.index, saved.positionMs)
        return player.currentMediaItem?.localConfiguration?.uri
    }

    private companion object {
        /** More than [ReadyAhead.HOW_MANY]: who skips several at once must not reach the end. */
        const val EXTEND_WHEN_LEFT = 8
        const val MAX_QUEUE = 500
    }
}
