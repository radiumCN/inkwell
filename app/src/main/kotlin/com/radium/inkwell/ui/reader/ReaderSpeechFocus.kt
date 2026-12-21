package com.radium.inkwell.ui.reader

import android.media.AudioManager

/**
 * Describes the kind of audio-focus callback received by the reader service.
 *
 * The service still owns pausing, resuming and releasing the actual focus
 * request. Keeping this mapping free of platform state makes the ducking policy
 * testable without a device.
 */
internal enum class ReaderAudioFocusChange {
    GAIN,
    LOSS,
    LOSS_TRANSIENT,
    LOSS_TRANSIENT_CAN_DUCK,
    UNKNOWN,
}

internal fun classifyAudioFocusChange(change: Int): ReaderAudioFocusChange = when (change) {
    AudioManager.AUDIOFOCUS_GAIN -> ReaderAudioFocusChange.GAIN
    AudioManager.AUDIOFOCUS_LOSS -> ReaderAudioFocusChange.LOSS
    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> ReaderAudioFocusChange.LOSS_TRANSIENT
    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> ReaderAudioFocusChange.LOSS_TRANSIENT_CAN_DUCK
    else -> ReaderAudioFocusChange.UNKNOWN
}
