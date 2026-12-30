package ai.skydive.agent.ui

import ai.skydive.agent.capabilities.ImageToolsHub
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun SelectedPhotoCutout(photo: Uri) {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var working by remember(photo) { mutableStateOf(false) }
    var preview by remember(photo) { mutableStateOf<Bitmap?>(null) }
    var status by remember(photo) { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        val bitmap = preview
        if (uri != null && uri != photo && bitmap != null) {
            working = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        try {
                            ImageToolsHub.writeCutout(app, bitmap, uri)
                        } catch (error: Exception) {
                            // CreateDocument creates a new file. Clean up an incomplete copy.
                            runCatching { android.provider.DocumentsContract.deleteDocument(app.contentResolver, uri) }
                            throw error
                        }
                    }
                    status = "Transparent PNG saved."
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    status = "Couldn’t save the PNG. Check storage and try another folder."
                } finally {
                    preview = null
                    working = false
                }
            }
        }
    }
    TextButton(
        enabled = !working,
        modifier = Modifier.fillMaxWidth(),
        onClick = {
            working = true
            status = null
            scope.launch {
                try {
                    preview = withContext(Dispatchers.IO) { ImageToolsHub.previewCutout(app, photo) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: SecurityException) {
                    status = "Photo access expired. Choose the photo again."
                } catch (_: Exception) {
                    status = "Couldn’t remove the background. Try a clearer photo or wait for the on-device model to download."
                } finally {
                    working = false
                }
            }
        }
    ) {
        Text(if (working) "Working on this device…" else "Remove photo background")
    }
    status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    preview?.let { bitmap ->
        AlertDialog(
            onDismissRequest = { if (!working) preview = null },
            title = { Text("Background removed") },
            text = { Image(bitmap.asImageBitmap(), "Cutout preview", Modifier.fillMaxWidth().heightIn(max = 280.dp)) },
            confirmButton = {
                TextButton(enabled = !working, onClick = {
                    runCatching { save.launch("JARVIS-AI-cutout.png") }.onFailure {
                        preview = null
                        status = "No document picker available."
                    }
                }) { Text(if (working) "Saving…" else "Save PNG copy") }
            },
            dismissButton = { TextButton(enabled = !working, onClick = { preview = null }) { Text("Discard") } }
        )
    }
}
