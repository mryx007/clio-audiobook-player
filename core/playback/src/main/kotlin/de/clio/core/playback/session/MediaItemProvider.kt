package de.clio.core.playback.session

import android.app.Application
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaItem.ClippingConfiguration
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import de.clio.core.data.Book
import de.clio.core.data.BookComparator
import de.clio.core.data.BookContent
import de.clio.core.data.BookId
import de.clio.core.data.Chapter
import de.clio.core.data.ChapterId
import de.clio.core.data.durationMs
import de.clio.core.data.repo.BookContentRepo
import de.clio.core.data.repo.BookRepository
import de.clio.core.data.repo.ChapterRepo
import de.clio.core.data.store.CurrentBookStore
import de.clio.core.data.toUri
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import de.clio.core.strings.R as StringsR

@Inject
class MediaItemProvider(
  private val bookRepository: BookRepository,
  private val application: Application,
  private val chapterRepo: ChapterRepo,
  private val contentRepo: BookContentRepo,
  private val imageFileProvider: ImageFileProvider,
  @CurrentBookStore
  private val currentBookStoreId: DataStore<BookId?>,
) {

  fun root(): MediaItem = MediaItem(
    title = application.getString(StringsR.string.media_session_library_root),
    browsable = true,
    isPlayable = false,
    mediaId = MediaId.Root,
    mediaType = MediaType.AudioBookRoot,
  )

  suspend fun recent(): MediaItem? = MediaItem(
    title = application.getString(StringsR.string.media_session_library_recent),
    browsable = true,
    isPlayable = false,
    mediaId = MediaId.Recent,
    mediaType = MediaType.AudioBook,
  ).takeIf { currentBookStoreId.data.first() != null }

  suspend fun item(id: String): MediaItem? {
    val mediaId = id.toMediaIdOrNull() ?: return null
    return when (mediaId) {
      MediaId.Root -> root()
      is MediaId.Book -> {
        bookRepository.get(mediaId.id)?.let(::mediaItem)
      }
      is MediaId.Chapter -> {
        val content = contentRepo.get(mediaId.bookId) ?: return null
        chapterRepo.get(mediaId.chapterId)?.let {
          mediaItem(it, content)
        }
      }
      is MediaId.ChapterMark -> {
        val content = contentRepo.get(mediaId.bookId) ?: return null
        val chapter = chapterRepo.get(mediaId.chapterId) ?: return null
        val mark = chapter.chapterMarks.getOrNull(mediaId.markIndex) ?: return null
        mediaItem(
          playbackItem = PlaybackItem(
            index = 0,
            bookId = mediaId.bookId,
            chapter = chapter,
            markIndex = mediaId.markIndex,
            mark = mark,
          ),
          content = content,
        )
      }
      MediaId.Recent -> recent()
    }
  }

  fun mediaItemsWithStartPosition(book: Book): MediaItemsWithStartPosition {
    return MediaItemsWithStartPosition(
      listOf(mediaItem(book)),
      C.INDEX_UNSET,
      C.TIME_UNSET,
    )
  }

  suspend fun mediaItemsWithStartPosition(id: String): MediaItemsWithStartPosition? {
    return when (val mediaId = id.toMediaIdOrNull()) {
      is MediaId.Book -> {
        val book = bookRepository.get(mediaId.id) ?: return null
        mediaItemsWithStartPosition(book)
      }
      is MediaId.Chapter, is MediaId.ChapterMark, MediaId.Root, MediaId.Recent, null -> null
    }
  }

  suspend fun chapters(bookId: BookId): List<MediaItem>? {
    val book = bookRepository.get(bookId) ?: return null
    return book.playbackItems().map { mediaItem(it, book.content) }
  }

  internal suspend fun playerItems(book: Book): List<PlaybackItem> {
    val continuousChapters = mutableSetOf<ChapterId>()
    for (chapter in book.chapters) {
      if (chapter.chapterMarks.size > 1 && chapter.id.toUri().isMp3()) {
        continuousChapters += chapter.id
      }
    }
    return book.playbackItems(continuousChapters)
  }

  private suspend fun Uri.isMp3(): Boolean {
    if (lastPathSegment?.endsWith(".mp3", ignoreCase = true) == true) return true
    if (scheme != "content") return false
    return withContext(Dispatchers.IO) {
      try {
        when (application.contentResolver.getType(this@isMp3)) {
          "audio/mpeg", "audio/mp3", "audio/x-mp3" -> true
          else -> false
        }
      } catch (_: SecurityException) {
        false
      }
    }
  }

  suspend fun children(id: String): List<MediaItem>? {
    val mediaId = id.toMediaIdOrNull() ?: return null
    return when (mediaId) {
      MediaId.Root -> {
        bookRepository.all()
          .sortedWith(BookComparator.ByLastPlayed)
          .map { book ->
            mediaItem(book)
          }
      }
      is MediaId.Book -> chapters(mediaId.id)
      is MediaId.Chapter, is MediaId.ChapterMark -> null
      MediaId.Recent -> {
        val bookId = currentBookStoreId.data.first() ?: return null
        val book = bookRepository.get(bookId) ?: return null
        listOf(mediaItem(book))
      }
    }
  }

  fun mediaItem(book: Book): MediaItem = MediaItem(
    title = book.content.name,
    mediaId = MediaId.Book(book.id),
    browsable = false,
    isPlayable = true,
    imageUri = book.content.cover?.toProvidedUri(),
    mediaType = MediaType.AudioBook,
  )

  private fun mediaItem(
    chapter: Chapter,
    content: BookContent,
  ) = MediaItem(
    title = chapter.name ?: chapter.id.value,
    mediaId = MediaId.Chapter(bookId = content.id, chapterId = chapter.id),
    browsable = false,
    isPlayable = true,
    sourceUri = chapter.id.toUri(),
    imageUri = content.cover?.toProvidedUri(),
    artist = content.author,
    mediaType = MediaType.AudioBookChapter,
  )

  internal fun mediaItem(
    playbackItem: PlaybackItem,
    content: BookContent,
  ): MediaItem {
    val chapter = playbackItem.chapter
    val mark = playbackItem.mark
    val clipping = if (playbackItem.continuous) {
      ClippingConfiguration.UNSET
    } else {
      ClippingConfiguration.Builder()
        .setStartPositionMs(mark.startMs)
        .setEndPositionMs(mark.endMs)
        .build()
    }
    val item = MediaItem(
      title = chapter.playbackTitle(mark),
      mediaId = playbackItem.mediaId,
      browsable = false,
      isPlayable = true,
      sourceUri = chapter.id.toUri(),
      imageUri = content.cover?.toProvidedUri(),
      artist = content.author,
      durationMs = if (playbackItem.continuous) chapter.duration else mark.durationMs,
      clippingConfiguration = clipping,
      mediaType = MediaType.AudioBookChapter,
    )
    return if (playbackItem.continuous) item.buildUpon().setTag(chapter).build() else item
  }

  private fun File.toProvidedUri(): Uri = imageFileProvider.uri(this)
}
