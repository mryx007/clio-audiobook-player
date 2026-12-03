package de.clio.features.bookOverview.views

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavEntry
import coil.compose.AsyncImage
import de.clio.core.common.rootGraphAs
import de.clio.core.data.Book
import de.clio.core.data.folders.AudiobookCollection
import de.clio.core.data.repo.BookRepository
import de.clio.core.scanner.MediaScanTrigger
import de.clio.core.ui.icons.ClioIcons
import de.clio.navigation.Destination
import de.clio.navigation.NavEntryProvider
import de.clio.navigation.Navigator
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.IntoSet
import dev.zacsweers.metro.Provides
import de.clio.core.strings.R as StringsR

@ContributesTo(AppScope::class)
interface LibraryFoldersGraph {
  val libraryFoldersScanner: MediaScanTrigger
  val libraryFoldersRepository: BookRepository
  val libraryFoldersNavigator: Navigator

  @Provides
  @IntoSet
  fun libraryFoldersNavEntryProvider(): NavEntryProvider<*> = NavEntryProvider<Destination.LibraryFolders> { key ->
    NavEntry(key) { LibraryFolders(key.path) }
  }
}

@Composable
private fun LibraryFolders(path: List<String>) {
  val graph = rootGraphAs<LibraryFoldersGraph>()
  val scanner = graph.libraryFoldersScanner
  val navigator = graph.libraryFoldersNavigator
  val roots by scanner.collections.collectAsState()
  val isScanning by scanner.scannerActive.collectAsState(initial = roots.isEmpty())
  val allBooks by remember(graph) { graph.libraryFoldersRepository.flow() }.collectAsState(initial = emptyList())
  LaunchedEffect(scanner) {
    if (scanner.collections.value.isEmpty()) scanner.scan()
  }

  val collection = remember(roots, path) { roots.collectionAt(path) }
  val folders = remember(roots, collection, path) {
    val children = if (path.isEmpty()) roots else collection?.collections.orEmpty()
    children.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
  }
  val books = remember(collection, allBooks) {
    val bookIds = collection?.books.orEmpty().toSet()
    allBooks.filter { it.id in bookIds }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.content.name })
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          Text(
            text = collection?.name ?: stringResource(StringsR.string.library_folders_title),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        },
        navigationIcon = {
          IconButton(onClick = navigator::goBack) {
            Icon(ClioIcons.ArrowBack, stringResource(StringsR.string.common_action_back))
          }
        },
      )
    },
  ) { padding ->
    if (folders.isEmpty() && books.isEmpty()) {
      Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
        if (isScanning) {
          CircularProgressIndicator()
        } else {
          Text(stringResource(StringsR.string.folder_type_book_example_empty))
        }
      }
    } else {
      LazyColumn(contentPadding = padding) {
        items(folders, key = { "folder:${it.uri}" }) { folder ->
          CollectionRow(folder, onClick = { navigator.goTo(Destination.LibraryFolders(path + folder.uri.toString())) })
        }
        items(books, key = { "book:${it.id.value}" }) { book ->
          CollectionBookRow(book, onClick = { navigator.goTo(Destination.Playback(book.id)) })
        }
      }
    }
  }
}

private fun List<AudiobookCollection>.collectionAt(path: List<String>): AudiobookCollection? {
  var children = this
  var collection: AudiobookCollection? = null
  for (uri in path) {
    collection = children.firstOrNull { it.uri.toString() == uri } ?: return null
    children = collection.collections
  }
  return collection
}

@Composable
private fun CollectionRow(
  collection: AudiobookCollection,
  onClick: () -> Unit,
) {
  ListItem(
    modifier = Modifier.clickable(onClick = onClick),
    leadingContent = { CoverThumbnail(collection.cover, ClioIcons.Folder) },
    trailingContent = { Icon(ClioIcons.ChevronRight, contentDescription = null) },
  ) { Text(collection.name) }
}

@Composable
private fun CollectionBookRow(
  book: Book,
  onClick: () -> Unit,
) {
  ListItem(
    modifier = Modifier.clickable(onClick = onClick),
    supportingContent = book.content.author?.let { author -> { Text(author) } },
    leadingContent = { CoverThumbnail(book.content.coverUrl, ClioIcons.AudioFile) },
  ) { Text(book.content.name) }
}

@Composable
private fun CoverThumbnail(
  cover: Any?,
  icon: ImageVector,
) {
  Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
    Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    if (cover != null) {
      AsyncImage(
        model = cover,
        contentDescription = null,
        modifier = Modifier.fillMaxSize().clip(MaterialTheme.shapes.small),
        contentScale = ContentScale.Crop,
      )
    }
  }
}
