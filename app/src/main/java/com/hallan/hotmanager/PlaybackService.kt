package com.hallan.hotmanager

import android.app.PendingIntent
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.common.util.BitmapLoader
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * Background audio. Media3 builds the media notification (title, prev / play-pause / next)
 * and the custom Shuffle button below is added to it. Tapping the notification opens MusicActivity.
 */
class PlaybackService : MediaSessionService() {
    companion object {
        const val ACT_SHUFFLE = "hhm.SHUFFLE"
        const val ACT_SHUFFLE_ON = "hhm.SHUFFLE_ON"
        const val ACT_RESHUFFLE = "hhm.RESHUFFLE"
        const val ACT_SLEEP = "hhm.SLEEP"
    }

    private var session: MediaSession? = null
    private var exo: ExoPlayer? = null
    private var eq: Eq.Holder? = null
    private var consecutiveErrors = 0
    private val handler = Handler(Looper.getMainLooper())
    private val sleepTask = Runnable { session?.player?.pause() }

    private fun applyFullShuffleOrder() {
        val p = exo ?: return
        val count = p.mediaItemCount
        if (count <= 1) return
        val cur = p.currentMediaItemIndex.coerceIn(0, count - 1)
        val rest = (0 until count).filter { it != cur }.shuffled()
        val order = IntArray(count)
        order[0] = cur
        for (i in rest.indices) order[i + 1] = rest[i]
        p.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(order, System.currentTimeMillis()))
    }

    private fun shuffleButton(on: Boolean) = CommandButton.Builder()
        .setDisplayName(if (on) "Shuffle on" else "Shuffle off")
        .setIconResId(if (on) R.drawable.ic_shuffle_on else R.drawable.ic_shuffle_off)
        .setSessionCommand(SessionCommand(ACT_SHUFFLE, Bundle.EMPTY))
        .setEnabled(true)
        .build()

    override fun onCreate() {
        super.onCreate()
        val lc = DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 60_000, 150, 300)
            .setBackBuffer(15_000, true)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        val player = ExoPlayer.Builder(this)
            .setLoadControl(lc)
            .setSeekParameters(SeekParameters.CLOSEST_SYNC)
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        player.repeatMode = Player.REPEAT_MODE_ALL
        exo = player
        val open = PendingIntent.getActivity(this, 0, Intent(this, MusicActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaSession.Builder(this, player)
            .setCallback(Callback())
            .setBitmapLoader(ArtLoader())
            .setSessionActivity(open)
            .setCustomLayout(ImmutableList.of(shuffleButton(false)))
            .build()
        eq = Eq.attach(this, player.audioSessionId)
        player.addListener(object : Player.Listener {
            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                if (shuffleModeEnabled) applyFullShuffleOrder()
                session?.setCustomLayout(ImmutableList.of(shuffleButton(shuffleModeEnabled)))
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) consecutiveErrors = 0
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) consecutiveErrors = 0
            }
            override fun onPlayerError(error: PlaybackException) {
                val n = player.mediaItemCount
                if (n > 1 && consecutiveErrors < n - 1) {
                    consecutiveErrors++
                    val nextIdx = if (player.shuffleModeEnabled) {
                        val next = player.currentTimeline.getNextWindowIndex(player.currentMediaItemIndex, player.repeatMode, true)
                        if (next != C.INDEX_UNSET) next else (player.currentMediaItemIndex + 1) % n
                    } else {
                        (player.currentMediaItemIndex + 1) % n
                    }
                    player.seekTo(nextIdx, 0L)
                    player.prepare()
                    player.play()
                }
            }
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                eq?.release(); eq = Eq.attach(this@PlaybackService, audioSessionId)
            }
        })
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacks(sleepTask)
        eq?.release()
        session?.run { player.release(); release() }
        exo = null
        session = null
        super.onDestroy()
    }

    /** Loads cover art for the notification / lock screen from the audio file itself (artworkUri = file uri). */
    private class ArtLoader : BitmapLoader {
        private val ex = MoreExecutors.listeningDecorator(Executors.newSingleThreadExecutor())
        override fun supportsMimeType(mimeType: String) = true
        override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> =
            ex.submit(Callable { BitmapFactory.decodeByteArray(data, 0, data.size) ?: throw IllegalStateException("bad image") })
        override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> =
            ex.submit(Callable { Art.get(uri.path ?: "") ?: throw IllegalStateException("no art") })
    }

    private inner class Callback : MediaSession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val cmds = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                .add(SessionCommand(ACT_SHUFFLE, Bundle.EMPTY))
                .add(SessionCommand(ACT_SHUFFLE_ON, Bundle.EMPTY))
                .add(SessionCommand(ACT_RESHUFFLE, Bundle.EMPTY))
                .add(SessionCommand(ACT_SLEEP, Bundle.EMPTY))
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session).setAvailableSessionCommands(cmds).build()
        }

        override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo,
                                     customCommand: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                ACT_SHUFFLE -> {
                    val nextOn = !session.player.shuffleModeEnabled
                    if (nextOn) applyFullShuffleOrder()
                    session.player.shuffleModeEnabled = nextOn
                }
                ACT_SHUFFLE_ON -> {
                    applyFullShuffleOrder()
                    session.player.shuffleModeEnabled = true
                }
                ACT_RESHUFFLE -> {
                    if (session.player.shuffleModeEnabled) applyFullShuffleOrder()
                }
                ACT_SLEEP -> {
                    handler.removeCallbacks(sleepTask)
                    val min = args.getInt("min", 0)
                    if (min > 0) handler.postDelayed(sleepTask, min * 60_000L)
                }
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }
}
