package de.clio.core.data.folders

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.datastore.core.DataStore
import de.clio.core.analytics.api.Analytics
import de.clio.core.documentfile.CachedDocumentFile
import de.clio.core.documentfile.CachedDocumentFileFactory
import de.clio.core.logging.api.Logger
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@ContributesBinding(AppScope::class)
public class AudiobookFoldersImpl
internal constructor(
  @RootAudiobookFoldersStore
  private val rootAudioBookFoldersStore: DataStore<Set<@JvmSuppressWildcards Uri>>,
  @SingleFolderAudiobookFoldersStore
  private val singleFolderAudiobookFoldersStore: DataStore<Set<@JvmSuppressWildcards Uri>>,
  @SingleFileAudiobookFoldersStore
  private val singleFileAudiobookFoldersStore: DataStore<Set<@JvmSuppressWildcards Uri>>,
  @AuthorAudiobookFoldersStore
  private val authorAudiobookFoldersStore: DataStore<Set<@JvmSuppressWildcards Uri>>,
  @NestedAudiobookFoldersStore
  private val nestedAudiobookFoldersStore: DataStore<Set<@JvmSuppressWildcards Uri>>,
  private val context: Context,
  private val cachedDocumentFileFactory: CachedDocumentFileFactory,
  private val analytics: Analytics,
  private val persistedUriPermissions: PersistedUriPermissions,
) : AudiobookFolders {

  private val scope = MainScope()
  private val folderUpdates = Mutex()

  public override fun all(): Flow<Map<FolderType, List<DocumentFileWithUri>>> {
    val flows = FolderType.entries
      .map { folderType ->
        dataStore(folderType).data.map { uris ->
          val persistedUris = persistedUriPermissions.persistedUris()
          val documentFiles = uris
            .filter {
              it in persistedUris
            }
            .map { uri ->
              DocumentFileWithUri(
                documentFile = uri.toDocumentFile(folderType),
                uri = uri,
              )
            }
          folderType to documentFiles
        }
      }
    return combine(flows) { entries ->
      val folders = entries.toMap()
      val nestedUris = folders.getValue(FolderType.Nested).mapTo(mutableSetOf()) { it.uri }
      folders.mapValues { (type, sources) ->
        if (type == FolderType.Nested) sources else sources.filterNot { it.uri in nestedUris }
      }
    }
  }

  private fun Uri.toDocumentFile(folderType: FolderType): CachedDocumentFile {
    val uri = when (folderType) {
      FolderType.SingleFile -> this
      FolderType.SingleFolder,
      FolderType.Root,
      FolderType.Author,
      FolderType.Nested,
      -> {
        DocumentsContract.buildDocumentUriUsingTree(
          this,
          DocumentsContract.getTreeDocumentId(this),
        )
      }
    }
    return cachedDocumentFileFactory.create(uri)
  }

  public override suspend fun add(
    uri: Uri,
    type: FolderType,
  ) {
    analytics.event("add_folder", mapOf("type" to type.name))
    try {
      context.contentResolver.takePersistableUriPermission(
        uri,
        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
      )
    } catch (_: SecurityException) {
      Logger.w("Could not release uri permission for $uri")
    }
    folderUpdates.withLock {
      dataStore(type).updateData { it + uri }
      val replacedModes = if (type == FolderType.Nested) FolderType.entries - type else listOf(FolderType.Nested)
      for (mode in replacedModes) {
        dataStore(mode).updateData { it - uri }
      }
    }
  }

  public override fun remove(
    uri: Uri,
    folderType: FolderType,
  ) {
    analytics.event("remove_folder", mapOf("type" to folderType.name))
    try {
      context.contentResolver.releasePersistableUriPermission(
        uri,
        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
      )
    } catch (_: SecurityException) {
      Logger.w("Could not release uri permission for $uri")
    }
    scope.launch {
      dataStore(folderType).updateData { folders ->
        folders - uri
      }
    }
  }

  private fun dataStore(type: FolderType): DataStore<Set<Uri>> {
    return when (type) {
      FolderType.SingleFile -> singleFileAudiobookFoldersStore
      FolderType.SingleFolder -> singleFolderAudiobookFoldersStore
      FolderType.Root -> rootAudioBookFoldersStore
      FolderType.Author -> authorAudiobookFoldersStore
      FolderType.Nested -> nestedAudiobookFoldersStore
    }
  }

  public override suspend fun hasAnyFolders(): Boolean {
    return FolderType.entries.any {
      dataStore(it).data.first().isNotEmpty()
    }
  }
}
