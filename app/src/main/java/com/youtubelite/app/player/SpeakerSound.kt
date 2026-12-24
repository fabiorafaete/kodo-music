package com.youtubelite.app.player

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.DynamicsProcessing
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * Prepares the sound for Bluetooth speakers, TVs and cables: a little more bass and treble, room so that
 * loud songs do not clip, and a limiter shared by both channels, which keeps the stereo image. On the
 * speaker of the phone and on wired headphones the song plays untouched.
 */
class SpeakerSound(context: Context, private val enabled: () -> Boolean) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private var session = 0
    private var effect: DynamicsProcessing? = null

    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = refresh()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = refresh()
    }

    init {
        audio.registerAudioDeviceCallback(devices, Handler(Looper.getMainLooper()))
    }

    fun attach(audioSession: Int) {
        if (audioSession == session) return
        drop()
        session = audioSession
        refresh()
    }

    /** The output or the setting changed. */
    fun refresh() {
        if (session <= 0) return
        if (!enabled() || SpeakerProfile.EXTERNAL_OUTPUTS.none { it in outputs() }) {
            drop()
        } else if (effect == null) {
            // Some devices do not have this effect: there the song plays untouched.
            effect = runCatching { create(session) }.getOrNull()
        }
    }

    fun release() {
        audio.unregisterAudioDeviceCallback(devices)
        drop()
    }

    private fun drop() {
        runCatching { effect?.release() }
        effect = null
    }

    private fun outputs(): Set<Int> {
        val found = if (Build.VERSION.SDK_INT >= 33) audio.getAudioDevicesForAttributes(MUSIC)
        else audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        return found.mapTo(HashSet()) { it.type }
    }

    private fun create(session: Int): DynamicsProcessing {
        val bands = SpeakerProfile.BANDS
        val eq = DynamicsProcessing.Eq(true, true, bands.size)
        bands.forEachIndexed { i, band -> eq.setBand(i, DynamicsProcessing.EqBand(true, band.upToHz, band.gainDb)) }
        val config = DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, CHANNELS,
            true, bands.size, false, 0, false, 0, true
        )
            .setInputGainAllChannelsTo(SpeakerProfile.HEADROOM_DB)
            .setPreEqAllChannelsTo(eq)
            .setLimiterAllChannelsTo(
                DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, SpeakerProfile.LIMIT_DB, 0f)
            )
            .build()
        return DynamicsProcessing(0, session, config).apply { setEnabled(true) }
    }

    private companion object {
        const val CHANNELS = 2
        val MUSIC: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
    }
}

/** The numbers of the adjustment, apart so that they can be tested. */
object SpeakerProfile {
    data class Band(val upToHz: Float, val gainDb: Float)

    /** Small boxes lose the ends of the spectrum and boom around 300 Hz. */
    val BANDS = listOf(
        Band(120f, 2f), Band(250f, 1f), Band(500f, -1f), Band(2_500f, 0f),
        Band(6_000f, 0.5f), Band(10_000f, 1f), Band(20_000f, 1.5f)
    )

    /** Taken from the input so that no band goes above the original peak. */
    const val HEADROOM_DB = -2f
    const val LIMIT_DB = -1f

    val EXTERNAL_OUTPUTS = setOf(
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_BROADCAST,
        AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC,
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL,
        AudioDeviceInfo.TYPE_AUX_LINE, AudioDeviceInfo.TYPE_DOCK
    )
}
