package de.clio.core.playback.player

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.test.utils.FakeMediaSource
import androidx.media3.test.utils.FakeTimeline
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.clio.core.data.Book
import de.clio.core.data.BookId
import de.clio.core.data.Chapter
import de.clio.core.data.ChapterId
import de.clio.core.data.ChapterMark
import de.clio.core.data.MarkData
import de.clio.core.logging.api.LogWriter
import de.clio.core.logging.api.Logger
import de.clio.core.playback.MemoryDataStore
import de.clio.core.playback.audio.EqualizerAudioProcessor
import de.clio.core.playback.playstate.PositionUpdater
import de.clio.core.playback.session.MediaItemProvider
import de.clio.core.playback.session.realChapterId
import de.clio.core.playback.session.search.book
import de.clio.core.playback.session.toMediaIdOrNull
import de.clio.core.sleeptimer.SleepTimer
import de.clio.core.sleeptimer.SleepTimerMode
import de.clio.core.sleeptimer.SleepTimerState
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

@RunWith(AndroidJUnit4::class)
class ClioPlayerTest {

  init {
    Logger.install(
      object : LogWriter {
        override fun log(
          severity: Logger.Severity,
          message: String,
          throwable: Throwable?,
        ) {
          println("$severity: $message")
          throwable?.printStackTrace()
        }
      },
    )
  }

  private val rewindTimeStore = MemoryDataStore(2)
  private val fastForwardTimeStore = MemoryDataStore(2)
  private val autoRewindAmountStore = MemoryDataStore(2)

  private val internalPlayer = TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
    .setMediaSourceFactory(
      mockk {
        every { createMediaSource(any()) } answers {
          val mediaItem = arg<MediaItem>(0)
          val mediaId = mediaItem.mediaId
          val chapter = currentBook.chapters.single {
            it.id == mediaId.toMediaIdOrNull()!!.realChapterId
          }
          FakeMediaSource(
            FakeTimeline(
              FakeTimeline.TimelineWindowDefinition.Builder()
                .setPeriodCount(1)
                .setSeekable(true)
                .setDurationUs(TimeUnit.MILLISECONDS.toMicros(chapter.duration))
                .setMediaItem(mediaItem)
                .build(),
            ),
          ).apply { setCanUpdateMediaItems(true) }
        }
      },
    )
    .build()

  private val scope = TestScope()
  private val mediaItemProvider = MediaItemProvider(mockk(), mockk(), mockk(), mockk(), mockk(), mockk())
  private val bookId = BookId(Uuid.random().toString())
  private lateinit var currentBook: Book
  private val sleepTimer = FakeSleepTimer()
  private val positionUpdater = mockk<PositionUpdater>(relaxed = true)
  private val player = ClioPlayer(
    player = internalPlayer,
    repo = mockk {
      coEvery { get(bookId) } answers { currentBook }
      coEvery { updateBook(any(), any()) } just Runs
    },
    currentBookStoreId = mockk {
      every { data } returns flowOf(bookId)
    },
    rewindTimeStore = rewindTimeStore,
    fastForwardTimeStore = fastForwardTimeStore,
    autoRewindAmountStore = autoRewindAmountStore,
    scope = scope,
    mediaItemProvider = mediaItemProvider,
    positionUpdater = positionUpdater,
    volumeGain = mockk(relaxed = true),
    equalizerAudioProcessor = EqualizerAudioProcessor(),
    sleepTimer = sleepTimer,
    analytics = mockk(relaxed = true),
  )

  @Test
  fun `seekToNext does not clip`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 19_999, name = null),
          ChapterMark(startMs = 20_000, endMs = 30_000, name = null),
        ),
        chapter(
          ChapterMark(startMs = 0, endMs = 19_999, name = null),
          ChapterMark(startMs = 20_000, endMs = 30_000, name = null),
        ),
      ),
    )

    fastForwardTimeStore.updateData { 7 }

    player.prepare()
    awaitReady()
    player.shouldHavePosition(0, 0)

    player.seekToNext()
    player.shouldHavePosition(0, 7_000)

    player.seekToNext()
    player.shouldHavePosition(0, 14_000)

    player.seekToNext()
    player.shouldHavePosition(0, 21_000)

    player.seekToNext()
    player.shouldHavePosition(0, 28_000)

    player.seekToNext()
    player.shouldHavePosition(1, 5_000)

    player.seekToNext()
    player.shouldHavePosition(1, 12_000)
  }

  @Test
  fun `seekToPrevious does not clip`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 4_999, name = null),
          ChapterMark(startMs = 5_000, endMs = 12_000, name = null),
        ),
        chapter(
          ChapterMark(startMs = 0, endMs = 4_999, name = null),
          ChapterMark(startMs = 5_000, endMs = 12_001, name = null),
        ),
      ),
    )

    rewindTimeStore.updateData { 5 }

    player.seekTo(1, 12_000)
    player.prepare()
    awaitReady()

    player.shouldHavePosition(1, 11_999)

    player.seekToPrevious()
    player.shouldHavePosition(1, 6_999)

    player.seekToPrevious()
    player.shouldHavePosition(1, 1_999)

    player.seekToPrevious()
    player.shouldHavePosition(0, 1_998)

    player.seekToPrevious()
    player.shouldHavePosition(0, 0)

    player.seekToPrevious()
    player.shouldHavePosition(0, 0)
  }

  @Test
  fun `forceSeekToNext jumps to chapters`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 11_999, name = null),
          ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
        ),
        chapter(
          ChapterMark(startMs = 0, endMs = 11_999, name = null),
          ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
        ),
      ),
    )

    player.prepare()
    awaitReady()
    player.shouldHavePosition(0, 0)

    player.forceSeekToNext()
    player.shouldHavePosition(1, 0)

    player.forceSeekToNext()
    player.shouldHavePosition(2, 0)

    player.forceSeekToNext()
    player.shouldHavePosition(3, 0)

    player.forceSeekToNext()
    player.shouldHavePosition(3, 0)
  }

  @Test
  fun `forceSeekToPrevious jumps to chapters`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 11_999, name = null),
          ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
        ),
        chapter(
          ChapterMark(startMs = 0, endMs = 11_999, name = null),
          ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
        ),
      ),
    )

    player.seekTo(3, 6_000)
    player.prepare()
    awaitReady()
    player.shouldHavePosition(3, 6_000)

    player.forceSeekToPrevious()
    player.shouldHavePosition(3, 0)

    player.forceSeekToPrevious()
    player.shouldHavePosition(2, 0)

    player.forceSeekToPrevious()
    player.shouldHavePosition(1, 0)

    player.forceSeekToPrevious()
    player.shouldHavePosition(0, 0)
  }

  @Test
  fun `forceSeekToPrevious jumps to previous chapter when in the 2s window`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 11_999, name = null),
          ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
        ),
        chapter(
          ChapterMark(startMs = 0, endMs = 11_999, name = null),
          ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
        ),
      ),
    )

    player.seekTo(2, 1_000)
    player.prepare()
    awaitReady()
    player.shouldHavePosition(2, 1_000)

    player.forceSeekToPrevious()
    player.shouldHavePosition(1, 0)

    player.seekTo(1, 1_000)
    player.forceSeekToPrevious()
    player.shouldHavePosition(0, 0)
  }

  @Test
  fun `setBook resumes inside matching chapter mark`() = scope.runTest {
    val chapter = chapter(
      ChapterMark(startMs = 0, endMs = 11_999, name = null),
      ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
    )
    setMediaItems(
      chapters = listOf(chapter),
      currentChapter = chapter,
      positionInChapter = 15_000,
    )

    player.prepare()
    awaitReady()

    player.shouldHavePosition(1, 3_000)
  }

  @Test
  fun `embedded MP3 chapter advances without seeking or switching media items`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 999, name = "First"),
          ChapterMark(startMs = 1_000, endMs = 5_000, name = "Second"),
          extension = "mp3",
        ),
      ),
    )
    player.prepare()
    awaitReady()
    assertEquals(1, player.mediaItemCount)
    assertEquals(MediaItem.ClippingConfiguration.UNSET, internalPlayer.currentMediaItem?.clippingConfiguration)
    assertEquals("First", player.mediaMetadata.title)
    val discontinuities = mutableListOf<Int>()
    internalPlayer.addListener(object : Player.Listener {
      override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
      ) {
        discontinuities += reason
      }
    })

    TestPlayerRunHelper.playUntilPosition(internalPlayer, 0, 2_000)
    runCurrent()

    assertEquals("Second", player.mediaMetadata.title)
    assertTrue(discontinuities.isEmpty())
    coVerify(exactly = 1) { positionUpdater.flushPositionNow() }
  }

  @Test
  fun `MP3 chapter navigation and rewind use embedded positions`() = scope.runTest {
    val mp3 = chapter(
      ChapterMark(startMs = 0, endMs = 11_999, name = "First"),
      ChapterMark(startMs = 12_000, endMs = 20_000, name = "Second"),
      extension = "MP3",
    )
    val other = chapter(ChapterMark(startMs = 0, endMs = 5_000, name = null))
    setMediaItems(listOf(mp3, other), positionInChapter = 15_000)
    player.prepare()
    awaitReady()
    player.shouldHavePosition(0, 15_000)
    assertEquals("Second", player.mediaMetadata.title)

    player.pauseWithRewind(5_000)
    player.shouldHavePosition(0, 12_000)
    player.forceSeekToPrevious()
    player.shouldHavePosition(0, 0)
    player.forceSeekToNext()
    player.shouldHavePosition(0, 12_000)
    player.forceSeekToNext()
    player.shouldHavePosition(1, 0)
    player.forceSeekToPrevious()
    player.shouldHavePosition(0, 12_000)
  }

  @Test
  fun `end of chapter sleep timer pauses inside the same MP3 item`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 999, name = "First"),
          ChapterMark(startMs = 1_000, endMs = 5_000, name = "Second"),
          extension = "mp3",
        ),
      ),
    )
    player.prepare()
    awaitReady()
    sleepTimer.enable(SleepTimerMode.EndOfChapter)

    TestPlayerRunHelper.play(internalPlayer).untilPlayWhenReadyIs(false)

    assertEquals(0, player.currentMediaItemIndex)
    assertEquals("Second", player.mediaMetadata.title)
    assertEquals(SleepTimerState.Disabled, sleepTimer.state.value)
  }

  @Test
  fun `end of chapter sleep timer pauses at start of next chapter mark`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 1_000, name = null),
          ChapterMark(startMs = 1_000, endMs = 2_000, name = null),
        ),
      ),
    )

    player.prepare()
    awaitReady()
    sleepTimer.enable(SleepTimerMode.EndOfChapter)

    TestPlayerRunHelper.play(internalPlayer).untilPlayWhenReadyIs(false)

    player.shouldHavePosition(1, 0)
    assertFalse(player.playWhenReady)
    assertEquals(expected = SleepTimerState.Disabled, actual = sleepTimer.state.value)
  }

  @Test
  fun `end of chapter sleep timer pauses at start of normal file chapter`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(ChapterMark(startMs = 0, endMs = 1_000, name = null)),
        chapter(ChapterMark(startMs = 0, endMs = 1_000, name = null)),
      ),
    )

    player.prepare()
    awaitReady()
    sleepTimer.enable(SleepTimerMode.EndOfChapter)

    TestPlayerRunHelper.play(internalPlayer).untilPlayWhenReadyIs(false)

    player.shouldHavePosition(1, 0)
    assertFalse(player.playWhenReady)
    assertEquals(expected = SleepTimerState.Disabled, actual = sleepTimer.state.value)
  }

  @Test
  fun `auto rewind clamps to current chapter start after pause threshold`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 11_999, name = null),
          ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
        ),
      ),
    )

    autoRewindAmountStore.updateData { 5 }

    player.seekTo(1, 3_000)
    player.prepare()
    awaitReady()
    player.shouldHavePosition(1, 3_000)

    var simulatedTime = 1_000_000L
    player.currentTimeMsProvider = { simulatedTime }
    player.pause()

    player.shouldHavePosition(1, 3_000)

    simulatedTime += 15_000L
    player.play()

    player.shouldHavePosition(1, 0)
  }

  @Test
  fun `auto rewind does not rewind if pause duration is under threshold`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 11_999, name = null),
          ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
        ),
      ),
    )

    autoRewindAmountStore.updateData { 5 }

    player.seekTo(1, 8_000)
    player.prepare()
    awaitReady()
    player.shouldHavePosition(1, 8_000)

    var simulatedTime = 1_000_000L
    player.currentTimeMsProvider = { simulatedTime }
    player.pause()

    simulatedTime += 5_000L
    player.play()

    player.shouldHavePosition(1, 8_000)
  }

  @Test
  fun `auto rewind rewinds by configured amount if pause duration reaches threshold`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 11_999, name = null),
          ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
        ),
      ),
    )

    autoRewindAmountStore.updateData { 5 }

    player.seekTo(1, 8_000)
    player.prepare()
    awaitReady()
    player.shouldHavePosition(1, 8_000)

    var simulatedTime = 1_000_000L
    player.currentTimeMsProvider = { simulatedTime }
    player.pause()

    simulatedTime += 10_000L
    player.play()

    player.shouldHavePosition(1, 3_000)
  }

  @Test
  fun `setBook does not reset position when same book is already active`() = scope.runTest {
    val chapter = chapter(
      ChapterMark(startMs = 0, endMs = 11_999, name = null),
      ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
    )
    setMediaItems(
      chapters = listOf(chapter),
      currentChapter = chapter,
      positionInChapter = 15_000,
    )

    player.prepare()
    awaitReady()
    player.shouldHavePosition(1, 3_000)

    player.seekTo(1, 4_000)
    player.shouldHavePosition(1, 4_000)

    player.setMediaItem(mediaItemProvider.mediaItem(currentBook))
    runCurrent()

    player.shouldHavePosition(1, 4_000)
  }

  private fun TestScope.setMediaItems(
    chapters: List<Chapter>,
    currentChapter: Chapter = chapters.first(),
    positionInChapter: Long = 0,
  ) {
    currentBook = book(chapters, bookId).update {
      it.copy(
        currentChapter = currentChapter.id,
        positionInChapter = positionInChapter,
      )
    }
    player.setMediaItem(mediaItemProvider.mediaItem(currentBook))
    runCurrent()
  }

  @Test
  fun `forceSeekToPrevious jumps to chapter start when outside the 2s window`() = scope.runTest {
    setMediaItems(
      listOf(
        chapter(
          ChapterMark(startMs = 0, endMs = 11_999, name = null),
          ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
        ),
        chapter(
          ChapterMark(startMs = 0, endMs = 11_999, name = null),
          ChapterMark(startMs = 12_000, endMs = 20_000, name = null),
        ),
      ),
    )

    player.seekTo(2, 3_000)
    player.prepare()
    awaitReady()
    player.shouldHavePosition(2, 3_000)

    player.forceSeekToPrevious()
    player.shouldHavePosition(2, 0)

    player.seekTo(2, 1_000)
    player.forceSeekToPrevious()
    player.shouldHavePosition(1, 0)
  }

  private fun chapter(
    vararg marks: ChapterMark,
    extension: String? = null,
  ): Chapter {
    val id = Uuid.random().toString()
    return Chapter(
      id = ChapterId(if (extension == null) id else "file:///$id.$extension"),
      name = "chapter",
      duration = marks.maxOf { it.endMs },
      fileLastModified = Instant.EPOCH,
      markData = marks.map {
        MarkData(it.startMs, it.name ?: "mark ")
      },
      fileSize = 0,
    )
  }

  private fun awaitReady() {
    TestPlayerRunHelper.runUntilPlaybackState(internalPlayer, Player.STATE_READY)
  }

  @IgnorableReturnValue
  private fun Player.shouldHavePosition(
    currentMediaItemIndex: Int,
    currentPosition: Long,
  ): Player {
    scope.advanceUntilIdle()
    assertEquals(expected = currentMediaItemIndex, actual = this.currentMediaItemIndex)
    assertEquals(expected = currentPosition, actual = this.currentPosition)
    return this
  }

  private class FakeSleepTimer : SleepTimer {
    override val state: StateFlow<SleepTimerState>
      get() = stateFlow

    private val stateFlow = MutableStateFlow<SleepTimerState>(SleepTimerState.Disabled)

    override fun enable(mode: SleepTimerMode) {
      stateFlow.value = when (mode) {
        is SleepTimerMode.TimedWithDuration -> SleepTimerState.Enabled.WithDuration(mode.duration)
        SleepTimerMode.TimedWithDefault -> error("TimedWithDefault is not used in these tests")
        SleepTimerMode.EndOfChapter -> SleepTimerState.Enabled.WithEndOfChapter
      }
    }

    override fun disable() {
      stateFlow.value = SleepTimerState.Disabled
    }
  }
}
