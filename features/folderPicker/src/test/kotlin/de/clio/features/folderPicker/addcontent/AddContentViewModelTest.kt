package de.clio.features.folderPicker.addcontent

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.clio.core.data.folders.AudiobookFolders
import de.clio.core.data.folders.FolderType
import de.clio.features.folderPicker.folderPicker.FileTypeSelection
import de.clio.navigation.Destination
import de.clio.navigation.Navigator
import de.clio.navigation.Origin
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AddContentViewModelTest {

  private val audiobookFolders = mockk<AudiobookFolders>(relaxed = true)
  private val navigator = mockk<Navigator>(relaxed = true)

  @Test
  fun `add folder navigates to SelectFolderType on onboarding`() = runTest {
    val viewModel = AddContentViewModel(audiobookFolders, navigator, Origin.Onboarding)
    val uri = mockk<Uri>()
    viewModel.add(uri, FileTypeSelection.Folder)

    verify { navigator.goTo(Destination.SelectFolderType(uri, Origin.Onboarding)) }
  }

  @Test
  fun `add folder navigates to SelectFolderType on default origin`() = runTest {
    val viewModel = AddContentViewModel(audiobookFolders, navigator, Origin.Default)
    val uri = mockk<Uri>()
    viewModel.add(uri, FileTypeSelection.Folder)

    verify { navigator.goTo(Destination.SelectFolderType(uri, Origin.Default)) }
  }

  @Test
  fun `add file uses FolderType SingleFile`() = runTest {
    val viewModel = AddContentViewModel(audiobookFolders, navigator, Origin.Onboarding)
    val uri = mockk<Uri>()
    viewModel.add(uri, FileTypeSelection.File)

    coVerify { audiobookFolders.add(uri, FolderType.SingleFile) }
    verify { navigator.goTo(Destination.OnboardingBatteryOptimization) }
  }
}
