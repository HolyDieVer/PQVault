package org.pqvault.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/** Public guidance only: readiness in the UI never authorizes native keys. */
@Composable
internal fun PqcVaultControls() {
    Column(Modifier.testTag("pqc-vault-controls"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Постквантове шифрування даних", style = MaterialTheme.typography.titleMedium)
        Text("Для відкриття копії потрібен відповідний ключ на цьому пристрої.", style = MaterialTheme.typography.bodySmall)
        Text("Втрата ключа означає втрату доступу до бази та її копій.", style = MaterialTheme.typography.bodySmall)
        Text("Після збереження скопіюйте файл .pqv у вибране вами місце.", style = MaterialTheme.typography.bodySmall)
    }
}
