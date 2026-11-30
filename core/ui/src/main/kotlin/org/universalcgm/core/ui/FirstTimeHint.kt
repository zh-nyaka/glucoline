package org.universalcgm.core.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/**
 * First-run hints (owner request 2026-11-30): one card per page explaining what the page
 * is for and how to read it. «Понятно» hides it for good; Настройки → «Показать подсказки
 * снова» brings every card back ([FirstTimeHints.resetAll]).
 */
object FirstTimeHints {
    private const val PREFS = "first_time_hints"

    fun isSeen(context: Context, id: String): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(id, false)

    fun markSeen(context: Context, id: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(id, true).apply()
    }

    fun resetAll(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }
}

@Composable
fun FirstTimeHint(
    id: String,
    text: String,
    modifier: Modifier = Modifier,
    title: String? = null,
    extra: @Composable () -> Unit = {},
) {
    val context = LocalContext.current
    var visible by remember(id) { mutableStateOf(!FirstTimeHints.isSeen(context, id)) }
    if (!visible) return
    Card(
        modifier.fillMaxWidth().padding(vertical = 4.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            title?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
            Text(text, style = MaterialTheme.typography.bodyMedium)
            extra()
            TextButton(
                onClick = {
                    FirstTimeHints.markSeen(context, id)
                    visible = false
                },
                modifier = Modifier.align(Alignment.End),
            ) { Text(stringResource(R.string.hint_got_it)) }
        }
    }
}
