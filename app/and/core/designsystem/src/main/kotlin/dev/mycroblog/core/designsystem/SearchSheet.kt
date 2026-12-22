package dev.mycroblog.core.designsystem

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * A sheet that finds one of many choices by typing. [find] answers the choices for what was typed, [none] says that
 * there are none, and [header] stays above them.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T : Any> SearchSheet(
    label: String,
    none: String,
    find: (String) -> List<T>,
    onClose: () -> Unit,
    key: (T) -> Any = { it },
    header: (@Composable () -> Unit)? = null,
    row: @Composable (T) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val found = remember(query, find) { find(query) }
    ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        header?.invoke()
        OutlinedTextField(
            query,
            { query = it },
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            singleLine = true,
            leadingIcon = { Icon(Icons.Outlined.Search, null) },
            label = { Text(label) },
        )
        LazyColumn(Modifier.fillMaxWidth().heightIn(min = 320.dp)) {
            items(found, key = key) { row(it) }
            if (found.isEmpty()) item { Text(none, Modifier.padding(16.dp)) }
        }
    }
}
