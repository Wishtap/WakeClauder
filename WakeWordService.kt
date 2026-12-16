package dev.wakeclaude

import ai.picovoice.porcupine.PorcupineException
import ai.picovoice.porcupine.PorcupineManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log

/**
 * Foreground service that runs Porcupine and opens Claude when the wake word is heard.
 *
 * Mic etiquette: after a detection we stop listening so Claude gets the mic, then
 * stay paused for as long as any other app is recording (e.g. a Claude voice call
 * that keeps going after you switch apps). We only resume when the mic is free.
 */
class WakeWordService : Service() {

    enum class State { STOPPED, LISTENING, COOLDOWN, MIC_BUSY, ERROR }

    companion object {
        private const val TAG = "WakeClaude"
        private const val CHANNEL_ID = "wake_listener"
        private const val NOTIF_ID = 1
        private const val ACTION_STOP = "dev.wakeclaude.STOP"

        @Volatile var state: State = State.STOPPED
            private set

        /** UI hook; called on the main thread. */
        var stateListener: ((State) -> Unit)? = null

        fun start(context: Context) {
            context.startForegroundService(Intent(context, WakeWordService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, WakeWordService::class.java))
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private lateinit var audioManager: AudioManager

    private var porcupine: PorcupineManager? = null
    private var engineRunning = false
    private var inCooldown = false
    private var callbackRegistered = false

    private val endCooldown = Runnable {
        inCooldown = false
        evaluateMic(audioManager.activeRecordingConfigurations.size)
    }

    /** Fires whenever any app starts/stops recording. Configs from other apps are anonymised but still counted. */
    private val recordingCallback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
            evaluateMic(configs.size)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        audioManager = getSystemService(AudioManager::class.java)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (!enterForeground(getString(R.string.status_starting))) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (porcupine == null && !buildEngine()) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (!callbackRegistered) {
            audioManager.registerAudioRecordingCallback(recordingCallback, main)
            callbackRegistered = true
        }
        // Don't start if something (a call, Claude voice) is already recording.
        evaluateMic(audioManager.activeRecordingConfigurations.size)
        // Not sticky: Android 14+ won't let a restarted service reopen the mic from the background anyway.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        runCatching { audioManager.unregisterAudioRecordingCallback(recordingCallback) }
        stopEngine()
        runCatching { porcupine?.delete() }
        porcupine = null
        if (state != State.ERROR) setState(State.STOPPED)
        super.onDestroy()
    }

    // ---------------------------------------------------------------- engine

    private fun buildEngine(): Boolean {
        val key = prefs.accessKey
        if (key.isBlank()) {
            fail(getString(R.string.err_no_key))
            return false
        }
        return try {
            val builder = PorcupineManager.Builder()
                .setAccessKey(key)
                .setSensitivity(prefs.sensitivity)
                .setErrorCallback { e -> main.post { onRuntimeError(e) } }

            val builtIn = prefs.builtInKeywordOrNull()
            if (builtIn != null) builder.setKeyword(builtIn)
            else builder.setKeywordPath(prefs.customKeywordFile.absolutePath)

            // Callback arrives on Porcupine's audio thread; hop to main.
            porcupine = builder.build(applicationContext) { _ -> main.post { onWakeWord() } }
            prefs.lastError = null
            true
        } catch (e: PorcupineException) {
            Log.e(TAG, "Porcupine init failed", e)
            fail(getString(R.string.err_init, e.message ?: e.javaClass.simpleName))
            false
        }
    }

    private fun startEngine() {
        val engine = porcupine ?: return
        if (engineRunning) return
        try {
            engineRunning = true
            engine.start()
            setState(State.LISTENING)
        } catch (e: PorcupineException) {
            engineRunning = false
            onRuntimeError(e)
        }
    }

    private fun stopEngine() {
        if (!engineRunning) return
        engineRunning = false
        try {
            porcupine?.stop()
        } catch (e: PorcupineException) {
            Log.w(TAG, "stop() failed", e)
        }
    }

    /**
     * Single decision point for "should we be listening right now?".
     * @param activeCount total active recordings on the device, including ours.
     */
    private fun evaluateMic(activeCount: Int) {
        if (inCooldown || porcupine == null) return
        val others = activeCount - (if (engineRunning) 1 else 0)
        when {
            engineRunning && others > 0 -> {
                stopEngine()
                setState(State.MIC_BUSY)
            }
            !engineRunning && others > 0 -> setState(State.MIC_BUSY)
            !engineRunning -> startEngine()
        }
    }

    private fun onWakeWord() {
        Log.i(TAG, "Wake word detected")
        stopEngine()                     // free the mic for Claude
        inCooldown = true
        setState(State.COOLDOWN)
        buzz()
        wakeScreen()

        val opened = AssistantLauncher.launch(this, prefs.launchMode)
        if (opened == null) {
            prefs.lastError = getString(R.string.err_launch)
            updateNotification(getString(R.string.err_launch))
        }
        main.removeCallbacks(endCooldown)
        main.postDelayed(endCooldown, prefs.cooldownSeconds * 1000L)
    }

    /** Mid-session audio errors (mic grabbed, etc.): back off and retry instead of dying. */
    private fun onRuntimeError(e: PorcupineException) {
        Log.w(TAG, "Runtime error, retrying", e)
        stopEngine()
        inCooldown = true
        setState(State.MIC_BUSY)
        main.removeCallbacks(endCooldown)
        main.postDelayed(endCooldown, 5_000L)
    }

    private fun fail(message: String) {
        prefs.lastError = message
        setState(State.ERROR)
    }

    // ----------------------------------------------------------- side effects

    private fun buzz() {
        val vib = getSystemService(Vibrator::class.java) ?: return
        if (vib.hasVibrator()) vib.vibrate(VibrationEffect.createOneShot(60, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    /** Turns the screen on so Claude is visible (it'll sit behind the lock screen if locked). */
    @Suppress("DEPRECATION")
    private fun wakeScreen() {
        val pm = getSystemService(PowerManager::class.java) ?: return
        if (pm.isInteractive) return
        pm.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
            "WakeClaude:wake"
        ).acquire(3_000L)
    }

    private fun setState(s: State) {
        state = s
        val text = when (s) {
            State.LISTENING -> getString(R.string.status_listening, keywordLabel())
            State.COOLDOWN -> getString(R.string.status_cooldown)
            State.MIC_BUSY -> getString(R.string.status_mic_busy)
            State.ERROR -> prefs.lastError ?: getString(R.string.status_error)
            State.STOPPED -> getString(R.string.status_stopped)
        }
        if (s != State.STOPPED && s != State.ERROR) updateNotification(text)
        stateListener?.invoke(s)
    }

    private fun keywordLabel(): String =
        prefs.builtInKeywordOrNull()?.name?.replace('_', ' ')?.lowercase() ?: getString(R.string.custom_keyword)

    // ---------------------------------------------------------- notification

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW
        ).apply { setShowBadge(false) }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, WakeWordService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openApp)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_stop), getString(R.string.stop), stop
                ).build()
            )
            .build()
    }

    private fun enterForeground(text: String): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, buildNotification(text), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, buildNotification(text))
        }
        true
    } catch (e: Exception) {
        // e.g. ForegroundServiceStartNotAllowedException or missing mic permission.
        Log.e(TAG, "Could not enter foreground", e)
        fail(getString(R.string.err_foreground))
        false
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text))
    }
}
