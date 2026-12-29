package com.chosenplayer.tv.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.chosenplayer.tv.backup.BackupManager
import com.chosenplayer.tv.backup.BackupStep
import com.chosenplayer.tv.backup.BackupUiState
import com.chosenplayer.tv.backup.BackupVault
import com.chosenplayer.tv.i18n.Loc
import com.chosenplayer.tv.pairing.QrCodeGenerator
import com.chosenplayer.tv.ui.components.AppDialog
import com.chosenplayer.tv.ui.components.TvActionButton
import com.chosenplayer.tv.ui.theme.*
import kotlinx.coroutines.delay
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun BackupDialogHost(backup: BackupManager, lang: String) {
    val state by backup.state.collectAsState()
    val saveCopy = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> if (uri != null) backup.saveCopyTo(uri) }
    val pickFile = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) backup.openFrom(uri) }

    val step = state.step ?: return
    val firstFocus = remember(step) { FocusRequester() }
    // Controls lose the focus while they are disabled, and a remote needs it back
    LaunchedEffect(step, state.busy) {
        if (!state.busy) {
            delay(120)
            runCatching { firstFocus.requestFocus() }
        }
    }

    AppDialog(
        onDismissRequest = { backup.close() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 380.dp, max = 660.dp)
                .heightIn(max = 500.dp)
                .background(NavyPanel, RoundedCornerShape(18.dp))
                .border(2.dp, RoyalGold.copy(alpha = 0.85f), RoundedCornerShape(18.dp))
                .verticalScroll(rememberScrollState())
                .padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            when (step) {
                BackupStep.CREATE -> {
                    DialogTitle(Loc.t("Create Backup", lang))
                    DialogText(Loc.t("Choose a password for the backup. Write it down: without it the backup cannot be opened.", lang))
                    PasswordForm(
                        state = state,
                        lang = lang,
                        action = Loc.t("Create Backup", lang),
                        minLength = BackupVault.MIN_PASSWORD_LENGTH,
                        focus = firstFocus,
                        onSubmit = { backup.create(it) },
                        onCancel = { backup.close() }
                    )
                }

                BackupStep.SAVED -> {
                    DialogTitle(Loc.t("Backup saved", lang))
                    DialogText(Loc.t("This copy is deleted when the app is uninstalled. Save another copy on your phone or on a USB drive.", lang))
                    if (state.phoneUrl.isNotEmpty()) PhoneAddress(state.phoneUrl, lang)
                    if (state.message == "A copy was saved") DialogText(Loc.t(state.message, lang), GoodText)
                    StatusLine(state, lang)
                    ButtonRow {
                        TvActionButton(
                            text = Loc.t("Save to a file or USB", lang),
                            accentColor = TurqAccent,
                            enabled = !state.busy,
                            modifier = Modifier.focusRequester(firstFocus),
                            onClick = {
                                runCatching { saveCopy.launch(state.fileName) }.onFailure { backup.noFilePicker() }
                            }
                        )
                        TvActionButton(
                            text = Loc.t("Close", lang),
                            accentColor = NavySurface,
                            enabled = !state.busy,
                            onClick = { backup.close() }
                        )
                    }
                }

                BackupStep.PICK_SOURCE -> {
                    DialogTitle(Loc.t("Restore Backup", lang))
                    DialogText(Loc.t("Where is the backup?", lang))
                    ButtonRow {
                        TvActionButton(
                            text = Loc.t("From the phone", lang),
                            accentColor = RoyalGold,
                            contentColor = NavyDeep,
                            enabled = !state.busy,
                            modifier = Modifier.focusRequester(firstFocus),
                            onClick = { backup.receiveFromPhone() }
                        )
                        TvActionButton(
                            text = Loc.t("From a file or USB", lang),
                            accentColor = TurqAccent,
                            enabled = !state.busy,
                            onClick = {
                                runCatching { pickFile.launch(arrayOf("*/*")) }.onFailure { backup.noFilePicker() }
                            }
                        )
                        TvActionButton(
                            text = Loc.t("Cancel", lang),
                            accentColor = NavySurface,
                            enabled = !state.busy,
                            onClick = { backup.close() }
                        )
                    }
                    if (state.files.isNotEmpty()) {
                        DialogText(Loc.t("Backups on this device:", lang))
                        state.files.take(6).forEach { file ->
                            TvActionButton(
                                text = describe(file),
                                accentColor = NavySurface,
                                enabled = !state.busy,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = { backup.openFile(file) }
                            )
                        }
                    }
                    StatusLine(state, lang)
                }

                BackupStep.RECEIVE -> {
                    DialogTitle(Loc.t("Restore Backup", lang))
                    DialogText(Loc.t("Open this page on the phone and choose the backup file.", lang))
                    PhoneAddress(state.phoneUrl, lang)
                    StatusLine(state, lang)
                    ButtonRow {
                        TvActionButton(
                            text = Loc.t("Cancel", lang),
                            accentColor = NavySurface,
                            modifier = Modifier.focusRequester(firstFocus),
                            onClick = { backup.close() }
                        )
                    }
                }

                BackupStep.UNLOCK -> {
                    DialogTitle(Loc.t("Restore Backup", lang))
                    DialogText(Loc.t("The backup replaces the servers, favorites and settings on this device.", lang))
                    PasswordForm(
                        state = state,
                        lang = lang,
                        action = Loc.t("Restore", lang),
                        minLength = 1,
                        focus = firstFocus,
                        onSubmit = { backup.unlock(it) },
                        onCancel = { backup.close() }
                    )
                }

                BackupStep.CONFIRM_OLD -> {
                    DialogTitle(Loc.t("Restore Backup", lang))
                    DialogText(Loc.t("The backup replaces the servers, favorites and settings on this device.", lang))
                    DialogText(Loc.t("This backup is from an older version. If it was made on another device or before a reinstall, server passwords and MAC addresses must be typed again.", lang))
                    StatusLine(state, lang)
                    ButtonRow {
                        TvActionButton(
                            text = Loc.t("Cancel", lang),
                            accentColor = NavySurface,
                            enabled = !state.busy,
                            modifier = Modifier.focusRequester(firstFocus),
                            onClick = { backup.close() }
                        )
                        TvActionButton(
                            text = Loc.t("Restore", lang),
                            accentColor = RoyalGold,
                            contentColor = NavyDeep,
                            enabled = !state.busy,
                            onClick = { backup.confirmOld() }
                        )
                    }
                }
            }
        }
    }
}

private val GoodText = Color(0xFF4ADE80)
private val ErrorText = Color(0xFFFCA5A5)

private fun describe(file: File): String {
    val date = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.US).format(Date(file.lastModified()))
    return "$date · ${file.name}"
}

@Composable
internal fun DialogTitle(text: String) {
    Text(text, color = RoyalGoldLight, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
}

@Composable
internal fun DialogText(text: String, color: Color = TextSecondary) {
    Text(text, color = color, fontSize = 15.sp, lineHeight = 21.sp)
}

@Composable
internal fun ButtonRow(content: @Composable RowScope.() -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

@Composable
private fun StatusLine(state: BackupUiState, lang: String) {
    if (state.busy) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(color = RoyalGold, modifier = Modifier.size(20.dp), strokeWidth = 2.5.dp)
            DialogText(Loc.t("This can take a few seconds...", lang))
        }
    } else if (state.error.isNotEmpty()) {
        DialogText(Loc.t(state.error, lang), ErrorText)
    }
}

@Composable
private fun PasswordForm(
    state: BackupUiState,
    lang: String,
    action: String,
    minLength: Int,
    focus: FocusRequester,
    onSubmit: (String) -> Unit,
    onCancel: () -> Unit
) {
    var password by remember { mutableStateOf("") }
    // Shown while typing: a typing mistake with the remote would make the backup useless
    OutlinedTextField(
        value = password,
        onValueChange = { password = it },
        label = { Text(Loc.t("Backup password", lang)) },
        singleLine = true,
        enabled = !state.busy,
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Password,
            imeAction = ImeAction.Done
        ),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = RoyalGold,
            unfocusedBorderColor = NavyBorder,
            focusedTextColor = Color.White,
            unfocusedTextColor = TextPrimary,
            focusedLabelColor = RoyalGoldLight,
            unfocusedLabelColor = TextMuted,
            cursorColor = RoyalGold
        ),
        modifier = Modifier.fillMaxWidth().focusRequester(focus)
    )
    if (minLength > 1 && password.length < minLength) {
        DialogText(Loc.t("At least 6 characters", lang))
    }
    StatusLine(state, lang)
    ButtonRow {
        TvActionButton(
            text = action,
            accentColor = RoyalGold,
            contentColor = NavyDeep,
            enabled = !state.busy && password.length >= minLength,
            onClick = { onSubmit(password) }
        )
        TvActionButton(
            text = Loc.t("Cancel", lang),
            accentColor = NavySurface,
            enabled = !state.busy,
            onClick = onCancel
        )
    }
}

@Composable
internal fun PhoneAddress(url: String, lang: String) {
    val qr = remember(url) { QrCodeGenerator.generateBitmap(url, sizePx = 420) }
    Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
        if (qr != null) {
            Image(
                bitmap = qr.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier
                    .size(170.dp)
                    .background(Color.White, RoundedCornerShape(12.dp))
                    .padding(8.dp)
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DialogText(Loc.t("Scan QR with your phone camera", lang), RoyalGoldLight)
            DialogText(Loc.t("Or open this address on your phone browser:", lang))
            Text(url, color = TurqBright, fontSize = 17.sp, fontWeight = FontWeight.ExtraBold)
            DialogText(Loc.t("Make sure phone and TV are on the same Wi-Fi", lang))
        }
    }
}
