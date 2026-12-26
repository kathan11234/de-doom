@file:OptIn(ExperimentalLayoutApi::class)

package com.dedoom.app

import android.content.Context
import android.content.Intent
import android.print.PrintAttributes
import android.print.PrintManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
                Text(shownBusy[0].orEmpty(), color = Pal.text)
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
    // Who [newCode] was made for. One code for the whole try, so the one that was written down stays right.
    var codeFor by remember { mutableStateOf("") }
    var step2 by remember { mutableStateOf(false) }
    var ticket by remember { mutableStateOf<RecoveryTicket?>(null) }

    fun abandon() {
        val t = ticket ?: return
        ticket = null
        Thread { Account.recoverAbandon(c, t) }.start()
    }
    fun reset(m: Mode) { abandon(); mode = m; pw = ""; pw2 = ""; oldCode = ""; newCode = ""; saved = false; step2 = false; error = "" }
    val u = AccountRules.normalizeUser(user)
    val wait = Account.waitSeconds(c)

    Account.serverProblem(c)?.let { TideNote(it, Pal.attention) }
    if (Account.problem(c).isNotEmpty()) TideNote(Account.problem(c), Pal.attention)

    TideGroup(null) {
        // On a narrow phone the last one goes to a second line, never the last letter of a word.
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TideSelect("Sign in", mode == Mode.SIGN_IN, { reset(Mode.SIGN_IN) }, compact = true)
            TideSelect("New account", mode == Mode.CREATE, { reset(Mode.CREATE) }, compact = true)
            TideSelect("Forgot", mode == Mode.RECOVER, { reset(Mode.RECOVER) }, compact = true)
        }
    }

    TideGroup(
        when (mode) {
            Mode.SIGN_IN -> "Sign in"
            Mode.CREATE -> "Create an account"
            Mode.RECOVER -> "Use your recovery code"
        },
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Field(user, { user = it.take(AccountRules.USER_MAX); error = "" }, "Username", enabled = !step2)
            if (mode == Mode.RECOVER) {
                Field(oldCode, { oldCode = it.take(30); error = "" }, "Recovery code", enabled = !step2)
            }
            Field(pw, { pw = it.take(AccountRules.PASSWORD_MAX); error = "" }, if (mode == Mode.SIGN_IN) "Password" else "New password", secret = true, enabled = !step2)
            if (mode != Mode.SIGN_IN) {
                Field(pw2, { pw2 = it.take(AccountRules.PASSWORD_MAX); error = "" }, "Type the password again", secret = true, enabled = !step2)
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
        if (problem != null) TideNote(problem, Pal.attention)
        NoteSlot(error, Pal.bad)
        if (wait > 0 && mode != Mode.CREATE) TideNote("Wait ${AccountClient.waitText(wait)} before trying again.", Pal.attention)

        val ready = !busy && (wait == 0L || mode == Mode.CREATE) && Account.serverProblem(c) == null && problem == null &&
            AccountRules.userProblem(u) == null && pw.isNotEmpty() &&
            (mode == Mode.SIGN_IN || pw2 == pw) &&
            (mode != Mode.RECOVER || AccountRules.normalizeRecovery(oldCode) != null)

        fun finish(r: Result<AccountSession>) {
            r.onSuccess { ticket = null; pw = ""; pw2 = ""; oldCode = ""; newCode = ""; step2 = false; error = "" }
                .onFailure {
                    // The checked code's session ran out: start again from the code.
                    if (mode == Mode.RECOVER && (it as? AccountError)?.kind == AccountFail.SIGNED_OUT) {
                        ticket = null
                        oldCode = ""; newCode = ""; step2 = false
                    }
                    error = Account.message(it)
                }
        }
        fun showCode() {
            val used = AccountRules.normalizeRecovery(oldCode)
            if (newCode.isEmpty() || codeFor != u || newCode == used) { newCode = AccountRules.newRecoveryCode(); codeFor = u; saved = false }
            step2 = true
        }

        when {
            mode == Mode.SIGN_IN -> TideButtons {
                TideButton("Sign in", enabled = ready) {
                    error = ""
                    val p = pw
                    Account.run("Checking your password… (a few seconds)", { Account.signIn(c, u, p) }, ::finish)
                }
            }
            !step2 -> TideButtons {
                TideButton("Next", enabled = ready) {
                    error = ""
                    val old = AccountRules.normalizeRecovery(oldCode)
                    // The server checks the old code first: a wrong one must not end in a new code that never works.
                    if (mode == Mode.CREATE || old == null) showCode()
                    else Account.run("Checking the code… (a few seconds)", { Account.recoverStart(c, u, old) }) { r ->
                        r.onSuccess { ticket = it; showCode() }.onFailure {
                            error = if ((it as? AccountError)?.kind == AccountFail.WRONG_LOGIN) "Wrong username or recovery code." else Account.message(it)
                        }
                    }
                }
            }
            else -> {
                RecoveryCodeBox(u, newCode)
                TideNote(
                    if (mode == Mode.CREATE) "Forget your password and this code is the only way back in. No email reset. Save it now."
                    else "Your old code stops working once you set the new password. Save this new one now.",
                )
                SavedCheckRow("I saved this code somewhere safe", saved) { saved = it }
                TideButtons {
                    TideButton(if (mode == Mode.CREATE) "Create account" else "Set new password", enabled = saved && !busy) {
                        error = ""
                        val p = pw
                        val code = newCode
                        val t = ticket
                        if (mode == Mode.CREATE) {
                            Account.run("Creating your account… (a few seconds)", { Account.signUp(c, u, p, code) }, ::finish)
                        } else if (t != null) {
                            Account.run("Setting your new password… (a few seconds)", { Account.recoverHere(c, t, p, code) }, ::finish)
                        }
                    }
                    TideButton("Back", style = TideButtonStyle.SECONDARY, enabled = !busy) { abandon(); step2 = false }
                }
            }
        }
    }

    TideGroup("Good to know") {
        TideNote("Only a username and password. No email or phone number.")
        TideNote("Your backup is encrypted on this phone. The server can't read it.")
        TideNote("Lose your password and recovery code, and nobody can open the backup. Not even us.")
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
    var phones by remember { mutableStateOf<List<SessionInfo>?>(null) }
    var phonesFailed by remember { mutableStateOf(false) }
    var confirmOthers by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var deletePw by remember { mutableStateOf("") }
    var deleteError by remember { mutableStateOf("") }
    var info by remember { mutableStateOf("") }

    fun look(rev: Long? = null) = Account.run("Looking for your backup…", { Account.preview(c, rev) }) { r ->
        r.onSuccess { p ->
            if (rev == null && (p == null || p.plan.empty)) Account.nothingToRestore(c, p)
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
            action = "Review", tint = Pal.attention,
        ) { confirmTurnOn = true }
    }

    // On its own, not one of the page's actions: looking for the backup or a tap must not keep it from loading.
    var phonesAsk by remember { mutableIntStateOf(0) }
    LaunchedEffect(Account.user(c), phonesAsk) {
        if (Account.user(c) == null) return@LaunchedEffect
        val r = withContext(Dispatchers.IO) { runCatching { Account.sessions(c) } }
        phonesFailed = r.isFailure
        r.onSuccess { phones = it }
    }

    TideGroup("Account") {
        TideInfoRow("Signed in as", Account.user(c) ?: "")
        val list = phones
        if (list == null) {
            TideDivider()
            TideInfoRow("Signed in on", if (phonesFailed) "Couldn't load your phones" else "Loading…", valueColor = Pal.dim)
        } else if (list.isNotEmpty()) {
            TideDivider()
            TideInfoRow(
                "Signed in on",
                list.joinToString("\n") { (it.device ?: "A phone") + if (it.current) " (this one)" else "" },
                note = list.firstOrNull { !it.current }?.let { "Other phones last used ${Account.fmtWhen(it.lastUsed)}" },
            )
            if (list.size > 1) {
                TideButtons {
                    TideButton("Sign out other phones", style = TideButtonStyle.SECONDARY, enabled = !busy) { confirmOthers = true }
                }
            }
        }
    }

    TideGroup("Backup") {
        TideInfoRow(
            "Last backup",
            if (Account.lastBackupAt(c) > 0) Account.fmtWhen(Account.lastBackupAt(c)) else "Never backed up from this phone",
            note = Account.problem(c).ifEmpty { null },
            valueColor = if (Account.lastBackupAt(c) > 0) Pal.text else Pal.attention,
        )
        if (Account.lastRestoreAt(c) > 0) {
            TideDivider()
            TideInfoRow("Last restore", Account.fmtWhen(Account.lastRestoreAt(c)))
        }
        TideDivider()
        SwitchRow("Back up automatically", "Once a day, when you open the app", Account.auto(c)) { Account.setAuto(c, it) }
        NoteSlot(info)
        TideButtons {
            TideButton("Back up now", enabled = !busy && !Account.newerOnServer(c)) {
                info = ""
                Account.run("Backing up…", { Account.backupNow(c) }) { r ->
                    r.onSuccess { if (it == Account.BackupOutcome.Saved) info = "Backed up." }
                        .onFailure { info = Account.message(it) }
                }
            }
            TideButton(if (Account.newerOnServer(c)) "Restore newer backup" else "Restore", style = if (Account.newerOnServer(c)) TideButtonStyle.PRIMARY else TideButtonStyle.SECONDARY, enabled = !busy) { info = ""; look() }
        }
        TideButtons {
            TideButton("Older backups", style = TideButtonStyle.SECONDARY, enabled = !busy) {
                info = ""
                Account.run("Looking for older backups…", { Account.versions(c) }) { r ->
                    r.onSuccess { all -> if (all.size > 1) olderBackups = all.drop(1) else info = "No older backups yet." }
                        .onFailure { info = Account.message(it) }
                }
            }
        }
    }

    TideGroup("Partner link") {
        TideNote("Link your partner again on a new phone.")
    }

    TideGroup(null) {
        TideButtons {
            TideButton("Sign out", style = TideButtonStyle.SECONDARY, enabled = !busy) { confirmSignOut = true }
            TideButton("Delete account", style = TideButtonStyle.SECONDARY, enabled = !busy) { deletePw = ""; deleteError = ""; confirmDelete = true }
        }
    }

    if (confirmOthers) {
        val n = phones.orEmpty().count { !it.current }
        GlassAlertDialog(
            onDismissRequest = { confirmOthers = false },
            title = { Text("Sign out $n other ${if (n == 1) "phone" else "phones"}?") },
            text = { Text(if (n == 1) "Its backups stop until you sign in there again." else "Their backups stop until you sign in there again.") },
            confirmButton = {
                GlassTextButton(onClick = {
                    confirmOthers = false
                    Account.run("Signing out other phones…", { Account.signOutOthers(c) }) { r ->
                        r.onSuccess { toast(c, "$it ${if (it == 1) "phone" else "phones"} signed out"); phonesAsk++ }
                            .onFailure { info = Account.message(it) }
                    }
                }) { Text("Sign out") }
            },
            dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = { confirmOthers = false }) { Text("Cancel") } },
        )
    }

    preview?.let { p ->
        val plan = p.plan
        GlassAlertDialog(
            onDismissRequest = { preview = null },
            title = { Text("Restore this backup?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Backup from ${Account.fmtWhen(p.createdAt)}.")
                    Text("• ${plan.restoredNow} ${if (plan.restoredNow == 1) "thing" else "things"} added now (your name, penalty list, logs and history).")
                    if (plan.heldCount > 0) Text("• ${plan.heldCount} routine ${if (plan.heldCount == 1) "setting" else "settings"} (alarms, cutoff, locks, goals) ${if (plan.heldCount == 1) "waits" else "wait"} until you turn ${if (plan.heldCount == 1) "it" else "them"} on.")
                    if (plan.kept > 0) Text("• ${plan.kept} ${if (plan.kept == 1) "setting this phone already has stays as it is" else "settings this phone already has stay as they are"}.")
                    if (plan.merged > 0) Text("• ${plan.merged} ${if (plan.merged == 1) "list" else "lists"} merged (nothing removed).")
                    Text("Nothing on this phone is deleted. Not in a backup: your streak, bonus hours, skip passes, private tasks and partner link.", color = Pal.dim)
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
            title = { Text("Turn on restored routines?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("This sets on this phone:")
                    lines.forEach { Text("• $it") }
                    Text("App limits, lock times and Night Lock can lock apps right away. Changes on this phone stay. Alarms and locks still need permissions in Permissions & setup, and alarms only ring once you turn on Alarms in Protect › My alarms.", color = Pal.dim)
                }
            },
            confirmButton = {
                GlassTextButton(onClick = {
                    confirmTurnOn = false
                    Account.turnOn(c)
                    toast(c, if (Night.isNight(c)) "Routines turned on. Night Lock is on now." else "Routines turned on")
                }) { Text("Turn on") }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassTextButton(style = TideButtonStyle.QUIET, onClick = { confirmTurnOn = false; confirmDiscard = true }) { Text("Don't use them") }
                    GlassTextButton(style = TideButtonStyle.QUIET, onClick = { confirmTurnOn = false }) { Text("Later") }
                }
            },
        )
    }

    if (confirmDiscard) {
        GlassAlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Don't use these routines?") },
            text = { Text("They are removed from this phone. Your next backup won't have them either; an older backup still does.") },
            confirmButton = {
                GlassTextButton(style = TideButtonStyle.DANGER, onClick = { confirmDiscard = false; Account.discardHeld(c) }) { Text("Don't use them") }
            },
            dismissButton = { GlassTextButton(style = TideButtonStyle.QUIET, onClick = { confirmDiscard = false }) { Text("Cancel") } },
        )
    }

    olderBackups?.let { list ->
        GlassAlertDialog(
            onDismissRequest = { olderBackups = null },
            title = { Text("Older backups") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    list.forEach { v ->
                        GlassTextButton(style = TideButtonStyle.SECONDARY, onClick = { olderBackups = null; look(v.rev) }) {
                            Text(Account.fmtWhen(v.ts))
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
            title = { Text("Delete account?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Deletes your account and backup from the server. Can't be undone. The server's encrypted backups drop it within two weeks. This phone keeps its settings, routines and logs, and de-doom then asks you to sign in or create an account.")
                    Field(deletePw, { deletePw = it.take(AccountRules.PASSWORD_MAX); deleteError = "" }, "Your password", secret = true, enabled = !busy)
                    NoteSlot(deleteError, Pal.bad)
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
        shape = Corners.field, modifier = Modifier.fillMaxWidth(),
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
        Text(title, style = MaterialTheme.typography.bodyLarge, color = Pal.text)
    }
}

@Composable
internal fun RecoveryCodeBox(user: String, code: String) {
    val c = LocalContext.current
    Column(
        Modifier
            .fillMaxWidth()
            .padding(16.dp)
            .clip(Corners.field)
            .background(Pal.well)
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("Recovery code for $user", color = Pal.dim)
        SelectionContainer {
            Text(AccountRules.prettyRecovery(code), fontFamily = FontFamily.Monospace, fontSize = 20.sp, color = Pal.greenInk, fontWeight = FontWeight.SemiBold)
        }
    }
    TideButtons {
        TideButton("Print", style = TideButtonStyle.SECONDARY) { RecoveryPrint.print(c, user, code) }
        TideButton("Share", style = TideButtonStyle.SECONDARY) {
            val text = "de-doom recovery code for $user: ${AccountRules.prettyRecovery(code)}"
            c.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
        }
    }
}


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
