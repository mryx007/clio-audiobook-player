package de.clio.core.data.folders

import dev.zacsweers.metro.Qualifier

@Qualifier
internal annotation class RootAudiobookFoldersStore

@Qualifier
internal annotation class SingleFolderAudiobookFoldersStore

@Qualifier
internal annotation class SingleFileAudiobookFoldersStore

@Qualifier
internal annotation class AuthorAudiobookFoldersStore

@Qualifier
internal annotation class NestedAudiobookFoldersStore
