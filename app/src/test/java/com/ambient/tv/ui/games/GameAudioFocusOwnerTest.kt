package com.ambient.tv.ui.games

import org.junit.Assert.*
import org.junit.Test

class GameAudioFocusOwnerTest {
    private class Transport : GameAudioFocusTransport {
        var result = GameAudioFocusState.GRANTED
        var abandoned = 0
        var inlineEvent: GameAudioFocusEvent? = null
        val listeners = mutableListOf<(GameAudioFocusEvent) -> Unit>()
        override fun request(listener: (GameAudioFocusEvent) -> Unit): GameAudioFocusState {
            listeners += listener
            inlineEvent?.let(listener)
            return result
        }
        override fun abandon() { abandoned++ }
    }

    @Test fun delayedAndTransientFocusResumeOnlyTheCurrentIntent() {
        val transport = Transport().apply { result = GameAudioFocusState.WAITING }
        val events = mutableListOf<GameAudioFocusState>()
        val owner = GameAudioFocusOwner(transport) { events.add(it) }
        owner.setWanted(true)
        assertEquals(GameAudioFocusState.WAITING, owner.state)
        owner.setWanted(true)
        assertEquals(1, transport.listeners.size)
        val listener = transport.listeners.single()
        listener(GameAudioFocusEvent.GAIN)
        assertEquals(GameAudioFocusState.GRANTED, owner.state)
        listener(GameAudioFocusEvent.TRANSIENT_LOSS)
        assertEquals(GameAudioFocusState.WAITING, owner.state)
        listener(GameAudioFocusEvent.GAIN)
        assertEquals(GameAudioFocusState.GRANTED, owner.state)
        assertEquals(listOf(GameAudioFocusState.WAITING, GameAudioFocusState.GRANTED,
            GameAudioFocusState.WAITING, GameAudioFocusState.GRANTED), events)
    }

    @Test fun menuPauseAndReplacementInvalidateOldCallbacks() {
        val transport = Transport()
        val owner = GameAudioFocusOwner(transport) {}
        owner.setWanted(true)
        val old = transport.listeners.single()
        old(GameAudioFocusEvent.TRANSIENT_LOSS)
        owner.setWanted(false)
        old(GameAudioFocusEvent.GAIN)
        assertEquals(GameAudioFocusState.IDLE, owner.state)
        assertEquals(1, transport.abandoned)
        transport.result = GameAudioFocusState.WAITING
        owner.setWanted(true)
        old(GameAudioFocusEvent.GAIN)
        old(GameAudioFocusEvent.LOSS)
        assertEquals(GameAudioFocusState.WAITING, owner.state)
        transport.listeners.last()(GameAudioFocusEvent.GAIN)
        assertEquals(GameAudioFocusState.GRANTED, owner.state)
    }

    @Test fun backgroundOrMediaHandoffCannotBeUndoneByAutomaticContinuation() {
        val transport = Transport()
        val owner = GameAudioFocusOwner(transport) {}
        owner.setWanted(true)
        val previous = transport.listeners.single()
        owner.requireExplicitResume()
        assertTrue(owner.requiresExplicitResume)
        assertEquals(GameAudioFocusState.IDLE, owner.state)
        previous(GameAudioFocusEvent.GAIN)
        repeat(10) { owner.setWanted(true) }
        assertEquals(1, transport.listeners.size)
        owner.allowExplicitResume()
        owner.setWanted(true)
        assertEquals(2, transport.listeners.size)
        assertEquals(GameAudioFocusState.GRANTED, owner.state)
        assertFalse(owner.requiresExplicitResume)
    }

    @Test fun deniedOrPermanentLossRequiresExplicitNewIntent() {
        val transport = Transport().apply { result = GameAudioFocusState.UNAVAILABLE }
        val owner = GameAudioFocusOwner(transport) {}
        owner.setWanted(true)
        assertEquals(GameAudioFocusState.UNAVAILABLE, owner.state)
        owner.setWanted(true)
        assertEquals(1, transport.listeners.size)
        transport.listeners.single()(GameAudioFocusEvent.GAIN)
        assertEquals(GameAudioFocusState.UNAVAILABLE, owner.state)
        owner.setWanted(false)
        transport.result = GameAudioFocusState.GRANTED
        owner.setWanted(true)
        assertEquals(1, transport.listeners.size)
        assertTrue(owner.requiresExplicitResume)
        owner.allowExplicitResume()
        owner.setWanted(true)
        val latest = transport.listeners.last()
        latest(GameAudioFocusEvent.LOSS)
        latest(GameAudioFocusEvent.GAIN)
        owner.setWanted(true)
        assertEquals(GameAudioFocusState.UNAVAILABLE, owner.state)
        assertEquals(2, transport.listeners.size)
    }

    @Test fun cancellationDuringWaitingPublicationDoesNotRequestFocus() {
        val transport = Transport()
        lateinit var owner: GameAudioFocusOwner
        owner = GameAudioFocusOwner(transport) {
            if (it == GameAudioFocusState.WAITING) owner.requireExplicitResume()
        }
        owner.setWanted(true)
        assertEquals(GameAudioFocusState.IDLE, owner.state)
        assertTrue(owner.requiresExplicitResume)
        assertTrue(transport.listeners.isEmpty())
    }

    @Test fun inlineFocusEventIsNotOverwrittenByRequestResult() {
        val transport = Transport().apply {
            inlineEvent = GameAudioFocusEvent.TRANSIENT_LOSS
        }
        val owner = GameAudioFocusOwner(transport) {}
        owner.setWanted(true)
        assertEquals(GameAudioFocusState.WAITING, owner.state)
        transport.listeners.single()(GameAudioFocusEvent.GAIN)
        assertEquals(GameAudioFocusState.GRANTED, owner.state)
        owner.setWanted(false)
        transport.result = GameAudioFocusState.WAITING
        transport.inlineEvent = GameAudioFocusEvent.GAIN
        owner.setWanted(true)
        assertEquals(GameAudioFocusState.GRANTED, owner.state)
    }

    @Test fun mediaTakeoverWhileAlreadyPausedBlocksAutomaticContinuation() {
        val transport = Transport()
        val owner = GameAudioFocusOwner(transport) {}
        owner.observeMediaOwner(10L, active = false)
        owner.setWanted(true)
        owner.setWanted(false)
        assertEquals(GameAudioFocusState.IDLE, owner.state)

        owner.observeMediaOwner(11L, active = true)
        owner.observeMediaOwner(12L, active = false)
        assertFalse(owner.canResumeAutomatically(12L, mediaActive = false))
        owner.setWanted(true)
        assertEquals(1, transport.listeners.size)

        owner.allowExplicitResume(12L)
        assertTrue(owner.canResumeAutomatically(12L, mediaActive = false))
        owner.setWanted(true)
        assertEquals(2, transport.listeners.size)
    }

    @Test fun conflatedMediaTakeoverRetiresAlreadyGrantedGameFocus() {
        val transport = Transport()
        val owner = GameAudioFocusOwner(transport) {}
        owner.observeMediaOwner(10L, active = false)
        owner.setWanted(true)
        assertEquals(GameAudioFocusState.GRANTED, owner.state)
        val old = transport.listeners.single()

        // Only the final idle generation is delivered to the running game.
        owner.observeMediaOwner(12L, active = false)
        assertTrue(owner.requiresExplicitResume)
        assertEquals(GameAudioFocusState.IDLE, owner.state)
        assertEquals(1, transport.abandoned)
        old(GameAudioFocusEvent.GAIN)
        owner.setWanted(true)
        assertEquals(1, transport.listeners.size)
        assertEquals(GameAudioFocusState.IDLE, owner.state)

        owner.allowExplicitResume(12L)
        owner.observeMediaOwner(12L, active = false)
        owner.setWanted(true)
        assertEquals(GameAudioFocusState.GRANTED, owner.state)
        assertEquals(2, transport.listeners.size)
    }

    @Test fun conflatedMediaStartAndStopCannotResumeRetiredOperation() {
        val owner = GameAudioFocusOwner(Transport()) {}
        owner.observeMediaOwner(40L, active = false)
        assertTrue(owner.canResumeAutomatically(40L, mediaActive = false))
        // StateFlow can deliver only the final idle generation after a start/stop.
        assertFalse(owner.canResumeAutomatically(42L, mediaActive = false))
        assertTrue(owner.requiresExplicitResume)
        owner.allowExplicitResume(42L)
        assertTrue(owner.canResumeAutomatically(42L, mediaActive = false))
        assertFalse(owner.canResumeAutomatically(43L, mediaActive = true))
    }
}
