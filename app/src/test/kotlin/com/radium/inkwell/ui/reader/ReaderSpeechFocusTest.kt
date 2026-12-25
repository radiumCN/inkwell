package com.radium.inkwell.ui.reader

import android.media.AudioManager
import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderSpeechFocusTest {
    @Test
    fun `ducking focus loss keeps speech playing`() {
        assertEquals(
            ReaderAudioFocusChange.LOSS_TRANSIENT_CAN_DUCK,
            classifyAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK),
        )
    }

    @Test
    fun `transient focus loss is classified separately from ducking`() {
        assertEquals(
            ReaderAudioFocusChange.LOSS_TRANSIENT,
            classifyAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT),
        )
    }

    @Test
    fun `permanent focus loss releases the reader`() {
        assertEquals(
            ReaderAudioFocusChange.LOSS,
            classifyAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS),
        )
    }

    @Test
    fun `gain is classified for transient resume handling`() {
        assertEquals(
            ReaderAudioFocusChange.GAIN,
            classifyAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN),
        )
    }

    @Test
    fun `unknown focus changes are ignored by the service`() {
        assertEquals(
            ReaderAudioFocusChange.UNKNOWN,
            classifyAudioFocusChange(12345),
        )
    }
}
