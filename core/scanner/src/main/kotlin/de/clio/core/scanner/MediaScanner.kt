package de.clio.core.scanner

import de.clio.core.data.BookId
import de.clio.core.data.folders.AudiobookCollection
import de.clio.core.data.folders.FolderType
import de.clio.core.data.folders.findNestedAudiobooks
import de.clio.core.data.isAudioFile
import de.clio.core.data.repo.BookContentRepo
import de.clio.core.documentfile.CachedDocumentFile
import de.clio.core.documentfile.walk
import de.clio.core.logging.api.Logger
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

@Inject
internal class MediaScanner(
  private val contentRepo: BookContentRepo,
  private val chapterParser: ChapterParser,
  private val bookParser: BookParser,
  private val deviceHasPermissionBug: DeviceHasStoragePermissionBug,
) {

  suspend fun scan(folders: Map<FolderType, List<CachedDocumentFile>>): List<AudiobookCollection>? {
    val nestedImports = folders[FolderType.Nested].orEmpty().map { it.findNestedAudiobooks() }
    val files = folders.flatMap { (folderType, files) ->
      when (folderType) {
        FolderType.SingleFile, FolderType.SingleFolder -> {
          files
        }
        FolderType.Root -> {
          files.flatMap { file ->
            file.children
          }
        }
        FolderType.Author -> {
          files.flatMap { folder ->
            folder.children.flatMap { author ->
              if (author.isFile) {
                listOf(author)
              } else {
                author.children
              }
            }
          }
        }
        FolderType.Nested -> nestedImports.flatMap { library -> library.books.map { it.file } }
      }
    }.distinctBy { it.uri }

    val probeFile = folders.values.flatten().findProbeFile()
    if (probeFile != null) {
      if (deviceHasPermissionBug.checkForBugAndSet(probeFile)) {
        Logger.w("Device has permission bug, aborting scan! Probed $probeFile")
        return null
      }
    }

    contentRepo.setAllInactiveExcept(files.map { BookId(it.uri) })

    val concurrency = (Runtime.getRuntime().availableProcessors() * 2).coerceIn(4, 16)
    val semaphore = Semaphore(concurrency)
    coroutineScope {
      files
        .map { file ->
          async(Dispatchers.IO) {
            semaphore.withPermit {
              scan(file)
            }
          }
        }
        .awaitAll()
    }
    return nestedImports.mapNotNull { it.collection }
  }

  private fun List<CachedDocumentFile>.findProbeFile(): CachedDocumentFile? {
    return asSequence().flatMap { it.walk() }
      .firstOrNull { child ->
        child.isAudioFile() && child.uri.authority == "com.android.externalstorage.documents"
      }
  }

  private suspend fun scan(file: CachedDocumentFile) {
    val parseResult = chapterParser.parse(file)
    val chapters = parseResult.chapters
    if (chapters.isEmpty()) return

    val content = bookParser.parseAndStore(chapters, file, parseResult.firstChapterMetadata)

    val chapterIds = chapters.map { it.id }
    val currentChapterGone = content.currentChapter !in chapterIds
    val currentChapter = if (currentChapterGone) chapterIds.first() else content.currentChapter
    val positionInChapter = if (currentChapterGone) 0 else content.positionInChapter
    val updated = content.copy(
      chapters = chapterIds,
      currentChapter = currentChapter,
      positionInChapter = positionInChapter,
      isActive = true,
    )
    if (content != updated) {
      validateIntegrity(updated, chapters)
      contentRepo.put(updated)
    }
  }
}
