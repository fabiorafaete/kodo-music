package com.youtubelite.app.player

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi

/**
 * Um toque no volume muda o volume; dois toques rápidos na mesma tecla trocam de faixa. Segurar com a
 * tela apagada não serve: nesse estado o Android só entrega o primeiro toque.
 */
class VolumeTapDetector(private val doubleTapMs: Long = 450) {
    enum class Action { VOLUME, SKIP, NONE }

    private var lastDirection = 0
    private var lastTime = Long.MIN_VALUE / 2
    private var skipped = false

    fun onTap(direction: Int, timeMs: Long): Action {
        val again = direction == lastDirection && timeMs - lastTime <= doubleTapMs
        lastDirection = direction
        lastTime = timeMs
        return when {
            !again -> {
                skipped = false
                Action.VOLUME
            }
            skipped -> Action.NONE // sequência longa: troca uma faixa só
            else -> {
                skipped = true
                Action.SKIP
            }
        }
    }
}

class VolumeSkipController(
    context: Context,
    private val onNext: () -> Unit,
    private val onPrevious: () -> Unit
) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val taps = VolumeTapDetector()
    private var volumeBefore = 0

    val volume: Int get() = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
    val maxVolume: Int get() = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)

    /** [direction]: 1 aumenta (próxima), -1 diminui (anterior). */
    fun onTap(direction: Int) {
        when (taps.onTap(direction, SystemClock.elapsedRealtime())) {
            VolumeTapDetector.Action.VOLUME -> {
                volumeBefore = volume
                step(direction)
            }
            VolumeTapDetector.Action.SKIP -> {
                // O primeiro toque já tinha mexido no volume.
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, volumeBefore, 0)
                if (direction > 0) onNext() else onPrevious()
            }
            VolumeTapDetector.Action.NONE -> Unit
        }
    }

    fun step(direction: Int) = audio.adjustStreamVolume(
        AudioManager.STREAM_MUSIC,
        if (direction > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,
        AudioManager.FLAG_SHOW_UI
    )
}

/**
 * Faz a sessão de mídia receber as teclas de volume também com a tela apagada. Só entra em uso quando
 * a pessoa escolhe esse modo: fora dele a sessão continua idêntica para Bluetooth e Alexa.
 */
@OptIn(UnstableApi::class)
class VolumeKeyPlayer(private val real: Player, context: Context) : ForwardingPlayer(real) {
    private val keys = VolumeSkipController(context, onNext = ::skipForward, onPrevious = ::skipBack)
    private val device = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).setMaxVolume(keys.maxVolume).build()

    private fun skipForward() {
        real.seekToNextMediaItem()
        real.play()
    }

    private fun skipBack() {
        real.seekToPreviousMediaItem()
        real.play()
    }

    override fun getAvailableCommands(): Player.Commands = super.getAvailableCommands().buildUpon()
        .addAll(Player.COMMAND_GET_DEVICE_VOLUME, Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS)
        .build()

    override fun isCommandAvailable(command: Int): Boolean = availableCommands.contains(command)
    override fun getDeviceInfo(): DeviceInfo = device
    override fun getDeviceVolume(): Int = keys.volume
    override fun isDeviceMuted(): Boolean = keys.volume == 0
    override fun increaseDeviceVolume(flags: Int) = keys.onTap(1)
    override fun decreaseDeviceVolume(flags: Int) = keys.onTap(-1)
}
