package com.youtubelite.app.voice

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.youtubelite.app.R
import com.youtubelite.app.YoutubeLiteApp
import com.youtubelite.app.player.PlayerConnection
import com.youtubelite.app.ui.MainActivity
import java.nio.ByteBuffer
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Waits for "Kodo" while the person keeps the assistant on, also with the screen off. It is apart from the music
 * service: a failure here does not stop the song. Android only lets it start with the app on the screen, so when the
 * system ends it, it comes back the next time the app opens.
 */
class AssistantService : Service() {
    /** A failure ends the current order, never the app: the music is in the same process. */
    private val failures = CoroutineExceptionHandler { _, e -> Log.w(TAG, "order failed", e) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + failures)
    private val app by lazy { YoutubeLiteApp.from(this) }
    private var parts: Parts? = null
    private var session: Job? = null

    /** Off when it only runs for one order of the button. */
    @Volatile
    private var waitsForName = false

    /** The sound of the order now being said. The thread of the microphone fills it. */
    @Volatile
    private var order: SoundPipe? = null

    /** What only exists while it listens. */
    private class Parts(
        val detector: NameDetector,
        val microphone: Microphone,
        val player: PlayerConnection,
        val voice: AssistantVoice,
        val listener: OrderListener,
        val actions: VoiceActions
    )

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_OFF) {
            turnOff()
            return START_NOT_STICKY
        }
        waitsForName = app.settings.assistant
        if (!mayListen(this) || !showNotification() || !(parts != null || listen())) stopSelf()
        else if (intent?.action == ACTION_ASK) answer(Call.BUTTON)
        return START_NOT_STICKY
    }

    private fun showNotification(): Boolean = try {
        ServiceCompat.startForeground(this, ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        true
    } catch (_: IllegalStateException) { // the app is not on the screen
        false
    } catch (_: SecurityException) { // Android 14+: the same, for the microphone
        false
    }

    @Suppress("MissingPermission") // mayListen() was asked before
    private fun listen(): Boolean {
        val detector = NameDetector.open(assets.open(MODEL)) ?: return false
        val player = PlayerConnection(this) {}
        val finder = MusicFinder(
            scope, LibraryCatalog(app.library), app::loadPage, NativeVoiceLanguage::rank, { app.session.isConnected }
        )
        val microphone = Microphone(this, ::onSound)
        parts = Parts(
            detector, microphone, player, AssistantVoice(this), OrderListener(this),
            VoiceActions(AppMusic(app, player), AppPhone(app, player, ::turnOff), finder, scope)
        )
        microphone.start()
        running.value = true
        return true
    }

    /** In the thread of the microphone, every 80 ms. */
    private fun onSound(sound: ByteBuffer) {
        val current = order
        if (current != null) {
            current.push(sound)
            return
        }
        if (!waitsForName || session?.isActive == true) return
        val parts = parts ?: return
        val call = parts.detector.push(sound) ?: return
        if (call == Call.PERHAPS && !parts.listener.canConfirm) return
        // Made here, and not in the main thread, so that not one step is lost.
        order = if (OrderListener.takesSound) SoundPipe(parts.detector.recent(NAME_SAMPLES)) else null
        scope.launch { answer(call) }
    }

    private fun answer(call: Call) {
        val parts = parts ?: return
        if (session?.isActive == true) return
        Log.i(TAG, "called: $call")
        session = scope.launch {
            try {
                AssistantSession(Surroundings(parts), NativeVoiceLanguage::parse, parts.actions::execute).run(call)
            } finally {
                closeOrder()
                parts.detector.reset()
                if (!app.settings.assistant) stopSelf()
            }
        }
    }

    private fun closeOrder() {
        order?.close()
        order = null
    }

    private inner class Surroundings(private val parts: Parts) : AssistantSurroundings {
        override fun lowerMusic(low: Boolean) = parts.player.lowerVolume(low)

        @Suppress("MissingPermission")
        override suspend fun listen(afterName: Boolean, confirms: ((List<String>) -> Boolean)?): List<String> {
            if (!OrderListener.takesSound) {
                // Before Android 13 the recognizer uses the microphone by itself, and only one app can have it.
                parts.microphone.closeAndWait()
                return try {
                    parts.listener.listen(null, ::earlyEndMs, ::endOfSpeechWaitMs)
                } finally {
                    parts.microphone.start()
                }
            }
            if (!afterName) {
                closeOrder() // the name may have been heard at the same time as the button
                order = SoundPipe(ByteArray(0))
            }
            return try {
                parts.listener.listen(order, ::earlyEndMs, ::endOfSpeechWaitMs, confirms)
            } finally {
                closeOrder()
            }
        }

        private fun earlyEndMs(readings: List<String>): Long? {
            val action = NativeVoiceLanguage.parse(readings).action
            return if (OrderTiming.mayGoOn(readings, action)) null else OrderTiming.settleMs(action)
        }

        private fun endOfSpeechWaitMs(readings: List<String>): Long {
            val action = NativeVoiceLanguage.parse(readings).action
            // The next part is heard by a new recognizer: the sooner it starts, the less is lost.
            return if (OrderTiming.mayGoOn(readings, action)) OrderTiming.REST_MS else OrderTiming.lastReadingMs(action)
        }

        override suspend fun signalReady() = parts.voice.signalReady()
        override suspend fun signalEnd() = parts.voice.signalEnd()
        override suspend fun say(text: String) = parts.voice.say(text)
    }

    /** Asked by voice or in the notification: it stays off until the person turns it on again. */
    private fun turnOff() {
        app.settings.assistant = false
        // By voice there is still a sentence to say.
        val saying = session
        if (saying?.isActive == true) saying.invokeOnCompletion { stopSelf() } else stopSelf()
        running.value = false
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.assistant), NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PENDING_FLAGS
        )
        val off = PendingIntent.getService(
            this, 2, Intent(this, AssistantService::class.java).setAction(ACTION_OFF), PENDING_FLAGS
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(getString(R.string.assistant_listening))
            .setContentText(getString(R.string.assistant_how))
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, getString(R.string.assistant_turn_off), off)
            .build()
    }

    override fun onDestroy() {
        running.value = false
        scope.cancel()
        closeOrder()
        parts?.run {
            microphone.close()
            player.lowerVolume(false)
            player.release()
            voice.close()
            detector.close()
        }
        parts = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "KodoAssistant"
        internal const val MODEL = "kodo.bin"
        private const val CHANNEL = "assistant"
        private const val ID = 7203
        private const val ACTION_OFF = "com.youtubelite.app.ASSISTANT_OFF"
        private const val ACTION_ASK = "com.youtubelite.app.ASSISTANT_ASK"
        private const val PENDING_FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

        /** The name and what came with it: 1.5 seconds, because a doubt is told a little later. */
        private const val NAME_SAMPLES = Microphone.SAMPLE_RATE * 15 / 10

        private val running = MutableStateFlow(false)

        /** Whether it is listening now. */
        val isOn: StateFlow<Boolean> = running.asStateFlow()

        fun mayListen(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

        /**
         * Only with the app on the screen. It is a common start on purpose: if Android refuses the microphone, the
         * service just ends, while a promise to show the notification would close the app.
         */
        fun start(context: Context) = start(context, null)

        /** Listens to one order without the name, also with the assistant off: then it ends after the answer. */
        fun ask(context: Context) = start(context, ACTION_ASK)

        /** The system may have ended it, and only an app on the screen can open the microphone again. */
        fun resume(context: Context) {
            val settings = YoutubeLiteApp.from(context).settings
            if (!settings.assistant) return
            if (mayListen(context)) {
                start(context)
            } else {
                settings.assistant = false
                stop(context)
            }
        }

        private fun start(context: Context, action: String?) {
            try {
                context.startService(Intent(context, AssistantService::class.java).setAction(action))
            } catch (_: IllegalStateException) {
                // The app left the screen in the meantime.
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, AssistantService::class.java))
        }
    }
}
