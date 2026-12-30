package ai.skydive.agent.ui

import ai.skydive.agent.capabilities.ContactsAndCommsHub
import ai.skydive.agent.capabilities.ImportantContacts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
internal fun ImportantContactsCard() {
    val context = LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    var entries by remember { mutableStateOf(ContactsAndCommsHub.listAliases(context)) }
    var alias by remember { mutableStateOf("") }
    var digits by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf<ImportantContacts.Draft?>(null) }
    var removing by remember { mutableStateOf<String?>(null) }
    Surface(shape=MaterialTheme.shapes.large, color=MaterialTheme.colorScheme.surfaceContainerLow,
        modifier=Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text("Important contacts",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
                TextButton(onClick={ expanded=!expanded; digits=""; alias="" }) {
                    Text(if(expanded) "Done" else if(entries.isEmpty()) "Add" else "Manage")
                }
            }
            Text(if(entries.isEmpty()) "Optional. Save a name and number here to say “Call Mom”."
                else "Saved on this phone · ${entries.size}",style=MaterialTheme.typography.bodyMedium,
                color=MaterialTheme.colorScheme.onSurfaceVariant)
            if(expanded) {
                entries.forEach { entry ->
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                        val suffix=entry.phoneNumber.takeLast(4)
                        Text(entry.contactName + if(suffix.isNotEmpty()) " · •••• $suffix" else "",Modifier.weight(1f))
                        TextButton(onClick={removing=entry.alias}) { Text("Remove") }
                    }
                }
                OutlinedTextField(alias,{ alias=it.take(40) },modifier=Modifier.fillMaxWidth(),
                    singleLine=true,label={ Text("Name or nickname") },placeholder={ Text("Mom") })
                val proposal=ImportantContacts.draft(alias,digits)
                OutlinedTextField(digits,{ digits=it.take(32) },modifier=Modifier.fillMaxWidth(),singleLine=true,
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Phone),
                    label={ Text("Phone number") },isError=digits.isNotEmpty() && ImportantContacts.number(digits)==null)
                Text("Use 7–15 digits. This shortcut won’t change your phone’s address book.",
                    style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick={confirm=proposal},enabled=proposal!=null,modifier=Modifier.fillMaxWidth()) { Text("Review contact") }
            }
        }
    }
    confirm?.let { draft ->
        val old=entries.firstOrNull { it.alias==ContactsAndCommsHub.canonicalAliasKey(draft.alias) }
        AlertDialog(onDismissRequest={confirm=null},
            title={ Text(if(old==null) "Save ${draft.alias}?" else "Replace ${old.contactName}?") },
            text={ Text("Use ${draft.number} when you say “Call ${draft.alias}”?") },
            confirmButton={TextButton(onClick={
                ContactsAndCommsHub.saveAlias(context,draft.alias,draft.alias,draft.number)
                entries=ContactsAndCommsHub.listAliases(context)
                confirm=null
                digits=""
                alias=""
            }) { Text(if(old==null) "Save" else "Replace") }},
            dismissButton={TextButton(onClick={confirm=null}) { Text("Edit") }})
    }
    removing?.let { key ->
        AlertDialog(onDismissRequest={removing=null},title={Text("Remove this shortcut?")},
            text={ Text("The contact in your phone’s address book stays unchanged.") },
            confirmButton={TextButton(onClick={
                ContactsAndCommsHub.deleteAlias(context,key)
                entries=ContactsAndCommsHub.listAliases(context)
                removing=null
            }) { Text("Remove") }},
            dismissButton={TextButton(onClick={removing=null}) { Text("Cancel") }})
    }
}
