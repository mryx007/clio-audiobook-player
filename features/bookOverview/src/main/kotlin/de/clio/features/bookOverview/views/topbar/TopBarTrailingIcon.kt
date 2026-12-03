package de.clio.features.bookOverview.views.topbar

import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import de.clio.core.ui.icons.ClioIcons
import de.clio.features.bookOverview.views.BookFolderIcon
import de.clio.features.bookOverview.views.GridColumnsIcon
import de.clio.features.bookOverview.views.SettingsIcon
import de.clio.core.strings.R as StringsR

@Composable
internal fun TopBarTrailingIcon(
  showAddBookHint: Boolean,
  showFolderPickerIcon: Boolean,
  showGridColumnsIcon: Boolean,
  gridColumnCount: Int,
  onGridColumnCountChange: (Int) -> Unit,
  onBookFolderClick: () -> Unit,
  onSettingsClick: () -> Unit,
  onBrowseFolders: (() -> Unit)? = null,
) {
  Row(verticalAlignment = Alignment.CenterVertically) {
    if (showGridColumnsIcon) {
      GridColumnsIcon(
        gridColumnCount = gridColumnCount,
        onGridColumnCountChange = onGridColumnCountChange,
      )
    }
    if (showFolderPickerIcon) {
      BookFolderIcon(withHint = showAddBookHint, onClick = onBookFolderClick)
    }
    if (onBrowseFolders != null) {
      IconButton(onClick = onBrowseFolders) {
        Icon(ClioIcons.Folder, stringResource(StringsR.string.library_folders_browse))
      }
    }
    SettingsIcon(onSettingsClick)
  }
}
