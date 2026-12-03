package de.clio.features.folderPicker.selectType

import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.molecule.RecompositionMode
import app.cash.molecule.launchMolecule
import app.cash.turbine.test
import de.clio.core.common.DispatcherProvider
import de.clio.core.data.folders.AudiobookFolders
import de.clio.core.data.folders.FolderType
import de.clio.core.documentfile.FileBasedDocumentFactory
import de.clio.navigation.Destination
import de.clio.navigation.Navigator
import de.clio.navigation.Origin
import io.mockk.coVerifyOrder
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class SelectFolderTypeViewModelTest {

  @get:Rule
  val temporaryFolder = TemporaryFolder()

  @Test
  fun test() = runTest {
    val audiobookFolder = temporaryFolder.newFolder("audiobooks")
    with(temporaryFolder) {
      newFile("audiobooks/FirstBook.mp3")
      newFolder("audiobooks/SecondBook")
      newFile("audiobooks/SecondBook/1.mp3")
      newFile("audiobooks/SecondBook/2.mp3")
    }
    val viewModel = SelectFolderTypeViewModel(
      dispatcherProvider = DispatcherProvider(coroutineContext, coroutineContext, coroutineContext),
      audiobookFolders = mockk(),
      navigator = mockk(),
      documentFileFactory = FileBasedDocumentFactory,
      uri = audiobookFolder.toUri(),
      documentFile = DocumentFile.fromFile(audiobookFolder),
      origin = Origin.Default,
    )
    viewModel.setFolderMode(FolderMode.Audiobooks)

    backgroundScope.launchMolecule(RecompositionMode.Immediate) {
      viewModel.viewState()
    }.test {
      suspend fun expectItem(
        folderMode: FolderMode,
        vararg expectedBooks: SelectFolderTypeViewState.Book,
      ) {
        with(awaitItem()) {
          assertEquals(
            expected = expectedBooks.toList().sortedBy { it.name },
            actual = this.books.sortedBy { it.name },
          )
          assertEquals(expected = folderMode, actual = this.selectedFolderMode)
        }
      }
      expectItem(FolderMode.Audiobooks)

      expectItem(
        FolderMode.Audiobooks,
        SelectFolderTypeViewState.Book("FirstBook", 1),
        SelectFolderTypeViewState.Book("SecondBook", 2),
      )

      viewModel.setFolderMode(FolderMode.SingleBook)

      expectItem(
        FolderMode.SingleBook,
        SelectFolderTypeViewState.Book("FirstBook", 1),
        SelectFolderTypeViewState.Book("SecondBook", 2),
      )

      expectItem(
        FolderMode.SingleBook,
        SelectFolderTypeViewState.Book("audiobooks", 3),
      )
    }
  }

  @Test
  fun `nested preview uses the same book boundaries as the registered import mode`() = runTest {
    val root = temporaryFolder.newFolder("Library")
    temporaryFolder.newFolder("Library", "Genre", "Author", "Series", "Deep Book")
    temporaryFolder.newFolder("Library", "Short Book")
    temporaryFolder.newFile("Library/Genre/Author/Series/Deep Book/1.mp3")
    temporaryFolder.newFile("Library/Genre/Author/Series/Deep Book/2.mp3")
    temporaryFolder.newFile("Library/Short Book/1.mp3")
    val folders = mockk<AudiobookFolders>(relaxed = true)
    val navigator = mockk<Navigator>(relaxed = true)
    val viewModel = SelectFolderTypeViewModel(
      dispatcherProvider = DispatcherProvider(coroutineContext, coroutineContext, coroutineContext),
      audiobookFolders = folders,
      navigator = navigator,
      documentFileFactory = FileBasedDocumentFactory,
      uri = root.toUri(),
      documentFile = DocumentFile.fromFile(root),
      origin = Origin.Default,
    )
    viewModel.setFolderMode(FolderMode.Nested)

    backgroundScope.launchMolecule(RecompositionMode.Immediate) { viewModel.viewState() }.test {
      assertTrue(awaitItem().loading)
      val preview = awaitItem()
      assertTrue(preview.addButtonVisible)
      assertEquals(
        listOf(SelectFolderTypeViewState.Book("Deep Book", 2), SelectFolderTypeViewState.Book("Short Book", 1)),
        preview.books.sortedBy { it.name },
      )
      cancelAndIgnoreRemainingEvents()
    }

    viewModel.add()
    coVerifyOrder {
      folders.add(root.toUri(), FolderType.Nested)
      navigator.setRoot(Destination.BookOverview)
    }
  }
}
