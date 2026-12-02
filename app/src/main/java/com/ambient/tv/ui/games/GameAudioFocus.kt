package com.ambient.tv.ui.games

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import com.ambient.tv.util.runBestEffort

/** All calls are on the game UI owner thread, never the native PCM callback. */
internal enum class GameAudioFocusState { IDLE, WAITING, GRANTED, UNAVAILABLE }
internal enum class GameAudioFocusEvent { GAIN, TRANSIENT_LOSS, LOSS }

internal interface GameAudioFocusTransport {
    fun request(listener: (GameAudioFocusEvent) -> Unit): GameAudioFocusState
    fun abandon()
}

/** One focus request per explicit run intent. Old Android listeners cannot resume a new owner. */
internal class GameAudioFocusOwner(
    private val transport: GameAudioFocusTransport,
    private val changed: (GameAudioFocusState) -> Unit,
) {
    var state = GameAudioFocusState.IDLE
        private set
    private var epoch = 0L
    private var wanted = false
    private var acceptedMediaGeneration: Long? = null
    var requiresExplicitResume = false
        private set

    /** Backgrounding, media takeover or permanent focus loss cannot be undone by
     * an asynchronous savestate/netplay completion. */
    fun requireExplicitResume() {
        requiresExplicitResume = true
        setWanted(false)
    }

    fun allowExplicitResume(mediaGeneration: Long? = null) {
        requiresExplicitResume = false
        if (mediaGeneration != null) acceptedMediaGeneration = mediaGeneration
        // A denied/lost request is still latched until a new explicit intent.
        if (state == GameAudioFocusState.UNAVAILABLE) setWanted(false)
    }

    /** Observe media ownership even while the game is already paused and has no focus. */
    fun observeMediaOwner(generation: Long, active: Boolean) {
        if (active || acceptedMediaGeneration?.let { it != generation } == true) {
            // StateFlow can conflate a complete media takeover into a new idle
            // generation while the game is already running, not just during a
            // pending savestate continuation. Retire the existing focus intent.
            requireExplicitResume()
        } else if (acceptedMediaGeneration == null) acceptedMediaGeneration = generation
    }

    /** A media start/stop may be conflated into an idle snapshot before Compose observes it.
     * Do not let a previously started savestate/reset/netplay operation resume over it. */
    fun canResumeAutomatically(mediaGeneration: Long, mediaActive: Boolean): Boolean {
        if (mediaActive || acceptedMediaGeneration?.let { it != mediaGeneration } == true)
            requireExplicitResume()
        return !requiresExplicitResume
    }

    private fun publish(next: GameAudioFocusState) {
        if (state == next) return
        state = next
        changed(next)
    }

    fun setWanted(value: Boolean) {
        if (value && requiresExplicitResume || wanted == value) return
        wanted = value
        val owner = ++epoch
        if (!value) {
            transport.abandon()
            publish(GameAudioFocusState.IDLE)
            return
        }
        publish(GameAudioFocusState.WAITING)
        // A status observer may synchronously cancel or replace this intent.
        if (!wanted || owner != epoch) return
        var eventObserved = false
        val result = transport.request { event ->
            if (!wanted || owner != epoch) return@request
            eventObserved = true
            when (event) {
                GameAudioFocusEvent.GAIN -> publish(GameAudioFocusState.GRANTED)
                GameAudioFocusEvent.TRANSIENT_LOSS -> publish(GameAudioFocusState.WAITING)
                GameAudioFocusEvent.LOSS -> unavailable()
            }
        }
        if (!wanted || owner != epoch) return
        if (result == GameAudioFocusState.UNAVAILABLE) unavailable()
        // An inline focus event is newer than the initial request result.
        else if (!eventObserved) publish(result)
    }

    private fun unavailable() {
        // Keep the failed intent latched until the caller explicitly clears it.
        // Recomposition may not automatically start a new focus request.
        requiresExplicitResume = true
        ++epoch
        transport.abandon()
        publish(GameAudioFocusState.UNAVAILABLE)
    }
}

internal class AndroidGameAudioFocusTransport(context: Context) : GameAudioFocusTransport {
    private val audio = context.applicationContext.getSystemService(AudioManager::class.java)
    private var request: AudioFocusRequest? = null
    private val main = Handler(Looper.getMainLooper())

    override fun request(listener: (GameAudioFocusEvent) -> Unit): GameAudioFocusState {
        val manager = audio ?: return GameAudioFocusState.UNAVAILABLE
        val next = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build())
            .setAcceptsDelayedFocusGain(true)
            // A notification chime must not pause the game: let the system duck the
            // native USAGE_GAME stream. Only a real transient loss pauses emulation.
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener({ change ->
                when (change) {
                    AudioManager.AUDIOFOCUS_GAIN -> listener(GameAudioFocusEvent.GAIN)
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> listener(GameAudioFocusEvent.TRANSIENT_LOSS)
                    // Android does not duck AAudio/Oboe players itself and delivers this
                    // event instead. Focus is retained: keep emulating, as documented above.
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> Unit
                    AudioManager.AUDIOFOCUS_LOSS -> listener(GameAudioFocusEvent.LOSS)
                }
            }, main)
            .build()
        request = next
        return when (runCatching { manager.requestAudioFocus(next) }.getOrNull()) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> GameAudioFocusState.GRANTED
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> GameAudioFocusState.WAITING
            else -> GameAudioFocusState.UNAVAILABLE
        }
    }

    override fun abandon() {
        val old = request ?: return
        request = null
        runBestEffort { audio?.abandonAudioFocusRequest(old) }
    }
}
