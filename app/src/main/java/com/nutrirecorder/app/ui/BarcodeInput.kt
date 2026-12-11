package com.nutrirecorder.app.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.google.android.gms.common.api.OptionalModuleApi
import com.google.android.gms.common.moduleinstall.InstallStatusListener
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallStatusUpdate
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.sqrt

// ---------------------------------------------------------------------------------------------
// Barcodes from the camera, from a picture, or typed in
// ---------------------------------------------------------------------------------------------

/** The product barcode formats looked up in the food databases. */
internal val PRODUCT_BARCODE_FORMATS = intArrayOf(Barcode.FORMAT_EAN_13, Barcode.FORMAT_EAN_8, Barcode.FORMAT_UPC_A, Barcode.FORMAT_UPC_E, Barcode.FORMAT_CODE_128)

/** A typed barcode: spaces and dashes dropped; null unless it is 6–14 digits (UPC-E up to GTIN-14). */
fun normalizeBarcode(text: String): String? =
    text.filterNot { it.isWhitespace() || it == '-' }.takeIf { it.length in 6..14 && it.all(Char::isDigit) }

/**
 * Reads a product barcode from a picture (gallery photo or screenshot); null when there is none.
 * Uses ML Kit through Google Play services; throws with a readable message when that isn't ready.
 */
suspend fun readBarcode(context: Context, uri: Uri): String? {
    val (first, more) = PRODUCT_BARCODE_FORMATS.first() to PRODUCT_BARCODE_FORMATS.drop(1).toIntArray()
    val scanner = BarcodeScanning.getClient(BarcodeScannerOptions.Builder().setBarcodeFormats(first, *more).build())
    val bitmap = try {
        ensureModule(context, scanner)
        withContext(Dispatchers.IO) { decodeForBarcode(context, uri) }
    } catch (e: Throwable) {
        scanner.close()
        throw e
    }
    val task = try {
        scanner.process(InputImage.fromBitmap(bitmap, 0))
    } catch (e: Throwable) {
        bitmap.recycle()
        scanner.close()
        throw e
    }
    // From here the task owns the bitmap and the scanner: they are freed when it finishes, even if nobody
    // waits for it any more (leaving the screen cancels the await, not ML Kit's work).
    task.addOnCompleteListener { bitmap.recycle(); scanner.close() }
    val found = try {
        task.await()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        throw IllegalStateException("Couldn't read barcodes: ${e.message?.ifBlank { null } ?: "Google Play services module not ready yet, try again in a moment"}")
    }
    return found.firstNotNullOfOrNull { b -> b.rawValue?.trim()?.takeIf { it.isNotEmpty() } }
}

/**
 * Waits until the Play services module behind [api] is installed, asking for it if needed (the install
 * request itself returns as soon as a download is queued). Gives up after [timeoutMs] with a readable message.
 */
private suspend fun ensureModule(context: Context, api: OptionalModuleApi, timeoutMs: Long = 90_000) {
    val client = ModuleInstall.getClient(context)
    val available = runCatching { client.areModulesAvailable(api).await().areModulesAvailable() }.getOrDefault(false)
    if (available) return
    val unavailable = "The barcode reader (Google Play services) isn't downloaded yet. Try again in a moment, or type the number."
    withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine<Unit> { cont ->
            val listener = object : InstallStatusListener {
                override fun onInstallStatusUpdated(update: ModuleInstallStatusUpdate) {
                    when (update.installState) {
                        ModuleInstallStatusUpdate.InstallState.STATE_COMPLETED -> {
                            client.unregisterListener(this)
                            if (cont.isActive) cont.resume(Unit)
                        }
                        ModuleInstallStatusUpdate.InstallState.STATE_FAILED, ModuleInstallStatusUpdate.InstallState.STATE_CANCELED -> {
                            client.unregisterListener(this)
                            if (cont.isActive) cont.resumeWithException(IllegalStateException(unavailable))
                        }
                    }
                }
            }
            client.installModules(ModuleInstallRequest.newBuilder().addApi(api).setListener(listener).build())
                .addOnSuccessListener {
                    if (it.areModulesAlreadyInstalled()) {
                        client.unregisterListener(listener)
                        if (cont.isActive) cont.resume(Unit)
                    }
                }
                .addOnFailureListener {
                    client.unregisterListener(listener)
                    if (cont.isActive) cont.resumeWithException(IllegalStateException(unavailable))
                }
            cont.invokeOnCancellation { client.unregisterListener(listener) }
        }
    } ?: throw IllegalStateException(unavailable)
}

/**
 * Decodes in sRGB ARGB_8888 (what ML Kit reads; HDR photos otherwise decode to wider formats), scaled to at most
 * about [maxPixels] in total so a long screenshot keeps its width while memory stays bounded.
 */
private fun decodeForBarcode(context: Context, uri: Uri, maxPixels: Long = 4_000_000): Bitmap {
    val decoded = runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            val (w, h) = info.size.width to info.size.height
            val scale = sqrt(maxPixels.toDouble() / (w.toLong() * h).coerceAtLeast(1))
            if (scale < 1.0) decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        }
    }.getOrElse { throw IllegalArgumentException("Couldn't read that picture.") }
    if (decoded.config == Bitmap.Config.ARGB_8888) return decoded
    return try {
        decoded.copy(Bitmap.Config.ARGB_8888, false) ?: throw IllegalArgumentException("Couldn't read that picture.")
    } finally {
        decoded.recycle()
    }
}

/** Ways to get a barcode; each hands the code to the `onCode` given to [rememberBarcodeInput]. */
class BarcodeInput internal constructor(
    val camera: () -> Unit,
    val gallery: () -> Unit,
    val type: () -> Unit,
    /** A scan or lookup is running. */
    val busy: Boolean,
)

/**
 * Barcode input for a screen: camera scanner, a picture from the gallery, or typing the number. Shows the
 * typing dialog itself. [onCode] gets each code and does the lookup (Scan stays disabled until it returns, so
 * it shouldn't wait on a snackbar); [onError] gets readable failures.
 */
@Composable
fun rememberBarcodeInput(onCode: suspend (String) -> Unit, onError: suspend (String) -> Unit, typedLabel: String = "Look up"): BarcodeInput {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var typing by rememberSaveable { mutableStateOf(false) }
    val currentOnCode by rememberUpdatedState(onCode)
    val currentOnError by rememberUpdatedState(onError)

    fun lookup(read: suspend () -> String?) {
        if (busy) return
        busy = true
        scope.launch {
            val error = try {
                read()?.trim()?.takeIf { it.isNotEmpty() }?.let { currentOnCode(it) }
                null
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                e.message ?: "Scan failed"
            } finally {
                busy = false
            }
            // Shown after Scan is enabled again, so the user can retry while reading the message.
            error?.let { currentOnError(it) }
        }
    }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) lookup {
            readBarcode(context, uri) ?: throw IllegalStateException("No barcode found in that picture. Try a sharper, closer one, or type the number.")
        }
    }
    if (typing) BarcodeNumberDialog(typedLabel, onDismiss = { typing = false }) { code -> typing = false; lookup { code } }

    return BarcodeInput(
        camera = { lookup { scanBarcode(context) } },
        gallery = {
            if (!busy) try {
                pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            } catch (_: ActivityNotFoundException) {
                scope.launch { currentOnError("No photo picker found on this device. Type the number instead.") }
            }
        },
        type = { if (!busy) typing = true },
        busy = busy,
    )
}

/** The "Scan" button: a menu of camera, picture and typing. */
@Composable
fun BarcodeScanButton(input: BarcodeInput, label: String = "Scan") {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }, enabled = !input.busy, modifier = Modifier.testTag("scan_barcode")) { Text(label) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Scan with camera") }, onClick = { open = false; input.camera() }, modifier = Modifier.testTag("scan_camera"))
            DropdownMenuItem(text = { Text("Barcode in a photo") }, onClick = { open = false; input.gallery() }, modifier = Modifier.testTag("scan_gallery"))
            DropdownMenuItem(text = { Text("Type the number") }, onClick = { open = false; input.type() }, modifier = Modifier.testTag("scan_type"))
        }
    }
}

@Composable
private fun BarcodeNumberDialog(confirmLabel: String, onDismiss: () -> Unit, onLookUp: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val code = normalizeBarcode(text)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Barcode number") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    text, { v -> text = v.filter { it.isDigit() || it == ' ' || it == '-' }.take(20) },
                    label = { Text("Number under the barcode") },
                    placeholder = { Text("e.g. 3017620422003") },
                    singleLine = true,
                    isError = text.isNotBlank() && code == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { code?.let(onLookUp) }),
                    modifier = Modifier.fillMaxWidth().testTag("barcode_number"),
                )
                Text(
                    if (text.isNotBlank() && code == null) "Type all 6 to 14 digits." else "The digits printed under the bars.",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (text.isNotBlank() && code == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = { code?.let(onLookUp) }, enabled = code != null, modifier = Modifier.testTag("barcode_lookup")) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
