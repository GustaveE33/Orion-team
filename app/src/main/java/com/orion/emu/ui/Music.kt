package com.orion.emu.ui

import android.content.Context
import android.media.AudioManager
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.preference.PreferenceManager

/** The looping music behind Orion's own screens. Used from the main thread only. */
object Music {
    private const val KEY = "orion_feel_music"
    private const val TRACK = "asset:///music/aurora.mp3"

    private var player: ExoPlayer? = null

    fun enabled(context: Context) = PreferenceManager.getDefaultSharedPreferences(context).getBoolean(KEY, true)

    fun setEnabled(context: Context, on: Boolean) {
        PreferenceManager.getDefaultSharedPreferences(context).edit().putBoolean(KEY, on).apply()
        if (on) start(context) else pause()
    }

    fun start(context: Context) {
        if (!enabled(context) || player?.playWhenReady == true) return
        // someone listening to their own music keeps it
        if (context.getSystemService(AudioManager::class.java).isMusicActive) return
        val current = player ?: ExoPlayer.Builder(context.applicationContext).build().apply {
            setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                true,
            )
            setMediaItem(MediaItem.fromUri(TRACK))
            repeatMode = Player.REPEAT_MODE_ONE
            volume = 0.5f
            prepare()
        }.also { player = it }
        current.play()
    }

    /** Keeps the place in the track, so coming back carries on from there. */
    fun pause() {
        player?.pause()
    }
}
