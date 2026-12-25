package com.youtubelite.app.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi

/**
 * Turns the picture on and off without stopping the sound. Only the current item and the next one are opened as video, and
 * only while the video screen is in front: whoever just listens spends nothing with it.
 */
@OptIn(UnstableApi::class)
class Picture(
    private val player: Player,
    /** Whether this list may have picture: see [VideoRules]. */
    private val allowed: () -> Boolean,
    private val isOnPhone: (String) -> Boolean,
    private val quality: () -> Int
) {
    private val withoutPicture = mutableSetOf<String>()

    /** The video screen is in front of the person. */
    var wanted = false
        set(value) {
            field = value
            refresh()
        }

    fun refresh() {
        val off = !(wanted && allowed())
        val params = player.trackSelectionParameters
        if ((C.TRACK_TYPE_VIDEO in params.disabledTrackTypes) != off) {
            player.trackSelectionParameters = params.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, off).build()
        }
        prepare(player.currentMediaItemIndex)
        if (!off && player.mediaItemCount > 1) prepare(player.nextMediaItemIndex)
        chooseQuality()
    }

    private fun prepare(index: Int) {
        if (index !in 0 until player.mediaItemCount) return
        val item = player.getMediaItemAt(index)
        val has = TrackMediaItems.hasVideo(item.localConfiguration?.uri)
        val should = allowed() && canHave(item) &&
            // Going back to sound only would cut a song. A broadcast would go on downloading its picture.
            (wanted || (has && !TrackMediaItems.isLive(item)))
        if (has != should) swap(index, TrackMediaItems.withVideo(item, should))
    }

    private fun canHave(item: MediaItem): Boolean = item.mediaId !in withoutPicture &&
        item.requestMetadata.mediaUri?.toString()?.let { !isOnPhone(it) } == true

    /** The same song in another form: it goes on from the same moment. */
    private fun swap(index: Int, item: MediaItem) {
        val current = index == player.currentMediaItemIndex
        val position = player.currentPosition
        player.replaceMediaItem(index, item)
        if (!current) return
        if (TrackMediaItems.isLive(item)) player.seekToDefaultPosition(index) else player.seekTo(index, position)
    }

    /** The choice is of the person, and holds for every video; each one has its own list of resolutions. */
    fun chooseQuality() {
        val group = player.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO }?.mediaTrackGroup
        val names = (0 until (group?.length ?: 0)).map { i ->
            group!!.getFormat(i).let { VideoQuality.nameOf(it.id, it.width, it.height) }
        }
        val index = VideoQuality.pick(names, quality())
        val params = player.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO)
        if (group != null && index >= 0) params.setOverrideForType(TrackSelectionOverride(group, index))
        val next = params.build()
        if (next != player.trackSelectionParameters) player.trackSelectionParameters = next
    }

    /** The video did not open: goes on with the sound only. False when it already was sound only. */
    fun giveUp(): Boolean {
        val item = player.currentMediaItem ?: return false
        if (!TrackMediaItems.hasVideo(item.localConfiguration?.uri)) return false
        withoutPicture += item.mediaId
        refresh()
        player.prepare()
        return true
    }
}
