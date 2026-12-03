package de.clio.core.playback.session

import androidx.media3.common.MediaItem
import de.clio.core.data.Book
import de.clio.core.data.BookId
import de.clio.core.data.Chapter
import de.clio.core.data.ChapterId
import de.clio.core.data.ChapterMark
import de.clio.core.data.durationMs
import de.clio.core.data.markForPosition

internal data class PlaybackItem(
  val index: Int,
  val bookId: BookId,
  val chapter: Chapter,
  val markIndex: Int,
  val mark: ChapterMark,
  val continuous: Boolean = false,
) {
  val mediaId: MediaId
    get() = if (continuous) {
      MediaId.Chapter(bookId, chapter.id)
    } else {
      MediaId.ChapterMark(bookId, chapter.id, markIndex, mark.startMs, mark.endMs)
    }
}

internal fun Book.playbackItems(continuousChapters: Set<ChapterId> = emptySet()): List<PlaybackItem> {
  var index = 0
  return chapters.flatMap { chapter ->
    val continuous = chapter.id in continuousChapters
    val marks = if (continuous) chapter.chapterMarks.take(1) else chapter.chapterMarks
    marks.mapIndexed { markIndex, mark ->
      PlaybackItem(
        index = index++,
        bookId = id,
        chapter = chapter,
        markIndex = markIndex,
        mark = mark,
        continuous = continuous,
      )
    }
  }
}

internal fun List<PlaybackItem>.itemForPosition(
  chapterId: ChapterId,
  positionInChapterMs: Long,
): PlaybackItem? {
  val firstItem = firstOrNull { it.chapter.id == chapterId } ?: return null
  if (firstItem.continuous) return firstItem
  val mark = firstItem.chapter.markForPosition(positionInChapterMs)
  return firstOrNull {
    it.chapter.id == chapterId && it.mark == mark
  }
}

internal val MediaId.bookId: BookId?
  get() = when (this) {
    is MediaId.Book -> id
    is MediaId.Chapter -> bookId
    is MediaId.ChapterMark -> bookId
    MediaId.Recent,
    MediaId.Root,
    -> null
  }

internal val MediaId.realChapterId: ChapterId?
  get() = when (this) {
    is MediaId.Chapter -> chapterId
    is MediaId.ChapterMark -> chapterId
    is MediaId.Book,
    MediaId.Recent,
    MediaId.Root,
    -> null
  }

internal fun MediaId.positionInChapter(positionInCurrentMediaItemMs: Long): Long? {
  return when (this) {
    is MediaId.Chapter -> positionInCurrentMediaItemMs
    is MediaId.ChapterMark -> startMs + positionInCurrentMediaItemMs
    is MediaId.Book,
    MediaId.Recent,
    MediaId.Root,
    -> null
  }
}

internal fun PlaybackItem.positionInMediaItem(positionInChapterMs: Long): Long {
  if (continuous) return positionInChapterMs.coerceIn(0L, (chapter.duration - 1).coerceAtLeast(0L))
  return (positionInChapterMs - mark.startMs).coerceIn(0L, mark.durationMs)
}

internal val MediaItem.embeddedChapter: Chapter?
  get() = localConfiguration?.tag as? Chapter

internal fun Chapter.playbackTitle(mark: ChapterMark): String = mark.name ?: name ?: id.value
