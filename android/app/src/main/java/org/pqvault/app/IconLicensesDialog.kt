package org.pqvault.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Composable
internal fun IconLicensesDialog(onClose: () -> Unit) {
    val resources = LocalContext.current.resources
    val text = remember(resources) { resources.openRawResource(R.raw.pq_icon_licenses).bufferedReader().use { it.readText() } }
    AlertDialog(onDismissRequest = onClose, modifier = Modifier.enterMotion(Unit), title = { Text("Ліцензії значків") },
        text = { Text(text, style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = onClose, modifier = Modifier.heightIn(min = 48.dp)) { Text("Закрити") } })
}
