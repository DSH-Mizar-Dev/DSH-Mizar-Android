package me.shirazu.dshmizar.ui.conversation

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.shirazu.dshmizar.AppViewModel
import me.shirazu.dshmizar.FilePreviewPolicy
import me.shirazu.dshmizar.ComposerNotice
import me.shirazu.dshmizar.R
import me.shirazu.dshmizar.UiState
import me.shirazu.dshmizar.domain.InterfaceTourAnchor
import me.shirazu.dshmizar.domain.InterfaceTourBlocker
import me.shirazu.dshmizar.domain.LiveTurnView
import me.shirazu.dshmizar.domain.SessionAttachmentPreview
import me.shirazu.dshmizar.stageAttachment
import me.shirazu.dshmizar.ui.LocalAppPreferences
import me.shirazu.dshmizar.ui.MizarColors
import me.shirazu.dshmizar.ui.design.AnchoredPopover
import me.shirazu.dshmizar.ui.design.Glass
import me.shirazu.dshmizar.ui.design.GlassCircleLabel
import me.shirazu.dshmizar.ui.design.Motion
import me.shirazu.dshmizar.ui.design.NumericText
import me.shirazu.dshmizar.ui.design.PopoverSize
import me.shirazu.dshmizar.ui.design.Radius
import me.shirazu.dshmizar.ui.design.Transitions
import me.shirazu.dshmizar.ui.design.glassCapsule
import me.shirazu.dshmizar.ui.design.glassCard
import me.shirazu.dshmizar.ui.design.pressable
import me.shirazu.dshmizar.ui.design.shapedClickable
import me.shirazu.dshmizar.ui.shell.ReportInterfaceTourBlocker
import me.shirazu.dshmizar.ui.shell.interfaceTourAnchor
import me.shirazu.mizar.kit.ConversationItem
import me.shirazu.mizar.kit.ConversationTurn
import me.shirazu.mizar.kit.NarrativeFlow
import me.shirazu.mizar.kit.NarrativeState
import me.shirazu.mizar.kit.WorkspaceGitFileDiff

/**
 * One conversation: what was said, what is waiting for an answer, and the composer.
 *
 * The running-turn clock ticks here rather than being re-read from the host: an
 * elapsed time is arithmetic on a timestamp that has not changed, and asking the
 * host once a second would put a request behind every visible second.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionScreen(
    model: AppViewModel,
    state: UiState,
    onOpenSidebar: () -> Unit = {},
    /** Open the right-hand plane on one of its pages (subagents, a file preview). */
    onOpenSide: (me.shirazu.dshmizar.ui.shell.SidePage) -> Unit = {},
    // Tapping the title opens the turn index, as it does on iOS: the two drawers are
    // mirrors, and this is the mirror of the menu button.
    onOpenIndex: () -> Unit = {},
    // The shell owns these two: the turn index scrolls this list, and highlights the
    // turn it scrolled to. Null means "make your own", which is what every other
    // caller wants.
    listState: androidx.compose.foundation.lazy.LazyListState? = null,
    highlightTurn: Int? = null,
    // A drawer is out in front of the conversation: back belongs to the drawer, not
    // to leaving the session.
    drawerOpen: Boolean = false,
    /**
     * The state channel's view of the running turn, or null when the host has no
     * channel / nothing is subscribed. Null keeps the history rendering untouched.
     */
    liveTurn: me.shirazu.dshmizar.domain.LiveTurnView? = null,
    /** Inline pictures in messages; null draws them as a caption (no request). */
    conversationImages: ConversationImagePresenter? = null,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val platformUriHandler = LocalUriHandler.current
    val appPreferences = LocalAppPreferences.current
    val keyboard = LocalSoftwareKeyboardController.current
    // The photo picker returns with no permission prompt; files go through the
    // document picker. Both stage into the app cache before the upload starts.
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            val staged = stageAttachment(context, uri, image = true) ?: return@launch
            model.addAttachment(
                file = staged.file,
                name = staged.name,
                kind = staged.kind,
                mediaType = staged.mediaType,
                pixelWidth = staged.pixelWidth,
                pixelHeight = staged.pixelHeight,
                displayFile = staged.displayFile,
                thumbnailFile = staged.thumbnailFile,
            )
        }
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            val staged = stageAttachment(context, uri, image = false) ?: return@launch
            model.addAttachment(
                file = staged.file,
                name = staged.name,
                kind = staged.kind,
                mediaType = staged.mediaType,
                pixelWidth = staged.pixelWidth,
                pixelHeight = staged.pixelHeight,
                displayFile = staged.displayFile,
                thumbnailFile = staged.thumbnailFile,
            )
        }
    }
    val dictationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            model.showComposerNotice(ComposerNotice.DICTATION_NEEDS_PERMISSION)
        }
    }
    val snackbar = remember { SnackbarHostState() }
    val clipboard = LocalClipboardManager.current
    val copiedMessage = stringResource(R.string.copied)
    val draftMessage = stringResource(R.string.message_moved_to_draft)
    val localFileUriHandler = remember(platformUriHandler, state.selectedSessionId) {
        object : UriHandler {
            override fun openUri(uri: String) {
                if (FilePreviewPolicy.isLocalFileLink(uri)) {
                    val name = FilePreviewPolicy.fileName(uri)
                    if (FilePreviewPolicy.isSupported(name)) {
                        model.openFilePreview(FilePreviewPolicy.localPath(uri), name)
                    }
                } else {
                    platformUriHandler.openUri(uri)
                }
            }
        }
    }
    // Whole-message copy. Selecting inside a bubble is for fragments and it is fiddly
    // with a thumb; "take the answer" is the common action and deserves one tap.
    val onCopy: (String) -> Unit = { text ->
        clipboard.setText(AnnotatedString(text))
        scope.launch { snackbar.showSnackbar(copiedMessage) }
    }
    val list = listState ?: rememberLazyListState()
    val hostSuggestion = state.hostTools.enhancement.suggestion
    LaunchedEffect(
        hostSuggestion?.sessionId,
        hostSuggestion?.originalDraft,
        hostSuggestion?.text,
        state.selectedSessionId,
    ) {
        val suggestion = hostSuggestion ?: return@LaunchedEffect
        if (suggestion.sessionId == state.selectedSessionId &&
            state.composer.draft == suggestion.originalDraft
        ) {
            model.replaceComposerDraft(suggestion.text)
        }
        model.consumeHostPromptSuggestion()
    }
    // Whether the field holds the keyboard, so the dock can tuck into a pill.
    var composerFocused by remember { mutableStateOf(false) }
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    var showingPermissions by remember { mutableStateOf(false) }
    ReportInterfaceTourBlocker(InterfaceTourBlocker.SESSION_POPOVER, showingPermissions)
    // The host sends subagent rows with the ordinary session list; the sidebar hides
    // them, but this conversation's children are exactly what the panel shows.
    val subagents = state.sessions.filter {
        it.isSubagent && it.parentSessionId == state.selectedSessionId
    }
    var now by remember { androidx.compose.runtime.mutableLongStateOf(System.currentTimeMillis()) }

    // The dock state and its one-active reducer. Reading the delegated local below
    // from callbacks always sees the remembered state object, never a stale copy.
    var statusDock by remember { mutableStateOf(SessionStatusDockState()) }
    val onStatusDockAction: (SessionStatusDockAction) -> Unit = { action ->
        val wasGitExpanded = statusDock.expandedKind == SessionStatusCardKind.GIT
        val next = SessionStatusDockReducer.reduce(statusDock, action)
        statusDock = next
        if (!wasGitExpanded && next.expandedKind == SessionStatusCardKind.GIT) {
            model.loadWorkspaceGitDetail()
        }
    }

    val hostToolsCurrent = state.hostTools.connected &&
        state.hostTools.hostId == state.host?.hostId &&
        state.hostTools.sessionId == state.selectedSessionId
    val statusGoalPlan = state.hostTools.goalPlan?.takeIf { hostToolsCurrent }
    val statusWorkspaceGit = state.hostTools.workspaceGit?.takeIf { hostToolsCurrent }
    val remoteDelegations = remember(state.narrative) {
        SubagentsProjection.collectRemoteDelegations(state.narrative)
    }
    val statusInteractions = SessionStatusInteractions(
        approvals = state.pending?.approvals?.size ?: 0,
        questions = state.pending?.questions?.size ?: 0,
    )
    val statusGitCard = WorkspaceGitCardState(
        unlocked = state.gitDetailUnlocked,
        detail = state.workspaceGitDetail,
        loading = state.workspaceGitDetailLoading,
        error = state.workspaceGitDetailError,
        diff = state.workspaceGitDiff,
        diffLoading = state.workspaceGitDiffLoading,
        diffError = state.workspaceGitDiffError,
    )

    LaunchedEffect(state.selectedSessionId, state.provenance?.delegationId) {
        onStatusDockAction(
            SessionStatusDockAction.SessionChanged(
                sessionId = state.selectedSessionId,
                provenance = state.provenance,
            ),
        )
    }
    LaunchedEffect(composerFocused) {
        if (composerFocused) onStatusDockAction(SessionStatusDockAction.KeyboardShown)
    }
    LaunchedEffect(state.selectedSessionId, subagents.map { it.sessionId }) {
        if (subagents.isNotEmpty()) model.loadSubagentTitles()
    }
    LaunchedEffect(
        state.filePreview.open,
        state.filePreview.path,
        state.filePreview.sessionId,
        state.selectedSessionId,
        state.gitDetailUnlocked,
    ) {
        val current = model.state.value.filePreview
        if (current.open &&
            current.sessionId == state.selectedSessionId &&
            state.gitDetailUnlocked
        ) {
            model.loadWorkspaceGitDetail()
        }
    }

    BackHandler(enabled = !drawerOpen) { model.selectSession(null) }

    // The catalogs behind the model and permission sheets. Loaded here rather than
    // when a sheet opens: a sheet that has to fetch before it can draw shows a spinner
    // for as long as the round trip takes, and on the device that looked like a sheet
    // that never loads at all. The model already skips a second fetch.
    LaunchedEffect(state.selectedSessionId) {
        if (state.selectedSessionId != null) model.loadCatalogs()
    }
    LaunchedEffect(state.composer.scope) {
        if (state.composer.scope != null) model.probeComposerEnhancement()
    }

    LaunchedEffect(state.selectedSessionId) {
        val preview = model.state.value.filePreview
        if (preview.open && preview.sessionId != state.selectedSessionId) {
            model.closeFilePreview()
        }
    }

    // One ticker for every running turn on screen, alive only while this is.
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }

    // Follow new output only while the operator is at the bottom. Scrolling up to read
    // something must not be undone by the agent writing its next sentence -- which is
    // exactly what the old unconditional scroll did.
    val atBottom by remember { derivedStateOf { !list.canScrollForward } }
    var counted by remember { mutableIntStateOf(0) }
    var waitingNew by remember { mutableIntStateOf(0) }
    // Nothing is drawn until the first load is parked at the end: the operator opens a
    // conversation and it is already there, rather than watching it slide up from the top.
    var positioned by remember { mutableStateOf(false) }
    // Whether the view should track the end. Kept explicitly because it has to survive
    // changes the operator did not make -- approving a plan removes the card under the
    // transcript, and the newest message was left half cut off without this.
    var following by remember { mutableStateOf(true) }

    /**
     * Whether the operator is following live output.
     *
     * Set at the end of a scroll, never after an append. `atBottom` is a layout fact --
     * appending an item makes `canScrollForward` true on its own -- so using it to
     * decide "should this new item be followed" answered a different question, and the
     * answer arrived after the content had already changed. That is KI-3: sending from
     * the bottom showed "1 new message" instead of following, whenever the previous
     * item was tall enough for the layout pass to land in that order. Opening the
     * keyboard did the same thing by shrinking the viewport.
     *
     * A scroll that ends at the end means follow; a scroll that ends anywhere else
     * means don't. Nothing else may touch it except the first load, which starts over.
     */
    LaunchedEffect(list, appPreferences.scrollDismissesKeyboard) {
        snapshotFlow { list.isScrollInProgress }.collect { scrolling ->
            if (scrolling) {
                if (appPreferences.scrollDismissesKeyboard) keyboard?.hide()
                onStatusDockAction(SessionStatusDockAction.ScrollingStarted)
                return@collect
            }
            following = !list.canScrollForward
            if (following) waitingNew = 0
        }
    }

    /**
     * The end of the list, whatever is in it.
     *
     * The transcript is `[load earlier]? + items`, so the last index is not simply the
     * item count; `totalItemsCount - 1` is the one form that is correct in both shapes
     * and does nothing while the list is still empty.
     */
    suspend fun scrollToEnd() {
        val last = list.layoutInfo.totalItemsCount - 1
        if (last >= 0) list.animateScrollToItem(last)
    }

    // A different conversation opens at its own end, and the first load has to land
    // there too. `itemCount` is an effect key on purpose: the first pass runs before the
    // list has measured anything, and scrolling then scrolled to the top -- which is
    // exactly the "always opens at the top" the operator reported.
    val itemCount by remember(list) { derivedStateOf { list.layoutInfo.totalItemsCount } }

    LaunchedEffect(state.selectedSessionId) {
        counted = 0
        waitingNew = 0
        positioned = false
        following = true
    }

    LaunchedEffect(state.conversation.size, itemCount) {
        val size = state.conversation.size
        if (size == 0) {
            counted = 0
            waitingNew = 0
            positioned = true
            following = true
            return@LaunchedEffect
        }
        if (itemCount == 0) return@LaunchedEffect
        val firstLoad = counted == 0
        val added = (size - counted).coerceAtLeast(0)
        if (firstLoad) {
            counted = size
            waitingNew = 0
            following = true
            // Instant, not animated: opening a conversation shows its newest message at
            // once. Following live output stays animated, because that one is a motion
            // the operator should be able to track.
            list.scrollToItem(itemCount - 1)
            positioned = true
        } else if (following) {
            counted = size
            waitingNew = 0
            list.animateScrollToItem(itemCount - 1)
        } else if (added > 0) {
            counted = size
            following = false
            waitingNew += added
        }
    }

    // The pending cards live under the transcript, so when one is answered the list's
    // viewport grows. Anchored at the end before the change must mean anchored at the
    // end after it: without this, approving a plan left the newest message clipped and
    // the "latest" button showing as if the operator had scrolled away.
    val pendingCardCount = (state.pending?.approvals?.size ?: 0) + (state.pending?.questions?.size ?: 0)
    LaunchedEffect(pendingCardCount, itemCount) {
        if (!following || itemCount == 0) return@LaunchedEffect
        list.scrollToItem(itemCount - 1)
    }
    // Say when a refresh finished by simply stopping: the spinner halting and
    // the list settling is statement enough -- a black toast on top of the
    // conversation was noise.
    // The session row is the host's word, and it lags a message by a round trip: a
    // conversation whose newest turn is in flight is running whatever the list said
    // a second ago. `isPending` covers the window between the prompt being recorded
    // and the host opening its turn.
    //
    // Both are bounded by freshness: a copy of the transcript left behind by an older
    // host, or one whose refresh failed, must not hold the screen on "深度求索中~"
    // after the work is over. The list turning the row idle and a re-read of the
    // transcript are the real corrections; this is the belt.
    val sessionRunning = state.sessions.firstOrNull { it.sessionId == state.selectedSessionId }?.running == true
    val newestAt = state.conversation.lastOrNull()?.atMillis
    val recent = isRecent(newestAt, System.currentTimeMillis())
    val lastTurn = state.turns.lastOrNull()
    val inFlight = lastTurn != null && (lastTurn.isRunning || lastTurn.isPending) && (sessionRunning || recent)
    val running = ComposerRunState.isRunning(
        sessionRunning = sessionRunning,
        lastTurn = lastTurn,
        recent = recent,
        liveTurn = liveTurn,
        narrative = state.narrative,
        selectedSessionId = state.selectedSessionId,
    )
    // Whether the newest turn's section -- where the transcript draws its own twin
    // star and shimmer -- is laid out in the viewport.
    val runningTurnId = lastTurn?.takeIf { inFlight || it.isRunning }?.id
    val runningOnScreen by remember(runningTurnId) {
        derivedStateOf { runningTurnId != null && list.layoutInfo.visibleItemsInfo.any { it.key == runningTurnId } }
    }
    val hasPending = state.pending?.isEmpty == false
    val lastTurnFailed = state.turns.lastOrNull()?.steps?.any { it is ConversationItem.Failure } == true

    // A send in flight: the words lift out of the field towards the place their
    // bubble will take. Skipped under Reduce Motion -- the send is as instant
    // as it ever was.
    val reduceMotion = me.shirazu.dshmizar.ui.design.LocalReduceMotion.current
    var flight by remember { mutableStateOf<FlightSpec?>(null) }
    var overlayOrigin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    var overlaySize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { overlayOrigin = it.boundsInRoot().topLeft }
            .onSizeChanged { overlaySize = it },
    ) {
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            // The bar is glass at rest, like the composer below. Nothing scrolls under
            // it, so the edge says so instead: a hairline that comes up once the
            // transcript has been scrolled away from its top. It follows the state,
            // not the scroll -- no alpha tracks the finger.
            val scrolledUnder by remember { derivedStateOf { list.canScrollBackward } }
            val edge by animateFloatAsState(
                if (scrolledUnder) 1f else 0f,
                Motion.pick(Motion.snappy()),
                label = "topBarEdge",
            )
            val hairline = MaterialTheme.colorScheme.outlineVariant
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Glass.fill(),
                    scrolledContainerColor = Glass.fill(),
                ),
                modifier = Modifier.drawWithContent {
                    drawContent()
                    if (edge > 0f) {
                        val h = Glass.Hairline.toPx()
                        drawRect(
                            color = hairline.copy(alpha = hairline.alpha * edge.coerceIn(0f, 1f)),
                            topLeft = Offset(0f, size.height - h),
                            size = Size(size.width, h),
                        )
                    }
                },
                title = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .interfaceTourAnchor(InterfaceTourAnchor.TURN_INDEX_TOGGLE)
                            .clickable(onClick = onOpenIndex),
                    ) {
                        Text(
                            text = state.stats?.title ?: stringResource(R.string.session),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        StatusLine(running = running, pending = hasPending, failed = lastTurnFailed)
                    }
                },
                navigationIcon = {
                    // The shell's toggle: the list is a card underneath, not a
                    // screen behind, so this opens the sidebar rather than popping.
                    Box(modifier = Modifier.interfaceTourAnchor(InterfaceTourAnchor.SIDEBAR_TOGGLE)) {
                        GlassCircleLabel(size = 38.dp, onClick = onOpenSidebar) {
                            // Scrubbed by the drawer itself: three lines at rest, an
                            // arrow back once the sidebar is out.
                            me.shirazu.dshmizar.ui.design.SidebarGlyph(stringResource(R.string.show_sidebar))
                        }
                    }
                },
                actions = {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Subagents now live in the top status surface's SUBAGENTS card;
                        // the legacy SidePage.SUBAGENTS entry stays only for compatibility.
                        // The running turn's process is the answer to "what is it doing?";
                        // on a relay socket it is not requested (iOS gates it the same way,
                        // on a paid account or the LAN).
                        if (running && state.advancedFeaturesUnlocked) {
                            GlassCircleLabel(size = 38.dp, onClick = { model.toggleActivity() }) {
                                Icon(
                                    Icons.Default.Info,
                                    contentDescription = stringResource(R.string.running_detail),
                                    modifier = Modifier.size(19.dp),
                                    tint = if (state.activityExpanded) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        // The screen follows pushed events, but a phone whose process was
                        // paused -- or a host that restarted -- can be stale. The button says
                        // when it is working: a refresh whose progress is invisible reads as
                        // a refresh that did nothing.
                        GlassCircleLabel(
                            size = 38.dp,
                            onClick = { if (!state.refreshing) model.refreshConversation() },
                        ) {
                            if (state.refreshing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                )
                            } else {
                                Icon(
                                    Icons.Default.Refresh,
                                    contentDescription = stringResource(R.string.refresh),
                                    modifier = Modifier.size(19.dp),
                                )
                            }
                        }
                        if (!state.selectedSessionArchived) {
                            Box {
                                GlassCircleLabel(size = 38.dp, onClick = { showingPermissions = true }) {
                                    Icon(
                                        Icons.Default.Lock,
                                        contentDescription = stringResource(R.string.permissions),
                                        modifier = Modifier.size(19.dp),
                                    )
                                }
                                AnchoredPopover(
                                    expanded = showingPermissions,
                                    onDismiss = { showingPermissions = false },
                                    title = stringResource(R.string.permissions),
                                    width = PopoverSize.COMPACT_WIDTH,
                                    maxHeight = PopoverSize.COMPACT_HEIGHT,
                                ) {
                                    PermissionContent(
                                        catalog = state.permissionCatalog,
                                        inForce = state.stats?.permissionPreset,
                                        onChoose = { preset ->
                                            showingPermissions = false
                                            model.setPermission(preset)
                                        },
                                    )
                                }
                            }
                        }
                    }
                },
            )
        },
        bottomBar = {
            Column(modifier = Modifier.imePadding()) {
                // Shown whenever the transcript is not at its end, not only when something
                // has arrived: "get me back to the newest output" is useful on its own,
                // and it makes the button's absence meaningful.
                AnimatedVisibility(
                    visible = !atBottom && state.conversation.isNotEmpty(),
                    enter = Transitions.popIn(),
                    exit = Transitions.popOut(),
                ) {
                    Box(
                        Modifier.fillMaxWidth().padding(end = 16.dp, bottom = 4.dp),
                        contentAlignment = Alignment.CenterEnd,
                    ) {
                        Row(
                            modifier = Modifier
                                .height(34.dp)
                                .glassCapsule()
                                .pressable(scale = 0.94f)
                                .shapedClickable(androidx.compose.foundation.shape.CircleShape) {
                                    scope.launch {
                                        scrollToEnd()
                                        // Asking for the end is asking to follow again;
                                        // otherwise the next item would be counted as new
                                        // for a second time.
                                        following = true
                                        waitingNew = 0
                                    }
                                }
                                .padding(horizontal = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Default.KeyboardArrowDown,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            NumericText(waitingNew) { count ->
                                Text(
                                    text = if (count > 0) {
                                        stringResource(R.string.new_messages, count)
                                    } else {
                                        stringResource(R.string.jump_to_latest)
                                    },
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = FontWeight.Medium,
                                        fontFeatureSettings = "tnum",
                                    ),
                                )
                            }
                        }
                    }
                }
                if (state.activityExpanded) {
                    ActivityDetailPanel(
                        state = state,
                        onLoadOlder = { model.loadOlderActivity() },
                        onClose = { model.toggleActivity() },
                    )
                }
                if (state.selectedSessionArchived) {
                    HistoricalSessionNotice()
                } else {
                    InteractionsDock(
                        pending = state.pending,
                        titles = state.titles,
                        selectedSessionId = state.selectedSessionId,
                        composerFocused = composerFocused,
                        onExpand = { focusManager.clearFocus() },
                        onApproval = { id, outcome -> model.answerApproval(id, outcome) },
                        onQuestions = { callId, answers -> model.answerQuestions(callId, answers) },
                    )
                    if (state.advancedFeaturesUnlocked) {
                        AttachmentBar(
                            attachments = state.attachments,
                            onRemove = { key -> model.removeAttachment(key) },
                        )
                    }
                    Composer(
                        state = state,
                        input = state.composer,
                        onDraft = { text, selection ->
                            model.onComposerDraftChanged(
                                text,
                                selectionStart = selection.start,
                                selectionEnd = selection.end,
                            )
                        },
                        running = running,
                        hasAttachments = state.attachments.any { it.readyId != null },
                        // Same gate the bar used to carry: attachments are a paid feature
                        // off the local network, and a target that cannot work should not
                        // be offered.
                        attachmentsEnabled = state.advancedFeaturesUnlocked,
                        onPickPhoto = { photoPicker.launch("image/*") },
                        onPickFile = { filePicker.launch("*/*") },
                        onChooseModel = { selection -> model.setModel(selection) },
                        onRetryModelCatalog = { model.retryModelCatalog() },
                        onEnhancePrompt = { source, intent ->
                            model.enhancePrompt(state.composer.draft, intent, source)
                        },
                        onCancelEnhancement = { model.cancelComposerEnhancement() },
                        onDownloadLocalEnhancement = { model.downloadComposerEnhancement() },
                        onPendingSend = { model.sendPendingComposer(running) },
                        onPendingReturn = { model.returnPendingComposer() },
                        onPendingDelete = { model.deletePendingComposer() },
                        onDismissNotice = { model.dismissComposerNotice() },
                        onDictationStart = {
                            when {
                                !model.composerDictationSupported() ->
                                    model.showComposerNotice(ComposerNotice.DICTATION_UNAVAILABLE)

                                ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.RECORD_AUDIO,
                                ) != PackageManager.PERMISSION_GRANTED -> {
                                    model.showComposerNotice(ComposerNotice.DICTATION_NEEDS_PERMISSION)
                                    dictationPermission.launch(Manifest.permission.RECORD_AUDIO)
                                }

                                else -> model.beginComposerDictation()
                            }
                        },
                        onDictationEnd = { model.endComposerDictation() },
                        dictationSupported = Build.VERSION.SDK_INT >= 31 &&
                            appPreferences.holdToDictateEnabled,
                        // Compacting is a session command, not a paid feature; a running
                        // turn is the only thing that makes it meaningless.
                        onCompactContext = { model.compactSession() },
                        compactContextEnabled = !state.busy && state.selectedSessionId != null,
                        onCommand = { slash ->
                            // Into the draft: the operator finishes the sentence.
                            val current = state.composer.draft
                            val next = if (current.isBlank()) "$slash " else "$current $slash "
                            model.onComposerDraftChanged(next, next.length, next.length)
                        },
                        onSend = {
                            val text = state.composer.draft
                            val from = ComposerGeometry.fieldBounds
                            if (!reduceMotion && from != null && atBottom) {
                                flight = FlightSpec(text, from, System.nanoTime())
                            }
                            model.submitComposer(running)
                        },
                        onStop = { model.cancelTurn() },
                        // Alcor goes round the stop button only while it is the one
                        // running mark in view: not under the drawer, and not while the
                        // transcript's own twin star is on screen.
                        orbit = running && !drawerOpen && !runningOnScreen,
                        onFocusChanged = { composerFocused = it },
                    )
                }
            }
        },
    ) { padding ->
        val hasNarrative = me.shirazu.dshmizar.domain.NarrativeMapping
            .hasDisplayableNarrative(state.narrative)
        Column(modifier = Modifier.padding(padding).alpha(if (positioned) 1f else 0f)) {
            state.delegationNotice?.let { notice ->
                DelegationNoticeBanner(
                    text = notice,
                    onDismiss = model::dismissDelegationNotice,
                )
            }
            SessionStatusSurface(
                dock = statusDock,
                onDockAction = onStatusDockAction,
                modifier = Modifier.interfaceTourAnchor(InterfaceTourAnchor.SESSION_STATUS),
                interactions = statusInteractions,
                goalPlan = statusGoalPlan,
                workspaceGit = statusWorkspaceGit,
                gitCard = statusGitCard,
                localSubagents = subagents,
                remoteDelegations = remoteDelegations,
                subagentTitles = state.titles + state.subagentTitles,
                backgroundTasks = state.backgroundTasks,
                provenance = state.provenance,
                onLoadGitDiff = { path -> model.loadWorkspaceGitDiff(path) },
                onRefreshGit = { model.loadWorkspaceGitDetail(force = true) },
                onUpgradeGit = { model.openAccountScreen() },
                onOpenDelegation = { endpoint -> model.openDelegation(endpoint) },
                onReturnFromDelegation = { model.returnFromDelegation(state.provenance) },
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .then(
                        if (statusDock.isActive) {
                            Modifier.pointerInput(Unit) {
                                awaitPointerEventScope {
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        if (event.changes.any {
                                                it.pressed && !it.previousPressed
                                            }
                                        ) {
                                            onStatusDockAction(
                                                SessionStatusDockAction.DismissOutside,
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            Modifier
                        },
                    ),
            ) {
                when {
                    state.loadingConversation && state.conversation.isEmpty() && !hasNarrative ->
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }

                    state.conversation.isEmpty() && state.conversationError != null && !hasNarrative ->
                        EmptyMessage(stringResource(R.string.conversation_failed), state.conversationError)

                    state.conversation.isEmpty() && !hasNarrative ->
                        EmptyMessage(stringResource(R.string.nothing_yet), stringResource(R.string.nothing_yet_body))

                    else -> PullToRefreshBox(
                        isRefreshing = state.refreshing,
                        onRefresh = { model.refreshConversation() },
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        val openError = stringResource(R.string.file_preview_share_failed)
                        CompositionLocalProvider(
                            LocalUriHandler provides localFileUriHandler,
                            LocalLocalFileLinksEnabled provides state.advancedFeaturesUnlocked,
                            LocalSentMediaStore provides model.sentMediaStore,
                            LocalSentMediaSessionId provides state.selectedSessionId,
                            LocalSentMediaRevision provides state.sentMediaRevision,
                            LocalSentMediaOpenFile provides { bundleId, itemId ->
                                val sessionId = state.selectedSessionId
                                if (sessionId != null) {
                                    model.prepareSentMediaOpen(sessionId, bundleId, itemId) { intent ->
                                        if (intent == null) {
                                            Toast.makeText(context, openError, Toast.LENGTH_SHORT).show()
                                        } else {
                                            runCatching { context.startActivity(intent) }.onFailure {
                                                Toast.makeText(context, openError, Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }
                                }
                            },
                        ) {
                            ProvideConversationImages(
                                presenter = conversationImages,
                                sessionId = state.selectedSessionId,
                            ) {
                                ConversationList(
                                    state = state,
                                    listState = list,
                                    now = now,
                                    onLoadOlder = { scope.launch { model.loadOlder() } },
                                    onCopy = onCopy,
                                    onEditPrompt = { prompt ->
                                        // Rewriting history is not part of this action. The
                                        // prompt goes back into the selected session's draft,
                                        // where the operator can revise it before sending.
                                        model.replaceComposerDraft(prompt)
                                        scope.launch { snackbar.showSnackbar(draftMessage) }
                                    },
                                    onRetry = { model.sendPrompt(it) },
                                    highlightTurn = highlightTurn,
                                    canLoadDetail = state.advancedFeaturesUnlocked,
                                    onLoadDetail = { model.loadTurnDetail(it) },
                                    canPreviewFiles = state.advancedFeaturesUnlocked,
                                    liveTurn = liveTurn,
                                    onForkTurn = { atSeq -> model.forkSession(atSeq) },
                                    onOpenFile = { path, name ->
                                        model.openFilePreview(path, name)
                                    },
                                    narrative = state.narrative,
                                    provenance = state.provenance,
                                    notices = state.notices,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // The ghost of what was just sent, flying up into the conversation.
    flight?.let { spec ->
        FlightGhost(
            flight = spec,
            overlaySize = overlaySize,
            overlayOrigin = overlayOrigin,
            onDone = { if (flight?.key == spec.key) flight = null },
        )
    }

    val preview = state.filePreview
    val workspaceRoot = remember(
        state.selectedSessionId,
        state.sessions,
        state.welcome?.home,
    ) {
        state.sessions.firstOrNull { it.sessionId == state.selectedSessionId }
            ?.cwd?.trim()?.takeIf { it.isNotEmpty() }
            ?: state.welcome?.home?.trim()?.takeIf { it.isNotEmpty() }
    }
    val previewGitPath = remember(
        preview.path,
        state.workspaceGitDetail,
        state.gitDetailUnlocked,
        workspaceRoot,
    ) {
        SessionAttachmentPreview.previewDiffPath(
            previewPath = preview.path,
            detail = state.workspaceGitDetail,
            unlocked = state.gitDetailUnlocked,
            workspaceRoot = workspaceRoot,
        )
    }
    if (preview.open && preview.sessionId == state.selectedSessionId) {
        FilePreviewSheet(
            preview = preview,
            onDismiss = model::closeFilePreview,
            onRetry = model::retryFilePreview,
            onShare = {
                model.prepareFilePreviewShare { intent ->
                    runCatching { context.startActivity(intent) }
                        .onFailure { model.reportFilePreviewShareFailure() }
                }
            },
            onLoadPdfPage = model::loadPdfPage,
            canOpenDiff = previewGitPath != null,
            onOpenDiff = { previewGitPath?.let(model::openPreviewDiff) },
            codeWrap = appPreferences.wrapCodeBlocks,
            onCodeWrapChange = { model.setWrapCodeBlocks(it) },
            onRetryPdfPage = model::retryPdfPage,
        )
    }
    if (state.previewDiffOpen) {
        val diffPath = state.workspaceGitDiffPath ?: preview.path
        val shownDiff = state.workspaceGitDiff?.takeIf {
            it.path == diffPath || it.path.isEmpty()
        }
        PreviewDiffDialog(
            path = diffPath,
            diff = shownDiff,
            loading = state.workspaceGitDiffLoading,
            error = state.workspaceGitDiffError,
            onRetry = model::retryWorkspaceGitDiff,
            onDismiss = model::closePreviewDiff,
        )
    }
    }
}

/**
 * The read-only bar at the foot of an archived or offline cached conversation.
 *
 * It takes the composer's place with the same margins, so the transcript keeps its
 * full height and nothing overlays the status surface above.
 */
@Composable
internal fun HistoricalSessionNotice(modifier: Modifier = Modifier) {
    val message = stringResource(R.string.session_archived_readonly)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp)
            .padding(bottom = 14.dp)
            .glassCard(radius = Radius.xl)
            .semantics { contentDescription = message }
            .testTag("session.historicalStats")
            .padding(horizontal = 18.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Outlined.Archive,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(17.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Whether the composer's primary button should show Stop for this frame.
 *
 * A live narrative segment and an active legacy stream are fresher than the
 * slower session-list row, so they keep Stop up while the turn is running. A
 * finished stream is the terminal word and drops Stop at once instead of letting
 * a stale list row flash it back. Otherwise the old session-row/turn rule stands.
 */
internal object ComposerRunState {
    fun isRunning(
        sessionRunning: Boolean,
        lastTurn: ConversationTurn?,
        recent: Boolean,
        liveTurn: LiveTurnView?,
        narrative: NarrativeState?,
        selectedSessionId: String?,
    ): Boolean {
        if (narrative != null &&
            NarrativeFlow.isSessionLive(narrative, lastTurn, sessionRunning)
        ) {
            return true
        }
        val stream = liveTurn?.takeIf { selectedSessionId == null || it.sessionId == selectedSessionId }
        if (stream != null) {
            if (stream.live) return true
            if (stream.stream.finished) return false
        }
        return sessionRunning ||
            (lastTurn != null && (lastTurn.isRunning || lastTurn.isPending) && recent)
    }
}

@Composable
private fun DelegationNoticeBanner(text: String, onDismiss: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f))
            .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onDismiss) {
            Text(stringResource(R.string.dismiss))
        }
    }
}

@Composable
private fun PreviewDiffDialog(
    path: String,
    diff: WorkspaceGitFileDiff?,
    loading: Boolean,
    error: String?,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 24.dp),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 0.dp,
        ) {
            UnifiedDiffViewer(
                path = path,
                diff = diff,
                loading = loading,
                error = error,
                onRefresh = onRetry,
                onBack = onDismiss,
                maxHeight = 560.dp,
                modifier = Modifier.padding(vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun EmptyMessage(title: String, body: String?) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (body != null) {
            Spacer(Modifier.height(8.dp))
            Text(body, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/**
 * What the agent is doing, in the one place the operator already looks.
 *
 * The transcript says what happened; this says what is happening. Four states, because
 * they need four different reactions: waiting on you (act now), thinking (wait), a turn
 * that failed (read the red card), idle (nothing to do).
 */
@Composable
private fun StatusLine(running: Boolean, pending: Boolean, failed: Boolean) {
    val label: String
    val tint: androidx.compose.ui.graphics.Color
    when {
        pending -> { label = stringResource(R.string.status_waiting); tint = MizarColors.Warning }
        running -> { label = stringResource(R.string.status_thinking); tint = MizarColors.Busy }
        failed -> { label = stringResource(R.string.status_failed); tint = MizarColors.Failure }
        else -> { label = stringResource(R.string.status_idle); tint = MaterialTheme.colorScheme.onSurfaceVariant }
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
        if (running) {
            // The twin star, parked: running reads from the star and the label, and
            // the one thing that moves for it is the companion on the stop button
            // (or the transcript's own star, when that is on screen). Announced as
            // the indeterminate progress the spinner was.
            me.shirazu.dshmizar.ui.design.TwinStar(
                modifier = Modifier.progressSemantics(),
                size = 10.dp,
                color = tint,
                parked = true,
            )
        } else {
            Box(Modifier.size(6.dp).background(tint, androidx.compose.foundation.shape.CircleShape))
        }
        Spacer(Modifier.width(6.dp))
        Text(
            label.uppercase(),
            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.2.sp),
            color = tint,
        )
    }
}
