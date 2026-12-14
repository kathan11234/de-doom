@file:OptIn(ExperimentalLayoutApi::class)

package com.dedoom.app

import android.content.Context
import android.content.Intent
import android.print.PrintAttributes
import android.print.PrintManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.runtime.remember
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.core.tween
import androidx.compose.animation.AnimatedVisibility

/** Settings › Account & backup: username + password, an encrypted backup, restore on a new phone. */
@Composable
fun AccountPage(bottom: Dp) {
    val c = LocalContext.current
    Account.version.intValue
    rememberTicker(1_000)
    val busy = Account.busy.value

    // "Working…" floats over the top of the page in a small glass pill, so nothing below moves while
    // it shows; the result then appears in place, where the buttons are.
    val shownBusy = remember { arrayOfNulls<String>(1) }
    if (busy != null) shownBusy[0] = busy
    Box(Modifier.fillMaxSize()) {
        PageColumn(bottom) {
            if (Account.signedIn(c)) SignedIn(busy != null) else SignedOut(busy != null)
        }
        AnimatedVisibility(
            visible = busy != null,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 4.dp),
            enter = fadeIn(tween(Motion.SWAP)),
            exit = fadeOut(tween(Motion.SWAP)),
        ) {
            Row(
                Modifier
                    .lensGlass(CircleShape)
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Text(shownBusy[0].orEmpty(), color = TextMain)
            }
        }
    }
}

// ---------------------------------------------------------------- signed out

private enum class Mode { SIGN_IN, CREATE, RECOVER }

@Composable
private fun SignedOut(busy: Boolean) {
    val c = LocalContext.current
    var mode by rememberSaveable { mutableStateOf(Mode.SIGN_IN) }
    var user by rememberSaveable { mutableStateOf(Account.lastUser(c)) }
    // Passwords and codes are not saved with the screen state (rememberSaveable would write them to disk).
    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    var oldCode by remember { mutableStateOf("") }
    var newCode by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    fun reset(m: Mode) { mode = m; pw = ""; pw2 = ""; oldCode = ""; newCode = ""; saved = false; error = "" }
    val u = AccountRules.normalizeUser(user)
    val wait = Account.waitSeconds(c)

    Account.serverProblem(c)?.let { Note(it, TideAttention) }
    if (Account.problem(c).isNotEmpty()) Note(Account.problem(c), TideAttention)

    GroupCard(null) {
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SelectPill("Sign in", mode == Mode.SIGN_IN, { reset(Mode.SIGN_IN) })
            SelectPill("New account", mode == Mode.CREATE, { reset(Mode.CREATE) })
            SelectPill("Forgot", mode == Mode.RECOVER, { reset(Mode.RECOVER) })
        }
    }

    GroupCard(
        when (mode) {
            Mode.SIGN_IN -> "Sign in"
            Mode.CREATE -> "Create an account"
            Mode.RECOVER -> "Use your recovery code"
        },
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Field(user, { user = it.take(AccountRules.USER_MAX); error = "" }, "Username", enabled = newCode.isEmpty())
            if (mode == Mode.RECOVER) {
                Field(oldCode, { oldCode = it.take(30); error = "" }, "Recovery code", enabled = newCode.isEmpty())
            }
            Field(pw, { pw = it.take(AccountRules.PASSWORD_MAX); error = "" }, if (mode == Mode.SIGN_IN) "Password" else "New password", secret = true, enabled = newCode.isEmpty())
            if (mode != Mode.SIGN_IN) {
                Field(pw2, { pw2 = it.take(AccountRules.PASSWORD_MAX); error = "" }, "Type the password again", secret = true, enabled = newCode.isEmpty())
            }
        }

        val problem = when {
            u.isEmpty() -> null
            AccountRules.userProblem(u) != null -> AccountRules.userProblem(u)
            mode != Mode.SIGN_IN && pw.isNotEmpty() -> AccountRules.passwordProblem(pw, u)
                ?: if (pw2.isNotEmpty() && pw2 != pw) "The two passwords are different." else null
            mode == Mode.RECOVER && oldCode.isNotEmpty() && AccountRules.normalizeRecovery(oldCode) == null ->
                "A recovery code is 20 letters and digits."
            else -> null
        }
        if (problem != null) Note(problem, TideAttention)
        NoteSlot(error, TideBad)
        if (wait > 0) Note("Wait ${AccountClient.waitText(wait)} before trying again.", TideAttention)

        val ready = !busy && wait == 0L && Account.serverProblem(c) == null && problem == null &&
            AccountRules.userProblem(u) == null && pw.isNotEmpty() &&
            (mode == Mode.SIGN_IN || pw2 == pw) &&
            (mode != Mode.RECOVER || AccountRules.normalizeRecovery(oldCode) != null)

        fun finish(r: Result<AccountSession>) {
            r.onSuccess { pw = ""; pw2 = ""; oldCode = ""; newCode = ""; error = "" }
                .onFailure { error = Account.message(it) }
        }

        when {
            mode == Mode.SIGN_IN -> Buttons {
                Btn("Sign in", enabled = ready) {
                    error = ""
                    val p = pw
                    Account.run("Checking your password… (a few seconds)", { Account.signIn(c, u, p) }, ::finish)
                }
            }
            newCode.isEmpty() -> Buttons {
                Btn("Next", enabled = ready) { newCode = AccountRules.newRecoveryCode(); saved = false }
            }
            else -> {
                RecoveryCodeBox(u, newCode)
                Note(
                    if (mode == Mode.CREATE) "Forget your password and this code is the only way back in. No email reset. Save it now."
                    else "Your old code no longer works. Save this new one now.",
                )
                SavedCheckRow("I saved this code somewhere safe", saved) { saved = it }
                Buttons {
                    Btn(if (mode == Mode.CREATE) "Create account" else "Set new password", enabled = saved && !busy) {
                        error = ""
                        val p = pw
                        val code = newCode
                        val old = AccountRules.normalizeRecovery(oldCode) ?: ""
                        if (mode == Mode.CREATE) {
                            Account.run("Creating your account… (a few seconds)", { Account.signUp(c, u, p, code) }, ::finish)
                        } else {
                            Account.run("Checking the code… (a few seconds)", { Account.recover(c, u, old, p, code) }, ::finish)
                        }
                    }
                    Btn("Back", filled = false, enabled = !busy) { newCode = ""; saved = false }
                }
            }
        }
    }

    GroupCard("Good to know") {
        Note("Only a username and password. No email or phone number.")
        Note("Your backup is encrypted on this phone. The server can't read it.")
        Note("Lose your password and recovery code, and nobody can open the backup. Not even us.")
    }
}

// ---------------------------------------------------------------- signed in

@Composable
private fun SignedIn(busy: Boolean) {
    val c = LocalContext.current
    var preview by remember { mutableStateOf<Account.Preview?>(null) }
    var confirmTurnOn by remember { mutableStateOf(false) }
    var confirmSignOut by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var olderBackups by remember { mutableStateOf<List<BackupMeta>?>(null) }
    var phones by remember { mutableStateOf<List<SessionInfo>>(emptyList()) }
    var deletePw by remember { mutableStateOf("") }
    var deleteError by remember { mutableStateOf("") }
    var info by remember { mutableStateOf("") }

    fun look(rev: Long? = null) = Account.run("Looking for your backup…", { Account.preview(c, rev) }) { r ->
        r.onSuccess { p ->
            if (p == null) info = "There's no backup on this account yet."
            else if (p.plan.empty) info = "Nothing to restore. This phone already has it all."
            else preview = p
        }.onFailure { info = Account.message(it) }
    }

    // Right after signing in on a phone that never backed up or restored: offer the backup once.
    LaunchedEffect(Account.user(c)) {
        val user = Account.user(c)
        if (user != null && Account.offeredRestoreFor != user && Account.lastRestoreAt(c) == 0L && Account.lastBackupAt(c) == 0L) {
            Account.offeredRestoreFor = user
            Account.run("Looking for your backup…", { Account.serverBackup(c) }) { r ->
                r.onSuccess { if (it != null) look() }
            }
        }
    }

    if (Account.hasHeld(c)) {
        TideBanner(
            "Restored routines are off",
            "Restored alarms, cutoff and locks stay off until you turn them on.",
            action = "Review", tint = TideAttention,
        ) { confirmTurnOn = true }
    }

    fun loadPhones() = Account.run("Checking signed-in phones…", { Account.sessions(c) }) { r -> r.onSuccess { phones = it } }
    LaunchedEffect(Account.user(c)) { if (Account.user(c) != null) loadPhones() }

    GroupCard("Account") {
        InfoRow("Signed in as", Account.user(c) ?: "")
        if (phones.isNotEmpty()) {
            InsetDivider()
            InfoRow(
                "Signed in on",
                phones.joinToString("\n") { (it.device ?: "A phone") + if (it.current) " (this one)" else "" },
                note = phones.firstOrNull { !it.current }?.let { "Other phones last used ${Account.fmtWhen(it.lastUsed)}" },
            )
            if (phones.size > 1) {
                Buttons {
                    Btn("Sign out other phones", filled = false, enabled = !busy) {
                        Account.run("Signing out other phones…", { Account.signOutOthers(c) }) { r ->
                            r.onSuccess { loadPhones() }.onFailure { info = Account.message(it) }
                        }
                    }
                }
            }
        }
    }

    GroupCard("Backup") {
        InfoRow(
            "Last backup",
            if (Account.lastBackupAt(c) > 0) Account.fmtWhen(Account.lastBackupAt(c)) else "Never backed up from this phone",
            note = Account.problem(c).ifEmpty { null },
            valueColor = if (Account.lastBackupAt(c) > 0) TextMain else TideAttention,
        )
        if (Account.lastRestoreAt(c) > 0) {
            InsetDivider()
            InfoRow("Last restore", Account.fmtWhen(Account.lastRestoreAt(c)))
        }
        InsetDivider()
        SwitchRow("Back up automatically", "Once a day, when you open the app", Account.auto(c)) { Account.setAuto(c, it) }
        NoteSlot(info)
        Buttons {
            Btn("Back up now", enabled = !busy && !Account.newerOnServer(c)) {
                info = ""
                Account.run("Backing up…", { Account.backupNow(c) }) { r ->
                    r.onSuccess { if (it == Account.BackupOutcome.Saved) info = "Backed up." }
                        .onFailure { info = Account.message(it) }
                }
            }
            Btn(if (Account.newerOnServer(c)) "Restore newer backup" else "Restore", filled = Account.newerOnServer(c), enabled = !busy) { info = ""; look() }
        }
        Buttons {
            Btn("Older backups", filled = false, enabled = !busy) {
                info = ""
                Account.run("Looking for older backups…", { Account.versions(c) }) { r ->
                    r.onSuccess { all -> if (all.size > 1) olderBackups = all.drop(1) else info = "No older backups yet." }
                        .onFailure { info = Account.message(it) }
                }
            }
        }
    }

    GroupCard("Partner link") {
        Note("The partner link isn't backed up. On a new phone, link again in Settings › Partner link. Penalties and requests come back with the link.")
    }

    GroupCard(null) {
        Buttons {
            Btn("Sign out", filled = false, enabled = !busy) { confirmSignOut = true }
            Btn("Delete account", filled = false, enabled = !busy) { deletePw = ""; deleteError = ""; confirmDelete = true }
        }
    }

    preview?.let { p ->
        val plan = p.plan
        GlassAlertDialog(
            onDismissRequest = { preview = null },
            containerColor = CardHigh,
            title = { Text("Restore this backup?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Backup from ${Account.fmtWhen(p.createdAt)}.")
                    Text("• ${plan.restoredNow} ${if (plan.restoredNow == 1) "thing" else "things"} added now (your name, penalty list, logs and history).")
                    if (plan.heldCount > 0) Text("• ${plan.heldCount} routine ${if (plan.heldCount == 1) "setting" else "settings"} (alarms, cutoff, locks, goals) ${if (plan.heldCount == 1) "waits" else "wait"} until you turn ${if (plan.heldCount == 1) "it" else "them"} on.")
                    if (plan.kept > 0) Text("• ${plan.kept} ${if (plan.kept == 1) "setting this phone already has stays as it is" else "settings this phone already has stay as they are"}.")
                    if (plan.merged > 0) Text("• ${plan.merged} ${if (plan.merged == 1) "list" else "lists"} merged (nothing removed).")
                    Text("Nothing on this phone is deleted.", color = TextSecondary)
                }
            },
            confirmButton = {
                GlassTextButton(onClick = {
                    preview = null
                    Account.run("Restoring…", { Account.restore(c, p) }) { r ->
                        info = r.fold({ if (Account.hasHeld(c)) "Restored. Turn on your routines when you're ready." else "Restored." }, { Account.message(it) })
                    }
                }) { Text("Restore") }
            },
            dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = { preview = null }) { Text("Cancel") } },
        )
    }

    if (confirmTurnOn) {
        val lines = Account.describeHeld(c)
        GlassAlertDialog(
            onDismissRequest = { confirmTurnOn = false },
            containerColor = CardHigh,
            title = { Text("Turn on restored routines?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("This sets on this phone:")
                    lines.forEach { Text("• $it") }
                    Text("Changes on this phone stay. Alarms and locks still need permissions in Setup, and alarms only ring once you turn on Alarms in Routines.", color = TextSecondary)
                }
            },
            confirmButton = {
                GlassTextButton(onClick = {
                    confirmTurnOn = false
                    Account.turnOn(c)
                    toast(c, "Routines turned on")
                }) { Text("Turn on") }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassTextButton(style = TideButtonStyle.QUIET, onClick = { confirmTurnOn = false; Account.discardHeld(c) }) { Text("Don't use them") }
                    GlassTextButton(style = TideButtonStyle.QUIET, onClick = { confirmTurnOn = false }) { Text("Later") }
                }
            },
        )
    }

    olderBackups?.let { list ->
        GlassAlertDialog(
            onDismissRequest = { olderBackups = null },
            containerColor = CardHigh,
            title = { Text("Older backups") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("The server keeps 3 older backups. Pick one to preview it.", color = TextSecondary)
                    list.forEach { v ->
                        GlassTextButton(style = TideButtonStyle.SECONDARY, onClick = { olderBackups = null; look(v.rev) }) {
                            Text("${Account.fmtWhen(v.ts)} · ${(v.size + 1023) / 1024} KB")
                        }
                    }
                }
            },
            confirmButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = { olderBackups = null }) { Text("Close") } },
        )
    }

    if (confirmDelete) {
        GlassAlertDialog(
            onDismissRequest = { confirmDelete = false; deletePw = "" },
            containerColor = CardHigh,
            title = { Text("Delete account?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Deletes your account and backup from the server. Can't be undone. This phone keeps its settings, routines and logs, and de-doom then asks you to sign in or create an account.")
                    Field(deletePw, { deletePw = it.take(AccountRules.PASSWORD_MAX); deleteError = "" }, "Your password", secret = true, enabled = !busy)
                    NoteSlot(deleteError, TideBad)
                }
            },
            confirmButton = {
                GlassTextButton(style = TideButtonStyle.DANGER, enabled = deletePw.isNotEmpty() && !busy, onClick = {
                    val p = deletePw
                    Account.run("Deleting the account… (a few seconds)", { Account.deleteAccount(c, p) }) { r ->
                        r.onSuccess { confirmDelete = false; deletePw = "" }
                            .onFailure { deleteError = Account.message(it) }
                    }
                }) { Text("Delete") }
            },
            dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = { confirmDelete = false; deletePw = "" }) { Text("Cancel") } },
        )
    }

    if (confirmSignOut) {
        GlassAlertDialog(
            onDismissRequest = { confirmSignOut = false },
            containerColor = CardHigh,
            title = { Text("Sign out?") },
            text = { Text("Your settings, routines and logs stay on this phone. de-doom asks you to sign in again before it opens, and backups stop until you do.") },
            confirmButton = {
                GlassTextButton(onClick = {
                    confirmSignOut = false
                    Account.run("Signing out…", { Account.signOut(c) }) { }
                }) { Text("Sign out") }
            },
            dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = { confirmSignOut = false }) { Text("Cancel") } },
        )
    }
}

// ---------------------------------------------------------------- pieces

@Composable
private fun Field(value: String, onChange: (String) -> Unit, label: String, secret: Boolean = false, enabled: Boolean = true) {
    OutlinedTextField(
        value, onChange,
        label = { Text(label) }, singleLine = true, enabled = enabled,
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (secret) KeyboardType.Password else KeyboardType.Ascii,
            autoCorrectEnabled = false,
        ),
        shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
internal fun SavedCheckRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FrostCheck(checked)
        Text(title, style = MaterialTheme.typography.bodyLarge, color = TextMain)
    }
}

@Composable
internal fun RecoveryCodeBox(user: String, code: String) {
    val c = LocalContext.current
    Column(
        Modifier
            .fillMaxWidth()
            .padding(16.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Charcoal)
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("Recovery code for $user", color = TextSecondary)
        SelectionContainer {
            Text(AccountRules.prettyRecovery(code), fontFamily = FontFamily.Monospace, fontSize = 20.sp, color = Accent, fontWeight = FontWeight.SemiBold)
        }
    }
    Buttons {
        Btn("Print", filled = false) { RecoveryPrint.print(c, user, code) }
        Btn("Share", filled = false) {
            val text = "de-doom recovery code for $user: ${AccountRules.prettyRecovery(code)}"
            c.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
        }
    }
}

private fun toast(c: Context, s: String) = Toast.makeText(c, s, Toast.LENGTH_LONG).show()

/** Prints a one-page sheet with the recovery code (Android's print screen, so "Save as PDF" works too). */
private object RecoveryPrint {
    private var view: WebView? = null // kept until printing has started

    fun print(c: Context, user: String, code: String) {
        val esc = { s: String -> s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;") }
        val html = """
            <html><body style="font-family:sans-serif;padding:32px">
            <h2>de-doom recovery code</h2>
            <p>Username: <b>${esc(user)}</b></p>
            <p style="font-family:monospace;font-size:28px;letter-spacing:2px">${esc(AccountRules.prettyRecovery(code))}</p>
            <p>Use this code in de-doom (Settings › Account &amp; backup › Forgot) if you forget your password.
            Keep it somewhere safe and private. Anyone with this code and your username can open your backup.</p>
            </body></html>
        """.trimIndent()
        val wv = WebView(c)
        view = wv
        wv.webViewClient = object : WebViewClient() {
            override fun onPageFinished(v: WebView, url: String?) {
                val pm = c.getSystemService(PrintManager::class.java) ?: return
                pm.print("de-doom recovery code", v.createPrintDocumentAdapter("de-doom recovery code"), PrintAttributes.Builder().build())
                view = null
            }
        }
        wv.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
    }
}
