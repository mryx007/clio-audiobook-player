package de.clio.core.playback.player

import androidx.datastore.core.DataStore
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.PlayerMessage
import de.clio.core.analytics.api.Analytics
import de.clio.core.data.BookContent
import de.clio.core.data.BookId
import de.clio.core.data.EqualizerSetting
import de.clio.core.data.markForPosition
import de.clio.core.data.repo.BookRepository
import de.clio.core.data.store.AutoRewindAmountStore
import de.clio.core.data.store.CurrentBookStore
import de.clio.core.data.store.FastForwardTimeStore
import de.clio.core.data.store.RewindTimeStore
import de.clio.core.data.store.SeekTimeStore
import de.clio.core.logging.api.Logger
import de.clio.core.playback.audio.EqualizerAudioProcessor
import de.clio.core.playback.di.PlaybackScope
import de.clio.core.playback.misc.Decibel
import de.clio.core.playback.misc.VolumeGain
import de.clio.core.playback.playstate.PositionUpdater
import de.clio.core.playback.session.MediaId
import de.clio.core.playback.session.MediaItemProvider
import de.clio.core.playback.session.bookId
import de.clio.core.playback.session.embeddedChapter
import de.clio.core.playback.session.itemForPosition
import de.clio.core.playback.session.playbackTitle
import de.clio.core.playback.session.positionInMediaItem
import de.clio.core.playback.session.toMediaIdOrNull
import de.clio.core.sleeptimer.SleepTimer
import de.clio.core.sleeptimer.SleepTimerState
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@Inject
@SingleIn(PlaybackScope::class)
class ClioPlayer(
  private val player: Player,
  private val repo: BookRepository,
  @CurrentBookStore
  private val currentBookStoreId: DataStore<BookId?>,
  @RewindTimeStore
  private val rewindTimeStore: DataStore<Int>,
  @FastForwardTimeStore
  private val fastForwardTimeStore: DataStore<Int>,
  @AutoRewindAmountStore
  private val autoRewindAmountStore: DataStore<Int>,
  private val mediaItemProvider: MediaItemProvider,
  private val positionUpdater: PositionUpdater,
  private val scope: CoroutineScope,
  private val volumeGain: VolumeGain,
  private val equalizerAudioProcessor: EqualizerAudioProcessor,
  private val sleepTimer: SleepTimer,
  private val analytics: Analytics,
) : ForwardingPlayer(player) {

  private var pausedAtWallTimeMs: Long = 0L
  private var setBookJob: Job? = null
  private var chapterBoundary: PlayerMessage? = null
  internal var currentTimeMsProvider: () -> Long = { System.currentTimeMillis() }

  private val endOfChapterSleepTimerListener = object : Player.Listener {
    override fun onPositionDiscontinuity(
      oldPosition: Player.PositionInfo,
      newPosition: Player.PositionInfo,
      reason: Int,
    ) {
      if (reason == DISCONTINUITY_REASON_AUTO_TRANSITION) {
        pauseAndDisableSleepTimerIfEndOfChapter()
      }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
      if (playbackState == STATE_ENDED) {
        pauseAndDisableSleepTimerIfEndOfChapter()
      }
    }

    override fun onEvents(
      player: Player,
      events: Player.Events,
    ) {
      if (events.containsAny(EVENT_MEDIA_ITEM_TRANSITION, EVENT_POSITION_DISCONTINUITY)) {
        updateEmbeddedChapter(player.currentPosition)
      }
    }

    override fun onPlayWhenReadyChanged(
      playWhenReady: Boolean,
      reason: Int,
    ) {
      Logger.d("onPlayWhenReadyChanged: playWhenReady=$playWhenReady, reason=$reason")
      if (!playWhenReady) {
        pausedAtWallTimeMs = currentTimeMsProvider()
      } else {
        performAutoRewind()
      }
    }
  }

  init {
    player.addListener(endOfChapterSleepTimerListener)
  }

  private fun pauseAndDisableSleepTimerIfEndOfChapter() {
    if (sleepTimer.state.value !is SleepTimerState.Enabled.WithEndOfChapter) return
    Logger.v("Pausing due to EndOfChapter")
    sleepTimer.disable()
    player.pause()
  }

  private fun updateEmbeddedChapter(positionMs: Long) {
    chapterBoundary?.cancel()
    chapterBoundary = null
    val exoPlayer = player as? ExoPlayer ?: return
    val item = exoPlayer.currentMediaItem ?: return
    val chapter = item.embeddedChapter ?: return
    if (positionMs < 0L) return
    val itemIndex = exoPlayer.currentMediaItemIndex
    val title = chapter.playbackTitle(chapter.markForPosition(positionMs))
    if (item.mediaMetadata.title != title) {
      // Changing only metadata lets the progressive source keep reading the same MP3.
      val metadata = item.mediaMetadata.buildUpon().setTitle(title).build()
      exoPlayer.replaceMediaItem(itemIndex, item.buildUpon().setMediaMetadata(metadata).build())
    }
    val nextStartMs = chapter.chapterMarks.firstOrNull { it.startMs > positionMs }?.startMs ?: return
    chapterBoundary = exoPlayer.createMessage { _, _ ->
      if (exoPlayer.currentMediaItem?.mediaId == item.mediaId) {
        chapterBoundary = null
        pauseAndDisableSleepTimerIfEndOfChapter()
        scope.launch { positionUpdater.flushPositionNow() }
        updateEmbeddedChapter(maxOf(nextStartMs, exoPlayer.currentPosition))
      }
    }
      .setLooper(exoPlayer.applicationLooper)
      .setPosition(itemIndex, nextStartMs)
      .send()
  }

  fun forceSeekToNext() {
    pausedAtWallTimeMs = 0L
    scope.launch {
      val currentPosition = player.currentPosition
      val nextMark = player.currentMediaItem?.embeddedChapter?.chapterMarks?.firstOrNull { it.startMs > currentPosition }
      if (nextMark != null) {
        player.seekTo(nextMark.startMs)
        return@launch
      }
      val nextMediaItemIndex = player.nextMediaItemIndex.takeUnless { it == C.INDEX_UNSET }
        ?: return@launch
      player.seekTo(nextMediaItemIndex, 0)
    }
  }

  fun forceSeekToPrevious() {
    pausedAtWallTimeMs = 0L
    scope.launch {
      val currentPosition = player.currentPosition
      val chapter = player.currentMediaItem?.embeddedChapter
      val chapterStartMs = chapter?.markForPosition(currentPosition)?.startMs ?: 0L
      if (currentPosition - chapterStartMs > THRESHOLD_FOR_BACK_SEEK_MS) {
        player.seekTo(chapterStartMs)
      } else {
        val previousMark = chapter?.chapterMarks?.lastOrNull { it.startMs < chapterStartMs }
        val previousMediaItemIndex = player.previousMediaItemIndex.takeUnless { it == C.INDEX_UNSET }
        when {
          previousMark != null -> player.seekTo(previousMark.startMs)
          previousMediaItemIndex != null -> {
            val previousItem = player.getMediaItemAt(previousMediaItemIndex)
            player.seekTo(previousMediaItemIndex, previousItem.embeddedChapter?.chapterMarks?.last()?.startMs ?: 0L)
          }
          else -> player.seekTo(chapterStartMs)
        }
      }
    }
  }

  override fun getAvailableCommands(): Player.Commands {
    // On Android 13, the notification always shows the "skip to next" and "skip to previous"
    // actions.
    // However these are also used internally when seeking for example through a bluetooth headset
    // We use these and delegate them to fast forward / rewind.
    // The player however only advertises the seek to next and previous item in the case
    // that it's not the first or last track. Therefore we manually advertise that these
    // are available.
    return super.getAvailableCommands()
      .buildUpon()
      .addAll(
        COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
        COMMAND_SEEK_TO_PREVIOUS,
        COMMAND_SEEK_TO_NEXT,
        COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
      )
      .build()
  }

  override fun seekToPreviousMediaItem() {
    seekBack()
  }

  override fun seekToNextMediaItem() {
    seekForward()
  }

  override fun seekToPrevious() {
    seekBack()
  }

  override fun seekToNext() {
    seekForward()
  }

  override fun seekBack() {
    pausedAtWallTimeMs = 0L
    scope.launch {
      seekBackBy(rewindTimeStore.data.first().seconds)
    }
  }

  private fun seekBackBy(skipAmount: Duration) {
    seekBackBy(
      skipAmount = skipAmount,
      crossMediaItems = true,
    )
  }

  private fun seekBackBy(
    skipAmount: Duration,
    crossMediaItems: Boolean,
  ) {
    var currentPosition = player.currentPosition.takeUnless { it == C.TIME_UNSET }
      ?.milliseconds
      ?.coerceAtLeast(ZERO)
      ?: return
    var remaining = skipAmount
    var mediaItemIndex = player.currentMediaItemIndex.takeUnless { it == C.INDEX_UNSET } ?: return

    if (!crossMediaItems) {
      val chapterStartMs = player.currentMediaItem?.embeddedChapter
        ?.markForPosition(currentPosition.inWholeMilliseconds)?.startMs ?: 0L
      player.seekTo(mediaItemIndex, (currentPosition - remaining).inWholeMilliseconds.coerceAtLeast(chapterStartMs))
      return
    }

    while (remaining > currentPosition) {
      remaining -= currentPosition
      val previousMediaItemIndex = mediaItemIndex - 1
      if (previousMediaItemIndex < 0) {
        player.seekTo(0)
        return
      }
      val previousMediaItem = player.getMediaItemAt(previousMediaItemIndex)
      currentPosition = previousMediaItem.mediaMetadata.durationMs?.milliseconds ?: return
      mediaItemIndex = previousMediaItemIndex
    }

    player.seekTo(mediaItemIndex, (currentPosition - remaining).inWholeMilliseconds)
  }

  override fun seekForward() {
    pausedAtWallTimeMs = 0L
    scope.launch {
      val skipAmount = fastForwardTimeStore.data.first().seconds

      val currentPosition = player.currentPosition.takeUnless { it == C.TIME_UNSET }
        ?.milliseconds
        ?.coerceAtLeast(ZERO)
        ?: return@launch
      val newPosition = currentPosition + skipAmount

      val duration = player.duration.takeUnless { it == C.TIME_UNSET }
        ?.milliseconds
        ?: return@launch

      if (newPosition > duration) {
        val nextMediaItemIndex = nextMediaItemIndex.takeUnless { it == C.INDEX_UNSET }
          ?: return@launch
        player.seekTo(nextMediaItemIndex, (duration - newPosition).absoluteValue.inWholeMilliseconds)
      } else {
        player.seekTo(newPosition.inWholeMilliseconds)
      }
    }
  }

  override fun play() {
    playWhenReady = true
  }

  override fun setPlayWhenReady(playWhenReady: Boolean) {
    Logger.d("setPlayWhenReady=$playWhenReady")
    analytics.event(if (playWhenReady) "play" else "pause")

    if (playWhenReady) {
      updateLastPlayedAt()
      performAutoRewind()
    } else {
      pausedAtWallTimeMs = currentTimeMsProvider()
    }
    super.setPlayWhenReady(playWhenReady)
  }

  private fun performAutoRewind() {
    val pausedAt = pausedAtWallTimeMs
    pausedAtWallTimeMs = 0L
    if (pausedAt <= 0L) return
    val pauseDurationMs = currentTimeMsProvider() - pausedAt
    Logger.d("performAutoRewind: pauseDurationMs=$pauseDurationMs, threshold=$AUTO_REWIND_THRESHOLD_MS")
    if (pauseDurationMs >= AUTO_REWIND_THRESHOLD_MS) {
      scope.launch {
        val autoRewindSec = autoRewindAmountStore.data.first()
        Logger.d("performAutoRewind: rewinding by $autoRewindSec seconds")
        if (autoRewindSec > 0) {
          seekBackBy(
            skipAmount = autoRewindSec.seconds,
            crossMediaItems = false,
          )
        }
      }
    }
  }

  override fun pause() {
    playWhenReady = false
  }

  internal fun pauseWithRewind(rewindMs: Long) {
    pause()
    seekBackBy(rewindMs.coerceAtLeast(0L).milliseconds, crossMediaItems = false)
  }

  private fun updateLastPlayedAt() {
    scope.launch {
      currentBookStoreId.data.first()?.let { bookId ->
        repo.updateBook(bookId) {
          val lastPlayedAt = Instant.now()
          Logger.v("Update ${it.name}: lastPlayedAt to $lastPlayedAt")
          it.copy(lastPlayedAt = lastPlayedAt)
        }
      }
    }
  }

  override fun getPlaybackState(): Int = when (val state = super.getPlaybackState()) {
    // redirect buffering to ready to prevent visual artifacts on seeking
    STATE_BUFFERING -> STATE_READY
    else -> state
  }

  override fun setMediaItem(
    mediaItem: MediaItem,
    startPositionMs: Long,
  ) {
    setBook(mediaItem)
  }

  override fun setMediaItem(
    mediaItem: MediaItem,
    resetPosition: Boolean,
  ) {
    setBook(mediaItem)
  }

  override fun setMediaItems(mediaItems: List<MediaItem>) {
    val first = mediaItems.firstOrNull() ?: return
    setBook(first)
  }

  override fun setMediaItems(
    mediaItems: List<MediaItem>,
    resetPosition: Boolean,
  ) {
    val first = mediaItems.firstOrNull() ?: return
    setBook(first)
  }

  override fun setMediaItem(mediaItem: MediaItem) {
    setBook(mediaItem)
  }

  override fun setMediaItems(
    mediaItems: List<MediaItem>,
    startIndex: Int,
    startPositionMs: Long,
  ) {
    val first = mediaItems.firstOrNull() ?: return
    setBook(first)
  }

  private fun setBook(mediaItem: MediaItem) {
    Logger.v("setBook(${mediaItem.mediaId})")
    val mediaId = mediaItem.mediaId.toMediaIdOrNull()
    if (mediaId != null) {
      val targetBookId = mediaId.bookId
      if (targetBookId != null) {
        val currentBookId = player.currentMediaItem?.mediaId?.toMediaIdOrNull()?.bookId
        if (currentBookId == targetBookId && player.playbackState != STATE_IDLE) {
          Logger.d("setBook($targetBookId): Book already loaded and active, ignoring reload")
          return
        }
        pausedAtWallTimeMs = 0L
        setBookJob?.cancel()
        setBookJob = scope.launch {
          val book = repo.get(targetBookId)
          if (book != null) {
            player.setPlaybackSpeed(book.content.playbackSpeed)
            setSkipSilenceEnabled(book.content.skipSilence)
            volumeGain.gain = Decibel(book.content.gain)
            equalizerAudioProcessor.setSetting(book.content.equalizerSetting)
            val playbackItems = mediaItemProvider.playerItems(book)
            val currentPlaybackItem = playbackItems.itemForPosition(
              chapterId = book.content.currentChapter,
              positionInChapterMs = book.content.positionInChapter,
            ) ?: return@launch
            val mediaItems = playbackItems.map { mediaItemProvider.mediaItem(it, book.content) }
            player.setMediaItems(
              mediaItems,
              currentPlaybackItem.index,
              currentPlaybackItem.positionInMediaItem(book.content.positionInChapter),
            )
          }
        }
      } else {
        Logger.w("Unexpected mediaId=$mediaId")
      }
    }
  }

  override fun setPlaybackSpeed(speed: Float) {
    super.setPlaybackSpeed(speed)
    scope.launch {
      updateBook { it.copy(playbackSpeed = speed) }
    }
  }

  fun setSkipSilenceEnabled(enabled: Boolean) {
    scope.launch {
      updateBook { it.copy(skipSilence = enabled) }
    }
    if (player is ExoPlayer) {
      player.skipSilenceEnabled = enabled
    }
  }

  fun setGain(gain: Decibel) {
    volumeGain.gain = gain
    scope.launch {
      updateBook { it.copy(gain = gain.value) }
    }
  }

  fun setEqualizer(bands: List<Int>) {
    val setting = EqualizerSetting(bands)
    val wasFlat = equalizerAudioProcessor.getSetting().isFlat
    equalizerAudioProcessor.setSetting(setting)
    if (wasFlat != setting.isFlat && player.playbackState != Player.STATE_IDLE) {
      player.seekTo(player.currentPosition)
    }
    scope.launch {
      updateBook { it.copy(equalizer = setting.serialize()) }
    }
  }

  private suspend fun updateBook(update: (BookContent) -> BookContent) {
    val bookId = currentBookStoreId.data.first() ?: return
    repo.updateBook(bookId, update)
  }
}

private const val THRESHOLD_FOR_BACK_SEEK_MS = 2000
internal const val AUTO_REWIND_THRESHOLD_MS = 10_000L
