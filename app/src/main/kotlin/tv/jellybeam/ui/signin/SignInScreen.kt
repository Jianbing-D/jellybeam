package tv.jellybeam.ui.signin

import tv.jellybeam.TvDesign
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import tv.jellybeam.AppGraph
import tv.jellybeam.JellybeamTheme
import tv.jellybeam.R
import tv.jellybeam.ui.music.LoadingDots
import tv.jellybeam.ui.focus.requestFocusUntilSuccess
import tv.jellybeam.ui.settings.SectionHeader
import tv.jellybeam.ui.settings.SettingsChip
import tv.jellybeam.ui.theme.JellybeamWordmark
import uniffi.jellybeam_core.DiscoveredServer
import tv.jellybeam.ui.common.JellybeamTextField
import tv.jellybeam.ui.common.tvControlLift

private val SignInPanel = RoundedCornerShape(TvDesign.PanelRadius)
private val SignInControl = RoundedCornerShape(TvDesign.ControlRadius)

/**
 * The sign-in screen: Notte background, Archivo type, fields in a Column (D-pad focus traversal
 * falls out of Compose's default 2D focus search), a Sign in button, and an error card on
 * failure.
 */
@Composable
fun SignInScreen(
    onSignedIn: () -> Unit,
    reauthorizationTarget: ReauthorizationTarget? = null,
    viewModel: SignInViewModel = viewModel(
        factory = SignInViewModelFactory(AppGraph.gateway, AppGraph.strings, reauthorizationTarget),
    ),
) {
    val state by viewModel.state.collectAsState()
    LaunchedEffect(state.signedIn) {
        if (state.signedIn) onSignedIn()
    }

    // LAN server autodetection focus handoff: selecting a discovered row moves focus straight to
    // the Quick Connect button rather than leaving focus on a row that just became inert-looking.
    val firstDiscoveredRowRequester = remember { FocusRequester() }
    val quickConnectRequester = remember { FocusRequester() }
    val focusScope = rememberCoroutineScope()

    // The error card sits just above the primary action button; when it appears, scroll it into
    // view instead of leaving it clipped below the fold (measured bug, docs/13 "sign-in").
    val scrollState = rememberScrollState()
    LaunchedEffect(state.error) {
        if (state.error != null) scrollState.scrollTo(scrollState.maxValue)
    }

    // docs/15 §4: open on Quick Connect, never a text field (it would raise the IME); a discovered
    // server landing later takes focus while the address is untouched.
    LaunchedEffect(Unit) { requestFocusUntilSuccess { quickConnectRequester.requestFocus() } }
    // With every result already saved no row carries the requester, which would retry forever.
    val hasSelectableDiscoveredRow = state.discoveredServers.any { !it.alreadySaved }
    LaunchedEffect(hasSelectableDiscoveredRow) {
        if (hasSelectableDiscoveredRow && !state.serverUrlTouched && reauthorizationTarget == null) {
            requestFocusUntilSuccess { firstDiscoveredRowRequester.requestFocus() }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(JellybeamTheme.Notte),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .padding(horizontal = TvDesign.SafeHorizontal, vertical = TvDesign.SafeVertical)
                .widthIn(max = 510.dp)
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .background(JellybeamTheme.GlassSurface, SignInPanel)
                .border(1.dp, JellybeamTheme.GlassBorder, SignInPanel)
                .padding(TvDesign.SectionGap),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(TvDesign.RowItemGap),
        ) {
            if (reauthorizationTarget == null) {
                JellybeamWordmark(size = 48.sp)
            } else {
                BasicText(
                    text = stringResource(R.string.reauthorize_title),
                    style = TextStyle(
                        fontFamily = JellybeamTheme.Archivo,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.02).em,
                        color = JellybeamTheme.Panna,
                        fontSize = TvDesign.Hero,
                    ),
                )
            }

            // While pairing the server is fixed: the discovery list and the editable address give way
            // to the address as a plain line, so the code and its status fit one TV screen.
            if (reauthorizationTarget == null && state.quickConnectActive) {
                JellybeamReadOnlyField(
                    label = stringResource(R.string.sign_in_server_url_label),
                    value = state.serverUrl,
                )
            } else if (reauthorizationTarget == null) {
                DiscoverySection(
                    state = state,
                    firstRowRequester = firstDiscoveredRowRequester,
                    onSelect = { server ->
                        viewModel.selectDiscoveredServer(server)
                        focusScope.launch { requestFocusUntilSuccess { quickConnectRequester.requestFocus() } }
                    },
                    // The retried chip leaves composition; without a seed the framework would pick the text field.
                    onRetry = {
                        viewModel.retryDiscovery()
                        focusScope.launch { requestFocusUntilSuccess { quickConnectRequester.requestFocus() } }
                    },
                )
                JellybeamTextField(
                    label = stringResource(R.string.sign_in_server_url_label),
                    value = state.serverUrl,
                    onValueChange = viewModel::onServerUrlChange,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                )
            } else {
                JellybeamReadOnlyField(
                    label = stringResource(R.string.sign_in_server_url_label),
                    value = state.serverUrl,
                )
                BasicText(
                    text = stringResource(R.string.reauthorize_explanation),
                    style = TextStyle(
                        fontFamily = JellybeamTheme.Archivo,
                        color = JellybeamTheme.Grigio,
                        fontSize = 14.sp,
                    ),
                )
            }

            SignInButton(
                text = stringResource(
                    if (state.quickConnectActive) R.string.quick_connect_use_password
                    else R.string.quick_connect_button,
                ),
                inert = state.isSigningIn,
                onClick = viewModel::toggleQuickConnect,
                modifier = Modifier.focusRequester(quickConnectRequester),
            )

            if (state.quickConnectActive) {
                state.quickConnectCode?.let { code ->
                    Column(
                        Modifier.fillMaxWidth()
                            .background(JellybeamTheme.GlassSurface, SignInControl)
                            .border(1.dp, JellybeamTheme.GlassBorder, SignInControl)
                            .padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        // docs/brand.md §5: the watching mascot marks the pairing screen.
                        Image(
                            painter = painterResource(R.drawable.jb_mascot_watching),
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.height(96.dp).padding(bottom = 8.dp),
                        )
                        BasicText(
                            text = stringResource(R.string.quick_connect_code_label),
                            style = TextStyle(fontFamily = JellybeamTheme.Archivo, color = JellybeamTheme.Panna2, fontSize = TvDesign.Caption),
                        )
                        BasicText(
                            text = code,
                            style = TextStyle(
                                fontFamily = JellybeamTheme.MartianMono,
                                fontWeight = FontWeight.Bold,
                                color = JellybeamTheme.Panna,
                                fontSize = TvDesign.Hero,
                            ),
                        )
                        BasicText(
                            text = stringResource(R.string.quick_connect_instructions),
                            style = TextStyle(fontFamily = JellybeamTheme.Archivo, color = JellybeamTheme.Panna2, fontSize = TvDesign.Body,
                                textAlign = TextAlign.Center),
                        )
                    }
                }
                if (state.isQuickConnecting) {
                    BasicText(
                        text = stringResource(
                            if (state.quickConnectCode == null) R.string.quick_connect_starting
                            else R.string.quick_connect_waiting,
                        ),
                        style = TextStyle(fontFamily = JellybeamTheme.Archivo, color = JellybeamTheme.Grigio, fontSize = 14.sp),
                    )
                } else if (state.error != null) {
                    state.error?.let { SignInErrorCard(it) }
                    SignInButton(
                        text = stringResource(R.string.quick_connect_retry),
                        onClick = viewModel::retryQuickConnect,
                    )
                }
            } else {
                JellybeamTextField(
                    label = stringResource(R.string.sign_in_username_label),
                    value = state.username,
                    onValueChange = viewModel::onUsernameChange,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Next),
                )
                JellybeamTextField(
                    label = stringResource(R.string.sign_in_password_label),
                    value = state.password,
                    onValueChange = viewModel::onPasswordChange,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { viewModel.signIn() }),
                )
                state.error?.let { SignInErrorCard(it) }
                SignInButton(
                    text = stringResource(
                        if (reauthorizationTarget == null) R.string.sign_in_button
                        else R.string.reauthorize_button,
                    ),
                    inert = state.isSigningIn,
                    onClick = viewModel::signIn,
                )
                if (state.isSigningIn) {
                    BasicText(
                        text = stringResource(
                            if (reauthorizationTarget == null) R.string.sign_in_signing_in
                            else R.string.reauthorizing,
                        ),
                        style = TextStyle(fontFamily = JellybeamTheme.Archivo, color = JellybeamTheme.Grigio, fontSize = 14.sp),
                    )
                }
            }
        }
    }
}

/** The sign-in error card: always the element directly above the primary action button, in both
 * password and Quick Connect mode (docs/13 "sign-in"). Multi-line -- no [BasicText.maxLines]. */
@Composable
private fun SignInErrorCard(error: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(JellybeamTheme.GlassSurface, SignInControl)
            .border(1.dp, JellybeamTheme.UpdateError, SignInControl)
            .padding(16.dp),
    ) {
        BasicText(
            text = error,
            style = TextStyle(fontFamily = JellybeamTheme.Archivo, color = JellybeamTheme.Panna, fontSize = 14.sp),
        )
    }
}

@Composable
private fun JellybeamReadOnlyField(label: String, value: String) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        BasicText(
            text = label,
            style = TextStyle(fontFamily = JellybeamTheme.Archivo, color = JellybeamTheme.Grigio, fontSize = TvDesign.Caption),
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(JellybeamTheme.GlassSurface, SignInControl)
                .border(1.dp, JellybeamTheme.GlassBorder, SignInControl)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            BasicText(
                text = value,
                style = TextStyle(fontFamily = JellybeamTheme.Archivo, color = JellybeamTheme.Panna, fontSize = 16.sp),
            )
        }
    }
}

/** docs/15 §4: [inert] keeps the button focusable while its action runs but ignores Select and mutes it. */
@Composable
private fun SignInButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, inert: Boolean = false) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val background = if (isFocused) JellybeamTheme.Panna else JellybeamTheme.GlassSurface
    val textColor = when {
        isFocused -> JellybeamTheme.Notte
        inert -> JellybeamTheme.Grigio
        else -> JellybeamTheme.Panna
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .tvControlLift(isFocused, SignInControl)
            .background(background, SignInControl)
            .then(
                if (!isFocused) {
                    Modifier.border(1.dp, JellybeamTheme.GlassBorder, SignInControl)
                } else {
                    Modifier
                },
            )
            .semantics { if (inert) disabled() }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = { if (!inert) onClick() },
            )
            .padding(horizontal = 18.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = text,
            style = TextStyle(fontFamily = JellybeamTheme.Archivo, fontWeight = FontWeight.SemiBold, color = textColor,
                fontSize = TvDesign.Body, textAlign = TextAlign.Center),
        )
    }
}

// -- LAN server autodetection -------------------------------------------
// Strictly an accelerator: never delays render, never gates the manual URL field.

/**
 * The section rendered above the manual server URL field, only when there's no
 * [ReauthorizationTarget]: searching with nothing yet (pulsing-dots loader), one or more results
 * (header + rows + retry chip), or finished empty (just the retry chip).
 */
@Composable
private fun DiscoverySection(
    state: SignInUiState,
    firstRowRequester: FocusRequester,
    onSelect: (DiscoveredServer) -> Unit,
    onRetry: () -> Unit,
) {
    when {
        state.isDiscovering && state.discoveredServers.isEmpty() -> {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LoadingDots()
                BasicText(
                    text = stringResource(R.string.sign_in_discovery_searching),
                    style = TextStyle(fontFamily = JellybeamTheme.Archivo, color = JellybeamTheme.Grigio, fontSize = 13.sp),
                )
            }
        }

        state.discoveredServers.isNotEmpty() -> {
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionHeader(stringResource(R.string.sign_in_discovery_header))
                val firstSelectableIndex = state.discoveredServers.indexOfFirst { !it.alreadySaved }
                state.discoveredServers.forEachIndexed { index, server ->
                    DiscoveredServerRow(
                        server = server,
                        modifier = if (index == firstSelectableIndex) Modifier.focusRequester(firstRowRequester) else Modifier,
                        onSelect = { onSelect(server) },
                    )
                }
                if (!state.isDiscovering) {
                    SettingsChip(
                        label = stringResource(R.string.sign_in_discovery_retry),
                        selected = false,
                        onSelect = onRetry,
                    )
                }
            }
        }

        !state.isDiscovering -> {
            SettingsChip(
                label = stringResource(R.string.sign_in_discovery_retry),
                selected = false,
                onSelect = onRetry,
            )
        }
    }
}

/** One discovered server. [server]'s `name`/`address` render verbatim, never trimmed. A row
 * already [DiscoveredServer.alreadySaved] renders as a read-only row. */
@Composable
private fun DiscoveredServerRow(
    server: DiscoveredServer,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (server.alreadySaved) {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .background(JellybeamTheme.GlassSurface, SignInControl)
                .border(1.dp, JellybeamTheme.GlassBorder, SignInControl)
                .padding(horizontal = 18.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DiscoveredServerLabel(server, saved = true, modifier = Modifier.weight(1f).padding(end = 12.dp))
            BasicText(
                text = stringResource(R.string.sign_in_discovery_saved),
                style = TextStyle(fontFamily = JellybeamTheme.Archivo, color = JellybeamTheme.PannaTertiary, fontSize = TvDesign.Caption),
            )
        }
        return
    }

    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .tvControlLift(isFocused, SignInControl)
            .background(if (isFocused) JellybeamTheme.Panna else JellybeamTheme.GlassSurface, SignInControl)
            .then(if (isFocused) Modifier else Modifier.border(1.dp, JellybeamTheme.GlassBorder, SignInControl))
            .clickable(interactionSource = interactionSource, indication = null, role = Role.Button, onClick = onSelect)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DiscoveredServerLabel(server, saved = false, focused = isFocused)
    }
}

@Composable
private fun DiscoveredServerLabel(server: DiscoveredServer, saved: Boolean, focused: Boolean = false, modifier: Modifier = Modifier) {
    val nameColor = if (focused) JellybeamTheme.Notte else if (saved) JellybeamTheme.PannaTertiary else JellybeamTheme.Panna
    val addressColor = if (focused) JellybeamTheme.SurfacePanel else JellybeamTheme.Panna2
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        BasicText(
            text = server.name,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(fontFamily = JellybeamTheme.Archivo, fontWeight = FontWeight.Medium, color = nameColor, fontSize = 16.sp),
        )
        BasicText(
            text = server.address,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(fontFamily = JellybeamTheme.MartianMono, color = addressColor, fontSize = TvDesign.Caption),
        )
    }
}
