// Media3 player whose timeline and transport commands are answered by the Rust queue.
package top.izuna.yuling

import android.content.Context
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.SimpleBasePlayer.MediaItemData
import androidx.media3.common.SimpleBasePlayer.PositionSupplier
import androidx.media3.common.SimpleBasePlayer.State
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import top.izuna.yuling.bridge.FoliaBridge
import top.izuna.yuling.bridge.LibraryTrack
import top.izuna.yuling.bridge.PlaybackSnapshot
import top.izuna.yuling.bridge.RepeatMode
import top.izuna.yuling.bridge.TransportState
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.google.common.util.concurrent.SettableFuture
import androidx.media3.session.MediaSession

@UnstableApi
class FoliaPlayer(context: Context, private val bridge: FoliaBridge, looper: Looper) : SimpleBasePlayer(looper) {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val calls=Mutex()
    private var status: PlaybackSnapshot?=null
    private var tracks=emptyList<LibraryTrack>()
    private var refreshing=false
    private var released=false
    // A finished track must hand off to the next one even while the phone is locked and this
    // session may be the only thing still polling the queue.
    private var endedSince=0L
    private var repairing=false
    // Tail watchdog: a track whose last two seconds never arrive keeps the queue frozen while the
    // output plays silence. The Rust owner finishes such a tail itself; this is the second net for
    // when this session is the only thing still polling (locked phone, game overlay).
    private var lastPauseRequestAt=0L
    private var tailTrackId=Long.MIN_VALUE
    private var tailAnchorPos=-1.0
    private var tailAnchorAt=0L
    // Any spot in the track, not just the tail: a wedged stream never reports ENDED, so the
    // position is the only signal that playback died.
    // Every pause we cause is missing its opposite: nothing ever resumes. Audio focus lost to a
    // game, a noisy-route broadcast, a session pause — each one only stops the transport and then
    // waits for a GAIN that may never come. This remembers an unrequested pause so it can resume.
    private var pausedSince=0L
    private var stuckTrackId=Long.MIN_VALUE
    private var stuckPos=-1.0
    private var stuckAt=0L
    private val appContext = context.applicationContext
    private var lastHistoryKey: String? = null
    private var statKey: String? = null
    private var statPosition = 0.0
    private var pendingStatSeconds = 0.0
    private var cachedGeneration = Long.MIN_VALUE
    private var cachedIndex = -1
    private var cachedItems = emptyList<MediaItemData>()
    private var artwork: ByteArray? = null
    private var artworkSource: PlaybackArtwork? = null
    private var artworkJob: kotlinx.coroutines.Job? = null
    var onSnapshot: (PlaybackSnapshot) -> Unit = {}

    private fun updateArtwork(snapshot: PlaybackSnapshot) {
        val source=snapshot.artSource()
        if(source==artworkSource) return
        artworkJob?.cancel()
        if(source?.owner!=artworkSource?.owner) artwork=null
        artworkSource=source
        cachedGeneration=Long.MIN_VALUE
        if(source!=null) artworkJob=scope.launch {
            val bytes=bridge.readArtwork(source,::notificationCover)
            if(!released && source==artworkSource) {
                artwork=bytes
                cachedGeneration=Long.MIN_VALUE
                invalidateState()
            }
        }
    }

    fun refresh() {
        if(refreshing||released) return
        refreshing=true
        scope.launch {
            try {
                val result=withContext(Dispatchers.IO) {calls.withLock {
                    val next=bridge.status()
                    next to if(next.queueGeneration!=status?.queueGeneration) bridge.queue() else null
                }}
                if (!released) {
                    val changed = status != result.first || result.second != null
                    status = result.first
                    result.second?.let { tracks = it }
                    // 播放历史：同一首连续轮询只写一次，写盘放在 IO 线程。
                    tracks.getOrNull(result.first.queueIndex)?.let { track ->
                        val key = if (track.onlineId.isNotBlank()) "${track.provider}|${track.onlineId}" else "local|${track.id}"
                        if (key != lastHistoryKey) {
                            lastHistoryKey = key
                            scope.launch(Dispatchers.IO) { PlayHistory.add(appContext, track) }
                            scope.launch(Dispatchers.IO) { PlayStats.addListen(appContext, track.artist) }
                        }
                        // 听歌时长：按播放进度增量累加，每满 10 秒落盘一次，避免频繁写盘。
                        val sameTrack = key == statKey
                        if (sameTrack && result.first.state == TransportState.PLAYING) {
                            val delta = result.first.positionSeconds - statPosition
                            if (delta > 0.0 && delta <= 5.0) pendingStatSeconds += delta
                            if (pendingStatSeconds >= 10.0) {
                                val chunk = pendingStatSeconds
                                pendingStatSeconds = 0.0
                                scope.launch(Dispatchers.IO) { PlayStats.addSeconds(appContext, chunk) }
                            }
                        } else if (!sameTrack) {
                            pendingStatSeconds = 0.0
                        }
                        statPosition = result.first.positionSeconds
                    }
                    repairFinishedTrack(result.first)
                    repairStalledTail(result.first)
                    repairFrozenTransport(result.first)
                    resumeUnaskedPause(result.first)
                    updateArtwork(result.first)
                    onSnapshot(result.first)
                    if (changed) invalidateState()
                }
            } catch(e: Exception) {if(e is CancellationException) throw e;Log.e(TAG,"refresh failed",e)}
            finally {refreshing=false}
        }
    }

    /**
     * Guarantees that the end of a track advances the queue. The Rust owner starts the next track
     * by itself; if a locked phone still leaves the session sitting at ENDED with a track after
     * it, nudge it once so playback never dies at a track boundary.
     */
    private fun repairFinishedTrack(snapshot: PlaybackSnapshot) {
        if (repairing) return
        // A queue with a track after this one always hands off. The old gate also required
        // `hasNext`, which the bridge reports false for when repeat is off at the tail — but the
        // real defect was waiting 1.2 s: a locked session showing ENDED just sat there.
        val queued = snapshot.hasNext || snapshot.queueLength > 1
        if (snapshot.state != TransportState.ENDED || snapshot.loading || !queued) {
            endedSince = 0L
            return
        }
        val now = SystemClock.uptimeMillis()
        if (endedSince == 0L) {
            endedSince = now
            return
        }
        if (now - endedSince < 350L) return
        endedSince = 0L
        repairing = true
        Log.i(TAG, "queue did not advance at the end of a track; handing off")
        scope.launch {
            try {
                withContext(Dispatchers.IO) { calls.withLock { bridge.next(); bridge.play() } }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.e(TAG, "finished track handoff failed", e)
            } finally {
                repairing = false
            }
            refresh()
        }
    }

    private fun repairStalledTail(snapshot: PlaybackSnapshot) {
        // A pause the user pressed stays paused. Nothing here may override a finger on the button.
        if (!PlaybackIntent.wantsPlay) { tailTrackId = Long.MIN_VALUE; tailAnchorPos = -1.0; tailAnchorAt = 0L; return }
        val duration = snapshot.durationSeconds
        val position = snapshot.positionSeconds
        // No state gate. A pause we did not ask for is exactly the failure: the transport stops at
        // the tail and nothing ever advances, because advancing only listens for ENDED.
        val nearTail = duration > 0.0 && position + 3.0 >= duration
        if (!nearTail) {
            tailTrackId = Long.MIN_VALUE; tailAnchorPos = -1.0; tailAnchorAt = 0L
            return
        }
        val now = SystemClock.uptimeMillis()
        if (snapshot.trackId != tailTrackId) {
            tailTrackId = snapshot.trackId; tailAnchorPos = position; tailAnchorAt = now
            return
        }
        if (kotlin.math.abs(position - tailAnchorPos) > 0.05) {
            tailAnchorPos = position; tailAnchorAt = now
            return
        }
        // A pause the user asked for is respected for a moment; the same pause that appears by
        // itself gets handed off.
        if (now - lastPauseRequestAt < 6_000L) { tailAnchorPos = position; tailAnchorAt = now; return }
        val stalledFor = if (tailAnchorAt == 0L) 0L else now - tailAnchorAt
        if (stalledFor < 2_500L) return
        tailTrackId = Long.MIN_VALUE; tailAnchorPos = -1.0; tailAnchorAt = 0L
        if (repairing || !hasQueuedTrack(snapshot)) return
        repairing = true
        Log.i(TAG, "audio clock stuck ${stalledFor}ms before the end; handing off")
        scope.launch {
            try {
                // A pause at the tail usually came from losing audio focus to whatever else is
                // running, so take it back before resuming or the next track starts silent.
                if (!AudioFocus.acquire(appContext, bridge)) return@launch
                withContext(Dispatchers.IO) { calls.withLock { bridge.next(); bridge.play() } }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.e(TAG, "stalled tail handoff failed", e)
            } finally {
                repairing = false
            }
            refresh()
        }
    }

    /**
     * Resumes a pause the user never asked for. The transport carries no notion of "pause because
     * something took the audio away" against "pause because the user pressed stop", so the only
     * distinction is that a user pause always arrives through [handleSetPlayWhenReady].
     */
    private fun resumeUnaskedPause(snapshot: PlaybackSnapshot) {
        if (!PlaybackIntent.wantsPlay) { pausedSince = 0L; return }
        val now = SystemClock.uptimeMillis()
        val eligible = snapshot.state == TransportState.PAUSED && !snapshot.loading &&
            now - lastPauseRequestAt >= 3_000L && snapshot.durationSeconds > 0.0
        if (!eligible) { pausedSince = 0L; return }
        if (pausedSince == 0L) { pausedSince = now; return }
        if (now - pausedSince < 1_500L) return
        pausedSince = 0L
        if (!AudioFocus.acquire(appContext, bridge)) return
        Log.i(TAG, "resuming a pause nobody asked for at ${snapshot.positionSeconds}s")
        scope.launch {
            try {
                withContext(Dispatchers.IO) { calls.withLock { bridge.play() } }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.e(TAG, "resume after unrequested pause failed", e)
            }
            refresh()
        }
    }

    private fun hasQueuedTrack(snapshot: PlaybackSnapshot) =
        snapshot.hasNext || snapshot.queueLength > 1 || snapshot.repeatMode != RepeatMode.OFF

    /**
     * Silence anywhere in the track is as fatal as silence at the tail: if the transport has not
     * moved for eight seconds while playback is still wanted, hand off. Locked phones hit this
     * when a stream stalls mid-song and the decoder never reports `Ended`.
     */
    private fun repairFrozenTransport(snapshot: PlaybackSnapshot) {
        if (repairing || !PlaybackIntent.wantsPlay) return
        val movable = snapshot.state == TransportState.PLAYING || snapshot.state == TransportState.PAUSED
        val now = SystemClock.uptimeMillis()
        if (!movable || snapshot.loading || snapshot.durationSeconds <= 0.0 ||
            now - lastPauseRequestAt < 6_000L) {
            stuckTrackId = Long.MIN_VALUE; stuckPos = -1.0; stuckAt = 0L
            return
        }
        if (snapshot.trackId != stuckTrackId) {
            stuckTrackId = snapshot.trackId; stuckPos = snapshot.positionSeconds; stuckAt = now
            return
        }
        if (kotlin.math.abs(snapshot.positionSeconds - stuckPos) > 0.05) {
            stuckPos = snapshot.positionSeconds; stuckAt = now
            return
        }
        if (stuckAt != 0L && now - stuckAt < 8_000L) return
        stuckTrackId = Long.MIN_VALUE; stuckPos = -1.0; stuckAt = 0L
        if (!hasQueuedTrack(snapshot)) return
        repairing = true
        Log.i(TAG, "transport frozen at ${snapshot.positionSeconds}s; handing off")
        scope.launch {
            try {
                if (!AudioFocus.acquire(appContext, bridge)) return@launch
                withContext(Dispatchers.IO) { calls.withLock { bridge.next(); bridge.play() } }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.e(TAG, "frozen transport handoff failed", e)
            } finally {
                repairing = false
            }
            refresh()
        }
    }

    fun resumption(): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val future=SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
        scope.launch {
            try {
                val pair=withContext(Dispatchers.IO) {calls.withLock {bridge.status() to bridge.queue()}}
                status=pair.first;tracks=pair.second;cachedGeneration=Long.MIN_VALUE;updateArtwork(pair.first)
                future.set(MediaSession.MediaItemsWithStartPosition(tracks.mapIndexed {i,t->item(i,t).mediaItem},pair.first.queueIndex.coerceAtLeast(0),(pair.first.positionSeconds*1000).toLong()))
                invalidateState()
            } catch(e: Exception) {future.setException(e)}
        }
        return future
    }

    override fun getState(): State {
        val status=this.status ?: return State.Builder().setPlaybackState(Player.STATE_IDLE)
            .setAvailableCommands(Player.Commands.Builder().add(Player.COMMAND_PLAY_PAUSE).add(Player.COMMAND_SET_MEDIA_ITEM).build()).build()
        val playlist = playlist(status)
        val playbackState = when {
            playlist.isEmpty() -> Player.STATE_IDLE
            status.loading -> Player.STATE_BUFFERING
            status.state == TransportState.PLAYING || status.state == TransportState.PAUSED -> Player.STATE_READY
            status.state == TransportState.ENDED -> Player.STATE_ENDED
            else -> Player.STATE_IDLE
        }
        val positionMs = (status.positionSeconds * 1000.0).toLong().coerceAtLeast(0L)
        val builder = State.Builder()
            .setAvailableCommands(commands(status, playlist.isNotEmpty()))
            .setPlayWhenReady(status.state == TransportState.PLAYING || (status.loading&&status.state!=TransportState.PAUSED), Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(playbackState)
            .setRepeatMode(repeatMode(status.repeatMode))
            .setVolume(status.volume.coerceIn(0f, 1f))
            .setContentPositionMs(positionMs)
            .setContentBufferedPositionMs(PositionSupplier.getConstant(positionMs))
            .setMaxSeekToPreviousPositionMs(Long.MAX_VALUE / 4)
        if (playlist.isNotEmpty()) {
            builder.setPlaylist(playlist).setCurrentMediaItemIndex(status.queueIndex.coerceIn(0, playlist.lastIndex))
        }
        return builder.build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if(playWhenReady&&!AudioFocus.acquire(appContext,bridge)) return Futures.immediateFailedFuture<Void>(IllegalStateException("Audio focus denied"))
        if(playWhenReady) PlaybackIntent.userPlaying()
        else {PlaybackIntent.userPaused();lastPauseRequestAt=SystemClock.uptimeMillis();AudioFocus.clearResume();AudioFocus.abandon()}
        return runBridge {if(playWhenReady) bridge.play() else bridge.pause()}
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        if(seekCommand!=Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM && !AudioFocus.acquire(appContext,bridge))
            return Futures.immediateFailedFuture<Void>(IllegalStateException("Audio focus denied"))
        return runBridge {
            when (seekCommand) {
                Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> bridge.next()
                Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> bridge.previous()
                Player.COMMAND_SEEK_TO_MEDIA_ITEM -> if (mediaItemIndex >= 0) bridge.playIndex(mediaItemIndex)
                else -> if (positionMs != C.TIME_UNSET) bridge.seek(positionMs / 1000.0)
            }
        }
    }

    override fun handleStop(): ListenableFuture<*> {
        return runBridge {
            AudioFocus.clearResume()
            bridge.stop()
            AudioFocus.abandon()
        }
    }

    override fun handleRelease(): ListenableFuture<*> {
        released=true;scope.cancel();return Futures.immediateVoidFuture()
    }

    override fun handleSetMediaItems(mediaItems: List<MediaItem>,startIndex: Int,startPositionMs: Long): ListenableFuture<*> = runBridge {
        // MediaSession resumption refers to the queue already restored by the Rust owner.
        val current=bridge.status()
        if(startIndex>=0&&startIndex!=current.queueIndex) throw IllegalArgumentException("Restored queue index changed")
        if(startPositionMs!=C.TIME_UNSET) bridge.seek(startPositionMs/1000.0)
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
        return runBridge {
            bridge.setRepeat(
                when (repeatMode) {
                    Player.REPEAT_MODE_ALL -> RepeatMode.ALL
                    Player.REPEAT_MODE_ONE -> RepeatMode.ONE
                    else -> RepeatMode.OFF
                }
            )
        }
    }

    override fun handleSetVolume(volume: Float, volumeOperationType: Int): ListenableFuture<*> {
        return runBridge { bridge.setVolume(if (volumeOperationType == C.VOLUME_OPERATION_TYPE_MUTE) 0f else volume) }
    }

    private fun playlist(status: PlaybackSnapshot): List<MediaItemData> {
        if (status.queueGeneration == cachedGeneration && status.queueIndex == cachedIndex) {
            return if (status.queueLength == 0) emptyList() else cachedItems
        }
        val built = try {
            tracks.mapIndexed { index, track -> item(index, track) }
        } catch (error: Exception) {
            Log.e(TAG, "queue read failed", error)
            return cachedItems
        }
        cachedIndex = status.queueIndex
        cachedGeneration = status.queueGeneration
        cachedItems = built
        return built
    }

    private fun item(index: Int, track: LibraryTrack): MediaItemData {
        val metadataBuilder = MediaMetadata.Builder().setTitle(track.title)
        if (track.artist.isNotBlank()) {
            metadataBuilder.setArtist(track.artist)
        }
        if (track.album.isNotBlank()) {
            metadataBuilder.setAlbumTitle(track.album)
        }
        if (index == status?.queueIndex && artwork != null && track.artOwner() == artworkSource?.owner) {
            metadataBuilder.setArtworkData(artwork, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
        }
        val metadata = metadataBuilder.build()
        val mediaItem = MediaItem.Builder().setMediaId(track.path.ifBlank { track.id.toString() }).setUri(fileUri(track.path)).setMediaMetadata(metadata).build()
        val durationUs = if (track.durationSeconds > 0.0) (track.durationSeconds * 1_000_000.0).toLong() else C.TIME_UNSET
        return MediaItemData.Builder("$index:${track.id}")
            .setMediaItem(mediaItem)
            .setMediaMetadata(metadata)
            .setDurationUs(durationUs)
            .setIsSeekable(durationUs > 0)
            .setIsDynamic(false)
            .build()
    }

    private fun commands(status: PlaybackSnapshot, hasPlaylist: Boolean): Player.Commands {
        val builder = Player.Commands.Builder()
            .add(Player.COMMAND_PLAY_PAUSE)
            .add(Player.COMMAND_SET_MEDIA_ITEM)
            .add(Player.COMMAND_STOP)
            .add(Player.COMMAND_GET_CURRENT_MEDIA_ITEM)
            .add(Player.COMMAND_GET_TIMELINE)
            .add(Player.COMMAND_GET_METADATA)
            .add(Player.COMMAND_SET_REPEAT_MODE)
            .add(Player.COMMAND_SET_VOLUME)
            .add(Player.COMMAND_RELEASE)
        if (hasPlaylist) {
            builder.add(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM).add(Player.COMMAND_SEEK_TO_MEDIA_ITEM)
        }
        if (status.hasNext) {
            builder.add(Player.COMMAND_SEEK_TO_NEXT).add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
        }
        if (status.hasPrevious) {
            builder.add(Player.COMMAND_SEEK_TO_PREVIOUS).add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
        }
        return builder.build()
    }

    private fun runBridge(block: () -> Unit): ListenableFuture<*> {
        val future=SettableFuture.create<Void>()
        scope.launch {
            try {withContext(Dispatchers.IO) {calls.withLock {block()}};refresh();future.set(null)}
            catch(e: Exception) {Log.e(TAG,"playback command failed",e);future.setException(e)}
        }
        return future
    }

    private fun repeatMode(mode: RepeatMode): Int {
        return when (mode) {
            RepeatMode.ALL -> Player.REPEAT_MODE_ALL
            RepeatMode.ONE -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    private fun fileUri(path: String): Uri {
        if (path.isEmpty()) {
            return Uri.EMPTY
        }
        return Uri.fromFile(File(path))
    }

    private companion object {
        const val TAG = "FoliaPlayer"
    }
}
