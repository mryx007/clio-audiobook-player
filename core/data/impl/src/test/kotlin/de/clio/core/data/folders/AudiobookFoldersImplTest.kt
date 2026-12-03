package de.clio.core.data.folders

import android.net.Uri
import android.provider.DocumentsContract
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.clio.core.analytics.api.Analytics
import de.clio.core.data.repo.internals.MemoryDataStore
import de.clio.core.documentfile.FileBasedDocumentFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals

@RunWith(AndroidJUnit4::class)
class AudiobookFoldersImplTest {

  @Test
  fun `adding a folder as nested replaces its previous mode and can be switched back`() = runTest {
    val selected = DocumentsContract.buildTreeDocumentUri("test", "Library")
    val other = DocumentsContract.buildTreeDocumentUri("test", "Other")
    val root = MemoryDataStore(setOf(selected, other))
    val author = MemoryDataStore(setOf(selected))
    val nested = MemoryDataStore(emptySet<Uri>())
    val folders = AudiobookFoldersImpl(
      rootAudioBookFoldersStore = root,
      singleFolderAudiobookFoldersStore = MemoryDataStore(emptySet()),
      singleFileAudiobookFoldersStore = MemoryDataStore(emptySet()),
      authorAudiobookFoldersStore = author,
      nestedAudiobookFoldersStore = nested,
      context = ApplicationProvider.getApplicationContext(),
      cachedDocumentFileFactory = FileBasedDocumentFactory,
      analytics = object : Analytics {
        override fun screenView(screenName: String) = Unit
        override fun event(
          name: String,
          params: Map<String, String>,
        ) = Unit
      },
      persistedUriPermissions = object : PersistedUriPermissions {
        override fun persistedUris() = setOf(selected, other)
      },
    )

    folders.add(selected, FolderType.Nested)
    assertEquals(setOf(other), root.data.first())
    assertEquals(emptySet(), author.data.first())
    assertEquals(setOf(selected), nested.data.first())

    folders.add(selected, FolderType.Author)
    assertEquals(setOf(other), root.data.first())
    assertEquals(setOf(selected), author.data.first())
    assertEquals(emptySet(), nested.data.first())
  }
}
