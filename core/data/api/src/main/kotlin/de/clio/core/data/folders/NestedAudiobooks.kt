package de.clio.core.data.folders

import android.net.Uri
import de.clio.core.data.BookId
import de.clio.core.data.isAudioFile
import de.clio.core.data.isImageFile
import de.clio.core.documentfile.CachedDocumentFile
import de.clio.core.documentfile.nameWithoutExtension

public data class AudiobookCollection(
  val uri: Uri,
  val name: String,
  val cover: Uri?,
  val collections: List<AudiobookCollection>,
  val books: List<BookId>,
)

public data class NestedAudiobooks(
  val collection: AudiobookCollection?,
  val books: List<DiscoveredAudiobook>,
)

public data class DiscoveredAudiobook(
  val file: CachedDocumentFile,
  val trackCount: Int,
)

private sealed interface DiscoveredFolder {
  data class Book(val id: BookId) : DiscoveredFolder
  data class Collection(val value: AudiobookCollection) : DiscoveredFolder
}

public fun CachedDocumentFile.findNestedAudiobooks(): NestedAudiobooks {
  val books = mutableListOf<DiscoveredAudiobook>()

  fun visit(
    folder: CachedDocumentFile,
    isRoot: Boolean = false,
  ): DiscoveredFolder? {
    val children = folder.children
    val groups = mutableListOf<AudiobookCollection>()
    val bookIds = mutableListOf<BookId>()
    val tracks = children.filter { it.isAudioFile() }

    for (subfolder in children.filter { it.isDirectory }) {
      when (val discovered = visit(subfolder)) {
        is DiscoveredFolder.Collection -> groups += discovered.value
        is DiscoveredFolder.Book -> bookIds += discovered.id
        null -> Unit
      }
    }

    if (!isRoot && groups.isEmpty() && bookIds.isEmpty()) {
      if (tracks.isEmpty()) return null
      books += DiscoveredAudiobook(folder, tracks.size)
      return DiscoveredFolder.Book(BookId(folder.uri))
    }

    for (track in tracks) {
      books += DiscoveredAudiobook(track, 1)
      bookIds += BookId(track.uri)
    }
    if (groups.isEmpty() && bookIds.isEmpty()) return null

    val cover = children.firstOrNull {
      it.isImageFile() && it.nameWithoutExtension().equals("folder", ignoreCase = true)
    }
    return DiscoveredFolder.Collection(
      AudiobookCollection(folder.uri, folder.nameWithoutExtension(), cover?.uri, groups, bookIds),
    )
  }

  val collection = (visit(this, isRoot = true) as? DiscoveredFolder.Collection)?.value
  return NestedAudiobooks(collection, books)
}
