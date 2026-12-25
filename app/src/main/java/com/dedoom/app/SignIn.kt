package com.dedoom.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/*
 * The one-time sign-in (0.3.9): before Home, until this phone has signed in once or chosen "Continue
 * without account" (Dec 2026: an account is optional; backup and restore need one). A short intro comes
 * first, once. Offline, the sign-in says the server can't be reached and offers to try again or to go on
 * without an account, so a first start is never a dead end. Username and password only (no email). Creating an account and recovering a forgotten password
 * open from here as pages, with the same Back as the rest of the app. Once signed in, the app opens
 * straight to Home on every start, offline too: updates, a server that can't be reached and a session
 * the server ended never bring this back (see [Account.gatePassed]); only Sign out does.
 *
 * Nothing here touches this phone's settings, routines, locks, logs or private tasks, and nothing is
 * restored by itself: backup and restore stay in Settings › Account & backup.
 */

private enum class GatePage(val title: String) {
    CREATE("Create account"),
    CREATE_CODE("Save your recovery code"),
    RECOVER("Recover account"),
    NEW_PASSWORD("Set a new password"),
}

@Composable
fun SignInGate() {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    val nav = remember { SlideNav<GatePage>(emptyList(), scope) }
    nav.reduce = rememberReducedMotion()
    SlideBackHandler(nav)
    Account.version.intValue
    val busyText = Account.busy.value
    val busy = busyText != null

    // Shared between the pages; passwords and codes are never written to the saved screen state.
    var user by rememberSaveable { mutableStateOf(Account.lastUser(c)) }
    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var newCode by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var info by remember { mutableStateOf("") }
    var ticket by remember { mutableStateOf<RecoveryTicket?>(null) }
    var intro by rememberSaveable { mutableStateOf(!Account.introSeen(c)) }
    var offline by remember { mutableStateOf(false) }
    // Who [newCode] was made for. One code for the whole try, so the one that was written down stays right.
    var codeFor by remember { mutableStateOf("") }

    fun clearSecrets() { pw = ""; pw2 = ""; code = ""; newCode = ""; saved = false; error = "" }
    fun back() {
        if (nav.leaving) return // a double tap on the arrow is one step back
        error = ""
        nav.pop()
    }
    // Left the new-password page without resetting (any Back): the checked code's session is ended.
    // Nothing was changed on the account.
    LaunchedEffect(nav.top) {
        val t = ticket
        if (t != null && nav.top != GatePage.NEW_PASSWORD) {
            ticket = null
            Thread { Account.recoverAbandon(c, t) }.start()
        }
    }
    val u = AccountRules.normalizeUser(user)
    // The wait counts down on screen, and the button comes back by itself when it is over.
    var wait by remember { mutableLongStateOf(Account.waitSeconds(c)) }
    LaunchedEffect(Account.version.intValue) {
        while (true) {
            wait = Account.waitSeconds(c)
            if (wait == 0L) break
            delay(1_000)
        }
    }
    fun makeCode(user: String, used: String?) {
        if (newCode.isEmpty() || codeFor != user || newCode == used) { newCode = AccountRules.newRecoveryCode(); codeFor = user; saved = false }
    }

    BgMotion.Runner(rememberReducedMotion())
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        BoxWithConstraints(Modifier.fillMaxSize().reactiveBackgroundInput()) {
            Column(
                Modifier.fillMaxSize().spaceBackdrop(null).statusBarsPadding(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Shared chrome: the theme switch stays put while pages slide.
                Row(Modifier.widthIn(max = 592.dp).fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp)) { ThemeSwitch() }
                Box(Modifier.fillMaxSize()) {
                    if (intro) GateLayer(nav, -1, onBack = null, label = "Welcome", lead = "Less doomscrolling, more of your day.") {
                        IntroPoint(Glyph.LOCK, "What it does", "Locks the apps and sites you pick at night and while you study, keeps your routines on track, and lets a partner you link see how it's going.")
                        IntroPoint(Glyph.EYE, "What the guard reads", "Which app is open, and the address in your browser, so it knows what to lock. Not your messages, and nothing else on screen.")
                        IntroPoint(Glyph.KEY, "Your ways out", "An emergency unlock is always on the lock screen. You can turn the guard off in Android settings, or uninstall, at any time.")
                        TideButton("Get started", Modifier.fillMaxWidth().padding(top = 8.dp)) {
                            Account.setIntroSeen(c)
                            intro = false
                        }
                    } else GateLayer(nav, -1, onBack = null, label = "Sign in", lead = null) {
                        Field(user, { user = it.take(AccountRules.USER_MAX); error = ""; info = "" }, "Username", enabled = !busy)
                        SecretField(pw, { pw = it.take(AccountRules.PASSWORD_MAX); error = "" }, "Password", enabled = !busy)
                        val nameProblem = if (u.length >= AccountRules.USER_MIN) AccountRules.userProblem(u) else null
                        Notes(nameProblem ?: error, info, wait, attention = nameProblem != null)
                        val ready = !busy && wait == 0L && u.isNotEmpty() && AccountRules.userProblem(u) == null && pw.isNotEmpty()
                        TideButton(
                            busyText ?: "Sign in",
                            Modifier.fillMaxWidth().padding(top = 8.dp),
                            enabled = ready,
                        ) {
                            error = ""; info = ""
                            val p = pw
                            Account.run("Signing in…", { Account.signIn(c, u, p) }) { r ->
                                r.onSuccess { clearSecrets(); offline = false }.onFailure {
                                    offline = (it as? AccountError)?.kind.let { k -> k == AccountFail.OFFLINE || k == AccountFail.SERVER }
                                    error = if (offline) "" else Account.message(it)
                                }
                            }
                        }
                        if (offline) TideGroup("Can't reach the server", tint = Pal.attention) {
                            TideNote("Check your internet and tap Sign in again. Or go on without an account: everything on this phone works, and you can sign in later in Settings › Account & backup.")
                        }
                        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TideButton("Forgot password?", style = TideButtonStyle.QUIET, enabled = !busy) {
                                clearSecrets(); info = ""; nav.push(GatePage.RECOVER)
                            }
                        }
                        Row { TideButton("Create account", style = TideButtonStyle.SECONDARY, enabled = !busy) { clearSecrets(); info = ""; nav.push(GatePage.CREATE) } }
                        // An account is optional: it is only for backup and restore.
                        TideButton("Continue without account", style = TideButtonStyle.QUIET, enabled = !busy, onClickLabel = "Use de-doom without an account") {
                            clearSecrets()
                            Account.continueWithout(c)
                        }
                        Text("Backup and restore need an account. Partner link works without one.", style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
                    }
                    nav.shown.forEachIndexed { i, p ->
                        key(i, p) {
                            when (p) {
                                GatePage.CREATE -> GateLayer(nav, i, ::back, p.title, null) {
                                    Field(user, { user = it.take(AccountRules.USER_MAX); error = "" }, "Username", enabled = !busy)
                                    SecretField(pw, { pw = it.take(AccountRules.PASSWORD_MAX); error = "" }, "Password", enabled = !busy)
                                    SecretField(pw2, { pw2 = it.take(AccountRules.PASSWORD_MAX); error = "" }, "Confirm password", enabled = !busy)
                                    val problem = when {
                                        u.isEmpty() -> null
                                        AccountRules.userProblem(u) != null -> AccountRules.userProblem(u)
                                        pw.isNotEmpty() -> AccountRules.passwordProblem(pw, u) ?: if (pw2.isNotEmpty() && pw2 != pw) "The two passwords are different." else null
                                        else -> null
                                    }
                                    Notes(problem ?: error, "", 0, attention = problem != null)
                                    val ready = !busy && u.isNotEmpty() && problem == null && pw.isNotEmpty() && pw2 == pw && Account.serverProblem(c) == null
                                    TideButton("Continue", Modifier.fillMaxWidth().padding(top = 8.dp), enabled = ready) {
                                        makeCode(u, null); error = ""
                                        nav.push(GatePage.CREATE_CODE)
                                    }
                                }
                                GatePage.CREATE_CODE -> GateLayer(nav, i, ::back, p.title, "If you forget your password, this code is the only way back in. There's no email reset. Save it now.") {
                                    if (newCode.isNotEmpty()) RecoveryCodeBox(u, newCode)
                                    SavedCheckRow("I saved this code somewhere safe", saved) { saved = it }
                                    Notes(error, "", 0)
                                    TideButton(
                                        if (busy) "Creating your account…" else "Create account",
                                        Modifier.fillMaxWidth().padding(top = 8.dp),
                                        enabled = saved && !busy && newCode.isNotEmpty(),
                                    ) {
                                        error = ""
                                        val p1 = pw
                                        val k = newCode
                                        Account.run("Creating your account…", { Account.signUp(c, u, p1, k) }) { r ->
                                            r.onSuccess { clearSecrets() }.onFailure { error = Account.message(it) }
                                        }
                                    }
                                }
                                GatePage.RECOVER -> GateLayer(nav, i, ::back, p.title, null) {
                                    Field(user, { user = it.take(AccountRules.USER_MAX); error = "" }, "Username", enabled = !busy)
                                    Field(code, { code = it.take(30); error = "" }, "Recovery code", enabled = !busy)
                                    val problem = if (code.isNotEmpty() && AccountRules.normalizeRecovery(code) == null && code.count { it.isLetterOrDigit() } >= AccountRules.RECOVERY_LEN) {
                                        "A recovery code is 20 letters and digits."
                                    } else null
                                    Notes(problem ?: error, "", wait, attention = problem != null)
                                    val rc = AccountRules.normalizeRecovery(code)
                                    val ready = !busy && wait == 0L && u.isNotEmpty() && AccountRules.userProblem(u) == null && rc != null
                                    TideButton(if (busy) "Checking…" else "Continue", Modifier.fillMaxWidth().padding(top = 8.dp), enabled = ready) {
                                        error = ""
                                        val k = rc ?: return@TideButton
                                        // The server checks the code before a new password can be chosen.
                                        Account.run("Checking the code…", { Account.recoverStart(c, u, k) }) { r ->
                                            r.onSuccess { t ->
                                                ticket = t
                                                code = ""
                                                pw = ""; pw2 = ""
                                                makeCode(t.user, k)
                                                nav.push(GatePage.NEW_PASSWORD)
                                            }.onFailure {
                                                error = if ((it as? AccountError)?.kind == AccountFail.WRONG_LOGIN) "Wrong username or recovery code." else Account.message(it)
                                            }
                                        }
                                    }
                                }
                                GatePage.NEW_PASSWORD -> GateLayer(nav, i, ::back, p.title, null) {
                                    SecretField(pw, { pw = it.take(AccountRules.PASSWORD_MAX); error = "" }, "New password", enabled = !busy)
                                    SecretField(pw2, { pw2 = it.take(AccountRules.PASSWORD_MAX); error = "" }, "Confirm password", enabled = !busy)
                                    val t = ticket
                                    val problem = when {
                                        t == null -> null
                                        pw.isNotEmpty() -> AccountRules.passwordProblem(pw, t.user) ?: if (pw2.isNotEmpty() && pw2 != pw) "The two passwords are different." else null
                                        else -> null
                                    }
                                    // The code just used stops working: this new one replaces it.
                                    if (t != null && newCode.isNotEmpty()) {
                                        Text(
                                            "Save this new recovery code. The old one stops working when you reset your password.",
                                            Modifier.padding(top = 6.dp),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = Pal.dim,
                                        )
                                        RecoveryCodeBox(t.user, newCode)
                                        SavedCheckRow("I saved the new code somewhere safe", saved) { saved = it }
                                    }
                                    Notes(problem ?: error, "", 0, attention = problem != null)
                                    val ready = t != null && !busy && problem == null && pw.isNotEmpty() && pw2 == pw && saved
                                    TideButton(if (busy) "Resetting…" else "Reset password", Modifier.fillMaxWidth().padding(top = 8.dp), enabled = ready) {
                                        val tk = t ?: return@TideButton
                                        error = ""
                                        val p1 = pw
                                        val k = newCode
                                        Account.run("Setting your new password…", { Account.recoverFinish(c, tk, p1, k) }) { r ->
                                            r.onSuccess {
                                                ticket = null
                                                user = tk.user
                                                clearSecrets()
                                                info = "Password changed. Sign in with your new password."
                                                nav.popAll()
                                            }.onFailure {
                                                if ((it as? AccountError)?.kind == AccountFail.SIGNED_OUT) {
                                                    // The recovery session ran out: start again from the code.
                                                    ticket = null
                                                    clearSecrets()
                                                    info = Account.message(it)
                                                    nav.popAll()
                                                } else error = Account.message(it)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * One gate screen as a [SlideNav] layer ([index] -1: the sign-in screen under the pages): a back
 * arrow ([onBack]), "de-doom", the big title, an optional line under it and the fields, all moving together.
 */
@Composable
private fun GateLayer(
    nav: SlideNav<GatePage>,
    index: Int,
    onBack: (() -> Unit)?,
    label: String,
    lead: String?,
    content: @Composable () -> Unit,
) {
    Box(Modifier.fillMaxSize().slideLayer(nav, nav.roleOf(index)), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier
                .widthIn(max = 560.dp)
                .fillMaxSize()
                .imePadding() // before the scroll: the page gets shorter, so the field in use stays in view
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (onBack != null) {
                Box(Modifier.padding(top = 4.dp)) { FrostArrowButton(FrostArrowDir.BACK, "Back", onClick = onBack) }
            } else {
                Spacer(Modifier.height(72.dp))
            }
            Text("de-doom", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium, color = Pal.text)
            Text(
                label,
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineLarge.copy(fontSize = 38.sp, lineHeight = 44.sp, letterSpacing = (-0.5).sp),
                fontWeight = FontWeight.Bold,
                color = Pal.text,
            )
            if (lead != null) Text(lead, style = MaterialTheme.typography.bodyLarge, color = Pal.dim)
            Spacer(Modifier.height(8.dp))
            content()
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** One point of the intro: an icon, a short title and a line or two. */
@Composable
private fun IntroPoint(g: Glyph, title: String, text: String) {
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        FrostIcon(g, size = 24.dp, modifier = Modifier.padding(top = 2.dp))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Pal.text)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = Pal.dim)
        }
    }
}

@Composable
private fun Notes(error: String, info: String, wait: Long, attention: Boolean = false) {
    if (wait > 0) Text("Too many tries. Wait ${AccountClient.waitText(wait)} and try again.", style = MaterialTheme.typography.bodyMedium, color = Pal.attention)
    val c = LocalContext.current
    Account.serverProblem(c)?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Pal.attention) }
    if (error.isNotEmpty()) Text(error, style = MaterialTheme.typography.bodyMedium, color = if (attention) Pal.attention else Pal.bad)
    if (info.isNotEmpty()) Text(info, style = MaterialTheme.typography.bodyMedium, color = Pal.greenInk)
}

@Composable
private fun Field(value: String, onChange: (String) -> Unit, label: String, enabled: Boolean = true) {
    OutlinedTextField(
        value, onChange,
        label = { Text(label) }, singleLine = true, enabled = enabled,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false, imeAction = ImeAction.Next),
        shape = Corners.field, modifier = Modifier.fillMaxWidth(),
    )
}

/** A password field with an eye to show or hide what was typed. */
@Composable
private fun SecretField(value: String, onChange: (String) -> Unit, label: String, enabled: Boolean = true) {
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value, onChange,
        label = { Text(label) }, singleLine = true, enabled = enabled,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Next),
        trailingIcon = {
            Box(
                Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClickLabel = if (visible) "Hide password" else "Show password") { visible = !visible },
                contentAlignment = Alignment.Center,
            ) { FrostIcon(Glyph.EYE, size = 22.dp, ink = if (visible) Pal.greenInk else Pal.dim) }
        },
        shape = Corners.field, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
    )
}
