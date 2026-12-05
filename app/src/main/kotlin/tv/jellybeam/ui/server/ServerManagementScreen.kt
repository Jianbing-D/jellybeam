package tv.jellybeam.ui.server

import tv.jellybeam.TvDesign
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import tv.jellybeam.JellybeamTheme
import tv.jellybeam.R
import tv.jellybeam.data.identity
import tv.jellybeam.ui.common.tvControlLift
import tv.jellybeam.ui.common.tvLiquidGlass
import tv.jellybeam.ui.common.tvPressTracker
import tv.jellybeam.ui.focus.latestBringIntoView
import tv.jellybeam.ui.focus.requestFocusUntilSuccess
import tv.jellybeam.ui.nav.accountDrawerLabel
import uniffi.jellybeam_core.AccountIdentity
import uniffi.jellybeam_core.AccountInfo
import uniffi.jellybeam_core.LockStep

private val ServerControl = RoundedCornerShape(TvDesign.ControlRadius)
private val ServerPanel = RoundedCornerShape(TvDesign.PanelRadius)

internal fun Modifier.serverPanel(): Modifier =
    background(JellybeamTheme.GlassSurface, ServerPanel)
        .border(1.dp, JellybeamTheme.GlassBorder, ServerPanel)

@Composable
private fun Modifier.serverPage(): Modifier {
    val scrollState = rememberScrollState()
    return padding(horizontal = TvDesign.SafeHorizontal, vertical = TvDesign.SafeVertical)
        .widthIn(max = 680.dp)
        .fillMaxWidth()
        .verticalScroll(scrollState)
        .latestBringIntoView(scrollState)
        .tvLiquidGlass(cornerRadius = TvDesign.PanelRadius, tint = JellybeamTheme.Surface.copy(alpha = 0.92f))
        .padding(TvDesign.SectionGap)
}

/** Dedicated D-pad surface for saved-account management. Selecting a row opens safe account actions
 * first; removal requires confirmation. Server URLs and usernames render
 * verbatim, matching the drawer. Any unlocked account can be locked; only [lockAccount], the active account while it is on screen, can drop its lock (docs/33 §1).
 */
@Composable
fun ServerManagementScreen(
    accounts: List<AccountInfo>,
    activeAccountIndex: UInt?,
    removingIndex: UInt?,
    error: String?,
    lockAccount: AccountIdentity?,
    onReauthorize: (UInt) -> Unit,
    onRemove: (UInt) -> Unit,
    onSetLock: (AccountInfo, List<LockStep>) -> Unit,
    onRemoveLock: (AccountInfo) -> Unit,
    onClose: () -> Unit,
) {
    var selected by remember { mutableStateOf<AccountInfo?>(null) }
    var sub by remember { mutableStateOf<AccountSub?>(null) }
    // docs/33 §1: the sub-screen that just closed, so the actions list puts focus back on the lock row.
    var closed by remember { mutableStateOf<AccountSub?>(null) }
    val selectedIndex = selectedAccountIndex(accounts, selected)

    fun closeSub() {
        closed = sub
        sub = null
    }

    BackHandler {
        when {
            removingIndex != null -> Unit
            selectedIndex == null -> onClose()
            sub != null -> closeSub()
            else -> selected = null
        }
    }

    Box(
        modifier = Modifier.fillMaxSize().background(JellybeamTheme.Notte),
        contentAlignment = Alignment.Center,
    ) {
        if (selectedIndex == null) {
            ServerList(
                accounts = accounts,
                activeAccountIndex = activeAccountIndex,
                onSelect = { index ->
                    selected = accounts.getOrNull(index.toInt())
                    sub = null
                    closed = null
                },
                onClose = onClose,
            )
        } else {
            val account = accounts[selectedIndex.toInt()]
            if (sub == AccountSub.Lock) {
                LockSetFlow(
                    account = account,
                    onSet = { steps ->
                        onSetLock(account, steps)
                        // Focus lands on Reauthorize: the lock row may vanish or turn into Remove lock under a habit OK.
                        closed = null
                        sub = null
                    },
                    onCancel = ::closeSub,
                )
            } else {
                AccountActions(
                    account = account,
                    isActive = selectedIndex == activeAccountIndex,
                    lockRow = !account.locked || account.identity == lockAccount,
                    error = error,
                    initialFocus = closed,
                    confirmationVisible = sub != null,
                    onReauthorize = { onReauthorize(selectedIndex) },
                    onLock = { sub = AccountSub.Lock },
                    onRemoveLock = { sub = AccountSub.RemoveLock },
                    onRemove = { sub = AccountSub.Remove },
                    onCancel = { selected = null },
                )
                when (sub) {
                    AccountSub.Remove -> ServerConfirmation(
                        title = stringResource(R.string.server_remove_title),
                        account = account,
                        warnings = listOfNotNull(
                            stringResource(R.string.server_remove_warning),
                            if (selectedIndex == activeAccountIndex) stringResource(R.string.server_remove_active_warning) else null,
                        ),
                        removing = removingIndex != null,
                        error = error,
                        onCancel = ::closeSub,
                        onConfirm = { onRemove(selectedIndex) },
                    )
                    AccountSub.RemoveLock -> ServerConfirmation(
                        title = stringResource(R.string.server_lock_remove),
                        account = account,
                        onCancel = ::closeSub,
                        onConfirm = {
                            if (account.locked && account.identity == lockAccount) onRemoveLock(account)
                            // Removal can change the lock row into Set Lock; return to a stable action.
                            closed = null
                            sub = null
                        },
                    )
                    else -> Unit
                }
            }
        }
    }
}

/** The screen over one account's actions: the removal confirmation, or the lock set flow (docs/33 §1). */
private enum class AccountSub { Remove, Lock, RemoveLock }

/** Where [account] sits in this list now, matched by server and user; -1 once it is gone. */
internal fun List<AccountInfo>.indexOfAccount(account: AccountInfo): Int =
    indexOfFirst { it.identity == account.identity }

/** The [selected] account's index in [accounts] now, or `null` once it is gone: a removal shifts
 * the list, so a selection held by position would land on the next account, Remove still focused.
 */
internal fun selectedAccountIndex(accounts: List<AccountInfo>, selected: AccountInfo?): UInt? =
    selected?.let(accounts::indexOfAccount)?.takeIf { it >= 0 }?.toUInt()

@Composable
private fun AccountActions(
    account: AccountInfo,
    isActive: Boolean,
    lockRow: Boolean,
    error: String?,
    initialFocus: AccountSub?,
    confirmationVisible: Boolean,
    onReauthorize: () -> Unit,
    onLock: () -> Unit,
    onRemoveLock: () -> Unit,
    onRemove: () -> Unit,
    onCancel: () -> Unit,
) {
    val firstRequester = remember { FocusRequester() }
    LaunchedEffect(initialFocus, confirmationVisible) {
        if (!confirmationVisible) requestFocusUntilSuccess { firstRequester.requestFocus() }
    }
    val target = when {
        initialFocus == AccountSub.Remove -> AccountSub.Remove
        lockRow && (initialFocus == AccountSub.Lock || initialFocus == AccountSub.RemoveLock) -> AccountSub.Lock
        else -> null
    }
    val entry = { row: AccountSub? -> if (target == row) Modifier.focusRequester(firstRequester) else Modifier }
    Column(
        modifier = Modifier.serverPage(),
        verticalArrangement = Arrangement.spacedBy(TvDesign.RowGap),
    ) {
        ServerHeading(stringResource(R.string.server_account_actions_title), account)
        val switchToRemove = stringResource(R.string.server_lock_switch_to_remove).takeIf { !lockRow && !isActive }
        // A failed lock edit shows in place of the status line.
        (error ?: listOfNotNull(accountStatus(isActive, account.locked), switchToRemove).joinToString(" · ").ifEmpty { null })?.let {
            BasicText(text = it, style = serverDescription(if (error == null) JellybeamTheme.Panna2 else JellybeamTheme.UpdateError))
        }
        ServerAction(
            text = stringResource(R.string.server_reauthorize),
            detail = stringResource(R.string.server_reauthorize_detail),
            modifier = entry(null),
            onClick = onReauthorize,
        )
        if (lockRow) {
            ServerAction(
                text = stringResource(if (account.locked) R.string.server_lock_remove else R.string.server_lock_set),
                modifier = entry(AccountSub.Lock),
                destructive = account.locked,
                onClick = if (account.locked) onRemoveLock else onLock,
            )
        }
        ServerAction(
            text = stringResource(R.string.server_remove_confirm),
            modifier = entry(AccountSub.Remove),
            destructive = true,
            onClick = onRemove,
        )
        ServerAction(
            text = stringResource(R.string.server_remove_cancel),
            onClick = onCancel,
        )
    }
}

@Composable
private fun ServerList(
    accounts: List<AccountInfo>,
    activeAccountIndex: UInt?,
    onSelect: (UInt) -> Unit,
    onClose: () -> Unit,
) {
    val firstRequester = remember(accounts) { FocusRequester() }
    LaunchedEffect(accounts) { requestFocusUntilSuccess { firstRequester.requestFocus() } }

    Column(
        modifier = Modifier.serverPage(),
        verticalArrangement = Arrangement.spacedBy(TvDesign.RowGap),
    ) {
        ServerHeading(stringResource(R.string.server_management_title))
        BasicText(
            text = stringResource(R.string.server_management_hint),
            style = serverDescription(),
        )
        AccountRows(accounts, activeAccountIndex, Modifier.focusRequester(firstRequester), onSelect)
        ServerAction(
            text = stringResource(R.string.server_management_done),
            modifier = if (accounts.isEmpty()) Modifier.focusRequester(firstRequester) else Modifier,
            onClick = onClose,
        )
    }
}

/** One row per account, name verbatim; the detail says Active and/or Locked. [firstModifier] goes on the first row. */
@Composable
internal fun AccountRows(
    accounts: List<AccountInfo>,
    activeAccountIndex: UInt?,
    firstModifier: Modifier = Modifier,
    onSelect: (UInt) -> Unit,
) {
    accounts.forEachIndexed { index, account ->
        ServerAction(
            text = accountDrawerLabel(account),
            detail = accountStatus(index.toUInt() == activeAccountIndex, account.locked),
            modifier = if (index == 0) firstModifier else Modifier,
            onClick = { onSelect(index.toUInt()) },
        )
    }
}

/** "Active", "Locked" or both; `null` for neither. */
@Composable
private fun accountStatus(active: Boolean, locked: Boolean): String? = listOfNotNull(
    if (active) stringResource(R.string.server_management_active) else null,
    if (locked) stringResource(R.string.server_management_locked) else null,
).joinToString(" · ").ifEmpty { null }

/** docs/33 §1: take a pattern, then take it again, each ended with OK; a mismatch shakes and starts over with a note. */
@Composable
private fun LockSetFlow(account: AccountInfo, onSet: (List<LockStep>) -> Unit, onCancel: () -> Unit) {
    var first by remember { mutableStateOf<List<LockStep>?>(null) }
    var mismatch by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier.serverPage(),
        verticalArrangement = Arrangement.spacedBy(TvDesign.RowItemGap),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ServerHeading(stringResource(if (first == null) R.string.lock_set_enter else R.string.lock_set_confirm), account)
        // A fresh pad per step.
        key(first == null) {
            PatternPad(
                modifier = Modifier.patternFocusSurface(),
                take = { steps ->
                    val expected = first
                    if (expected == null) {
                        first = steps
                        mismatch = false
                    } else if (expected == steps) {
                        onSet(steps)
                    }
                    expected == null || expected == steps
                },
                onCancel = onCancel,
                caption = when {
                    mismatch -> stringResource(R.string.lock_mismatch)
                    first == null -> stringResource(R.string.lock_set_steps, MIN_STEPS, MAX_STEPS)
                    else -> stringResource(R.string.lock_set_repeat)
                },
                onMissed = {
                    first = null
                    mismatch = true
                },
            )
        }
    }
}

/** A screen's title and, under it, the account it acts on, name verbatim. */
@Composable
internal fun ServerHeading(title: String, account: AccountInfo? = null) {
    BasicText(
        text = title,
        style = TextStyle(fontFamily = JellybeamTheme.Archivo, fontWeight = FontWeight.Bold, letterSpacing = (-0.02).em, color = JellybeamTheme.Panna, fontSize = TvDesign.Hero),
    )
    account?.let {
        BasicText(
            text = accountDrawerLabel(it),
            style = serverDescription(),
        )
    }
}

private fun serverDescription(ink: Color = JellybeamTheme.Panna2) =
    TextStyle(fontFamily = JellybeamTheme.Archivo, color = ink, fontSize = TvDesign.Body)

@Composable
private fun ServerConfirmation(
    title: String,
    account: AccountInfo,
    warnings: List<String> = emptyList(),
    removing: Boolean = false,
    error: String? = null,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    ServerConfirmationDialog(
        title = title,
        confirm = stringResource(if (removing) R.string.server_removing else R.string.server_remove_confirm),
        busy = removing,
        onCancel = onCancel,
        onConfirm = onConfirm,
    ) {
        BasicText(accountDrawerLabel(account), style = serverDescription())
        warnings.forEach { BasicText(it, style = serverDescription()) }
        error?.let { BasicText(it, style = serverDescription(JellybeamTheme.UpdateError)) }
    }
}

/** A destructive modal starts on Cancel and ignores dismissal while it is busy. */
@Composable
internal fun ServerConfirmationDialog(
    title: String,
    confirm: String,
    busy: Boolean = false,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
    content: @Composable () -> Unit,
) {
    val cancelRequester = remember { FocusRequester() }
    Dialog(
        onDismissRequest = { if (!busy) onCancel() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        LaunchedEffect(Unit) { requestFocusUntilSuccess { cancelRequester.requestFocus() } }
        val dialogScrollState = rememberScrollState()
        Column(
            modifier = Modifier
                .padding(horizontal = TvDesign.SafeHorizontal, vertical = TvDesign.SafeVertical)
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .verticalScroll(dialogScrollState)
                .latestBringIntoView(dialogScrollState)
                .tvLiquidGlass(cornerRadius = TvDesign.PanelRadius, tint = JellybeamTheme.Surface.copy(alpha = 0.92f))
                .padding(TvDesign.SectionGap),
            verticalArrangement = Arrangement.spacedBy(TvDesign.RowGap),
        ) {
            BasicText(
                title,
                style = TextStyle(fontFamily = JellybeamTheme.Archivo, color = JellybeamTheme.Panna,
                    fontSize = TvDesign.Title, fontWeight = FontWeight.SemiBold),
            )
            content()
            Row(horizontalArrangement = Arrangement.spacedBy(TvDesign.RowGap)) {
                ServerAction(
                    text = stringResource(R.string.server_remove_cancel),
                    inert = busy,
                    modifier = Modifier.weight(1f).focusRequester(cancelRequester),
                    onClick = onCancel,
                )
                ServerAction(
                    text = confirm,
                    inert = busy,
                    modifier = Modifier.weight(1f),
                    destructive = true,
                    onClick = onConfirm,
                )
            }
        }
    }
}

/** The pattern pad captures directional keys, so its active entry state remains visibly outlined. */
@Composable
internal fun Modifier.patternFocusSurface(): Modifier {
    var focused by remember { mutableStateOf(false) }
    return this.fillMaxWidth()
        .onFocusChanged { focused = it.isFocused }
        .background(if (focused) JellybeamTheme.GlassSelected else JellybeamTheme.GlassSurface, ServerControl)
        .border(1.dp, if (focused) JellybeamTheme.Panna else JellybeamTheme.GlassBorder, ServerControl)
        .padding(horizontal = 12.dp, vertical = 14.dp)
}

/** [inert] keeps a busy action focusable but ignores Select and mutes it (docs/15 §4). */
@Composable
internal fun ServerAction(
    text: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    inert: Boolean = false,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    var pressed by remember { mutableStateOf(false) }
    if (!focused && pressed) pressed = false
    val background = if (focused) JellybeamTheme.Panna else JellybeamTheme.GlassSurface
    val foreground = when {
        focused -> JellybeamTheme.Notte
        inert -> JellybeamTheme.Grigio
        destructive -> JellybeamTheme.UpdateError
        else -> JellybeamTheme.Panna
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .let { if (!inert) it.tvPressTracker(onPressedChange = { p -> pressed = p }) else it }
            .tvControlLift(focused, ServerControl, pressed = pressed)
            .background(background, ServerControl)
            .then(if (focused) Modifier else Modifier.border(1.dp, JellybeamTheme.GlassBorder, ServerControl))
            .semantics { if (inert) disabled() }
            .clickable(
                interactionSource = interactions,
                indication = null,
                role = Role.Button,
                onClick = { if (!inert) onClick() },
            )
            .padding(horizontal = 18.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            text = text,
            modifier = Modifier.weight(1f),
            style = TextStyle(
                fontFamily = JellybeamTheme.Archivo,
                fontWeight = FontWeight.SemiBold,
                color = foreground,
                fontSize = TvDesign.Body,
            ),
        )
        detail?.let {
            BasicText(
                text = it,
                style = TextStyle(
                    fontFamily = JellybeamTheme.Archivo,
                    color = if (focused) JellybeamTheme.SurfacePanel else JellybeamTheme.Panna2,
                    fontSize = TvDesign.Caption,
                    textAlign = androidx.compose.ui.text.style.TextAlign.End,
                ),
            )
        }
    }
}
