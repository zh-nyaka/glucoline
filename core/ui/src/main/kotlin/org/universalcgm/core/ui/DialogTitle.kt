package org.universalcgm.core.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource

/** A dialog title with the ✕ close button on the right. */
@Composable
fun DialogTitle(title: String, onClose: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, modifier = Modifier.weight(1f))
        IconButton(onClick = onClose) {
            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.dialog_close))
        }
    }
}

/** Tabs inside a dialog (e.g. Еда | Алкоголь, owner request 2026-11-27). */
@Composable
fun DialogTabs(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    TabRow(selectedTabIndex = selected) {
        labels.forEachIndexed { i, label ->
            Tab(selected = selected == i, onClick = { onSelect(i) }, text = { Text(label, maxLines = 1) })
        }
    }
}
