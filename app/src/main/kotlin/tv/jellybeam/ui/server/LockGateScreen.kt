package tv.jellybeam.ui.server

import androidx.compose.foundation.layout.padding
import tv.jellybeam.TvDesign
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import tv.jellybeam.JellybeamTheme
import tv.jellybeam.R
import uniffi.jellybeam_core.AccountInfo
import uniffi.jellybeam_core.LockAttempt
import uniffi.jellybeam_core.LockStep

/**
 * docs/33 §4: the screen a locked [account] shows until its pattern is entered. Back always leaves ([onBack]),
 * mid-entry and during a wait included. Select on the empty pad moves down to the other accounts and Manage servers, since every arrow
 * is a pattern step. The account name renders verbatim.
 */
@Composable
fun LockGateScreen(
    account: AccountInfo,
    others: List<AccountInfo>,
    submit: suspend (List<LockStep>) -> LockAttempt,
    onAccepted: () -> Unit,
    onPickOther: (AccountInfo) -> Unit,
    onManageServers: () -> Unit,
    onBack: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    Box(Modifier.fillMaxSize().background(JellybeamTheme.Notte), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .padding(horizontal = TvDesign.SafeHorizontal, vertical = TvDesign.SafeVertical)
                .widthIn(max = 680.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .serverPanel()
                .padding(TvDesign.SectionGap),
            verticalArrangement = Arrangement.spacedBy(TvDesign.RowGap),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ServerHeading(stringResource(R.string.server_management_locked), account)
            PatternPad(
                modifier = Modifier.patternFocusSurface(),
                submit = submit,
                onAccepted = { onAccepted() },
                onCancel = onBack,
                caption = stringResource(R.string.lock_gate_prompt),
                onOptions = { focusManager.moveFocus(FocusDirection.Down) },
            )
            if (others.isNotEmpty()) {
                BasicText(
                    text = stringResource(R.string.lock_gate_other_servers),
                    modifier = Modifier.align(Alignment.Start).padding(start = 4.dp, top = 8.dp),
                    style = TextStyle(fontFamily = JellybeamTheme.Archivo, color = JellybeamTheme.Panna2,
                        fontSize = TvDesign.Body, fontWeight = FontWeight.SemiBold),
                )
                AccountRows(others, activeAccountIndex = null) { onPickOther(others[it.toInt()]) }
            }
            ServerAction(text = stringResource(R.string.drawer_manage_servers), onClick = onManageServers)
        }
    }
}
