package zoukan.desktop.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import logcat.logcat
import tachiyomi.core.common.preference.Preference
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.action_remove
import tachiyomi.i18n.action_save
import tachiyomi.i18n.password
import zoukan.desktop.app.Toasts
import zoukan.desktop.compat.localized
import zoukan.desktop.download.CbzPassword
import zoukan.desktop.ui.common.ConfirmDestructiveDialog
import zoukan.desktop.ui.security.secretStoreError
import zoukan.i18n.desktop.DMR
import zoukan.i18n.desktop.download_password
import zoukan.i18n.desktop.download_password_change_warning
import zoukan.i18n.desktop.download_password_saved
import zoukan.i18n.desktop.passwords_do_not_match
import zoukan.i18n.desktop.repeat_the_password

/** The change the user asked for, waiting for a second confirmation. */
private enum class PendingChange { Save, Remove }

/**
 * Sets, changes or removes the password new CBZ downloads are encrypted with. Chapters already
 * downloaded stay encrypted with the password they were made with, so changing or removing a
 * password that is set asks first; a new password is typed twice.
 */
@Composable
internal fun DownloadPasswordDialog(
    cbzPassword: CbzPassword,
    protectDownloads: Preference<Boolean>,
    hasPassword: Boolean?,
    onPasswordChanged: (hasPassword: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var password by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<PendingChange?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val passwordFocus = remember { FocusRequester() }
    val repeatFocus = remember { FocusRequester() }

    // The OS secret store can refuse (a denied Keychain prompt, a locked keyring): the user gets a
    // toast and the dialog stays open, rather than an exception that would close the app
    suspend fun <T> secretStoreOrToast(action: String, block: () -> T): Result<T> = try {
        Result.success(withContext(Dispatchers.IO) { block() })
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        // A refusal, or the native store failing to load (a LinkageError from JNA)
        if (e !is Exception && e !is LinkageError) throw e
        logcat("DownloadPasswordDialog", LogPriority.WARN) { "Could not $action the download password: ${e.message}" }
        Toasts.show(secretStoreError(e))
        Result.failure(e)
    }

    suspend fun storeOrToast(value: String): Boolean =
        secretStoreOrToast("store") { cbzPassword.set(value) }
            .onFailure { pending = null }
            .isSuccess

    suspend fun performSave() {
        if (!storeOrToast(password)) return
        onPasswordChanged(true)
        onDismiss()
        Toasts.show(localized(DMR.strings.download_password_saved))
    }

    suspend fun performRemove() {
        if (!storeOrToast("")) return
        protectDownloads.set(false)
        onPasswordChanged(false)
        onDismiss()
    }

    fun runBusy(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                block()
            } finally {
                busy = false
            }
        }
    }

    fun submitSave() {
        if (busy || password.isEmpty() || password != repeat) return
        runBusy {
            // Chapters downloaded with the current password need it: a different one asks first.
            // When hasPassword is unknown (null: pending or failed initial check), read the store rather than overwriting.
            val current = if (hasPassword != false) {
                secretStoreOrToast("read") { cbzPassword.getOrThrow()?.concatToString() }
                    .getOrElse { return@runBusy }
            } else {
                null
            }
            val exists = hasPassword == true || current != null
            if (exists && current != password) pending = PendingChange.Save else performSave()
        }
    }

    when (pending) {
        PendingChange.Save -> ConfirmDestructiveDialog(
            title = localized(DMR.strings.download_password),
            text = localized(DMR.strings.download_password_change_warning),
            confirmLabel = localized(MR.strings.action_save),
            onConfirm = { runBusy(::performSave) },
            onDismiss = { pending = null },
        )
        PendingChange.Remove -> ConfirmDestructiveDialog(
            title = localized(DMR.strings.download_password),
            text = localized(DMR.strings.download_password_change_warning),
            confirmLabel = localized(MR.strings.action_remove),
            onConfirm = { runBusy(::performRemove) },
            onDismiss = { pending = null },
        )
        null -> Unit
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(localized(DMR.strings.download_password)) },
        text = {
            LaunchedEffect(Unit) { runCatching { passwordFocus.requestFocus() } }
            Column {
                DialogSecretField(
                    value = password,
                    onValueChange = { password = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("download-password")
                        .focusRequester(passwordFocus),
                    enabled = !busy,
                    label = { Text(localized(MR.strings.password)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { runCatching { repeatFocus.requestFocus() } }),
                    onEnter = { runCatching { repeatFocus.requestFocus() } },
                )
                DialogSecretField(
                    value = repeat,
                    onValueChange = { repeat = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .testTag("download-password-repeat")
                        .focusRequester(repeatFocus),
                    enabled = !busy,
                    label = { Text(localized(DMR.strings.repeat_the_password)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submitSave() }),
                    onEnter = ::submitSave,
                )
                if (repeat.isNotEmpty() && repeat != password) {
                    Text(
                        localized(DMR.strings.passwords_do_not_match),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && password.isNotEmpty() && password == repeat, onClick = ::submitSave) {
                Text(localized(MR.strings.action_save))
            }
        },
        dismissButton = {
            Row {
                if (hasPassword == true) {
                    TextButton(enabled = !busy, onClick = { pending = PendingChange.Remove }) { Text(localized(MR.strings.action_remove)) }
                }
                TextButton(enabled = !busy, onClick = onDismiss) { Text(localized(MR.strings.action_cancel)) }
            }
        },
    )
}
