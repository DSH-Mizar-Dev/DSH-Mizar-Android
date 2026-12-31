package me.shirazu.dshmizar

import android.app.Application
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import me.shirazu.dshmizar.domain.ActivityCoordinator
import me.shirazu.dshmizar.domain.AttachmentCoordinator
import me.shirazu.dshmizar.domain.AccountCoordinator
import me.shirazu.dshmizar.domain.AdoptionPlan
import me.shirazu.dshmizar.domain.CONVERSATION_FULL_PAGE
import me.shirazu.dshmizar.domain.CONVERSATION_REFRESH_PAGE
import me.shirazu.dshmizar.domain.ConnectionMonitor
import me.shirazu.dshmizar.domain.ConversationCoordinator
import me.shirazu.dshmizar.domain.ConversationNoticeLine
import me.shirazu.dshmizar.domain.ConversationPrefetch
import me.shirazu.dshmizar.domain.ComposerInputCoordinator
import me.shirazu.dshmizar.domain.NarrativeCoordinator
import me.shirazu.dshmizar.domain.SendCoordinator
import me.shirazu.dshmizar.domain.isArchivableSentMedia
import me.shirazu.mizar.kit.core.DirectoryCore
import me.shirazu.mizar.kit.core.parseCoreObject
import me.shirazu.mizar.kit.core.withCore
import me.shirazu.dshmizar.store.SentMediaStore
import me.shirazu.dshmizar.store.PreviewCacheStore
import me.shirazu.dshmizar.store.toSentMediaSource
import me.shirazu.dshmizar.domain.ReconnectCoordinator
import me.shirazu.dshmizar.domain.RouteOutcome
import me.shirazu.dshmizar.domain.RouteRace
import me.shirazu.dshmizar.domain.SessionIndexCoordinator
import me.shirazu.dshmizar.domain.SocketTitlesLink
import me.shirazu.dshmizar.domain.SocketConversationLink
import me.shirazu.dshmizar.domain.SocketMonitor
import me.shirazu.dshmizar.domain.SocketSendLink
import me.shirazu.dshmizar.domain.Text
import me.shirazu.dshmizar.domain.NotificationCoordinator
import me.shirazu.dshmizar.domain.InteractionsCoordinator
import me.shirazu.dshmizar.domain.SocketInteractionsLink
import me.shirazu.dshmizar.domain.LinkOwnership
import me.shirazu.dshmizar.domain.LiveTurnCoordinator
import me.shirazu.dshmizar.domain.FlowStateStore
import me.shirazu.dshmizar.domain.HostPromptEnhanceIntent
import me.shirazu.dshmizar.domain.HostPromptEnhancement
import me.shirazu.dshmizar.domain.DelegationRouting
import me.shirazu.dshmizar.domain.HostToolsCoordinator
import me.shirazu.dshmizar.domain.InterfaceTourBlocker
import me.shirazu.dshmizar.domain.InterfaceTourCoordinator
import me.shirazu.dshmizar.domain.InterfaceTourKeyValue
import me.shirazu.dshmizar.domain.InterfaceTourStore
import me.shirazu.dshmizar.domain.PendingDelegationSelection
import me.shirazu.dshmizar.domain.SessionAttachmentPreview
import me.shirazu.dshmizar.domain.SessionBackgroundTaskCache
import me.shirazu.dshmizar.domain.SessionGitCoordinator
import me.shirazu.dshmizar.domain.SocketSessionGitLink
import me.shirazu.dshmizar.domain.cachedTranscriptFile
import me.shirazu.dshmizar.domain.SettingsCoordinator
import me.shirazu.dshmizar.domain.StashCoordinator
import me.shirazu.dshmizar.domain.StashDeferredReason
import me.shirazu.dshmizar.domain.SocketActivityLink
import me.shirazu.dshmizar.domain.SocketHostToolsLink
import me.shirazu.dshmizar.domain.SocketSettingsLink
import me.shirazu.dshmizar.domain.PreferencesCoordinator
import me.shirazu.dshmizar.domain.pushRegistrationEngine
import me.shirazu.dshmizar.domain.storedPreferences
import me.shirazu.dshmizar.push.PushRegistrationPayload
import me.shirazu.dshmizar.push.PushTokens
import me.shirazu.dshmizar.push.AndroidPushNotifications
import me.shirazu.dshmizar.push.PushPairIdentity
import me.shirazu.dshmizar.push.pushIdentity
import me.shirazu.dshmizar.push.ConnectionService
import me.shirazu.dshmizar.push.LiveTurn
import me.shirazu.dshmizar.push.LiveTurnCommands
import me.shirazu.dshmizar.push.Notifications
import me.shirazu.dshmizar.store.ActivityStore
import me.shirazu.dshmizar.store.FileAgentSkillStore
import me.shirazu.dshmizar.store.SharedPreferencesComposerDraftStore
import me.shirazu.dshmizar.store.ConversationCache
import me.shirazu.dshmizar.store.EncryptedAccountStore
import me.shirazu.dshmizar.store.PreferencesStore
import me.shirazu.mizar.kit.account.AccountClient
import me.shirazu.mizar.kit.account.AccountIdentity
import me.shirazu.mizar.kit.account.AccountNotice
import me.shirazu.mizar.kit.account.AccountSession
import me.shirazu.mizar.kit.account.AccountStoring
import me.shirazu.dshmizar.ui.ThemeMode
import me.shirazu.dshmizar.store.EncryptedCredentialStore
import me.shirazu.dshmizar.store.FileSessionIndexStore
import me.shirazu.mizar.kit.AcceptanceResult
import me.shirazu.mizar.kit.ApprovalOutcome
import me.shirazu.mizar.kit.ArchiveSessionResult
import me.shirazu.mizar.kit.AttachmentCapabilities
import me.shirazu.mizar.kit.AttachmentUploader
import me.shirazu.mizar.kit.attachmentRpc
import me.shirazu.mizar.kit.Conversation
import me.shirazu.mizar.kit.ConversationItem
import me.shirazu.mizar.kit.ConversationTurn
import me.shirazu.mizar.kit.CreateSessionResult
import me.shirazu.mizar.kit.CredentialStore
import me.shirazu.mizar.kit.Diagnosis
import me.shirazu.mizar.kit.Diagnoses
import me.shirazu.mizar.kit.HostInfo
import me.shirazu.mizar.kit.DeliveredStateFrame
import me.shirazu.mizar.kit.DelegationProvenance
import me.shirazu.mizar.kit.FileSlice
import me.shirazu.mizar.kit.NarrativeEvent
import me.shirazu.mizar.kit.NarrativeReducer
import me.shirazu.mizar.kit.NarrativeState
import me.shirazu.mizar.kit.TurnStream
import me.shirazu.mizar.kit.SessionMessagesCursor
import me.shirazu.mizar.kit.SessionSyncOutcome
import me.shirazu.mizar.kit.SessionSyncRequest
import me.shirazu.mizar.kit.UsageOverview as HostUsageOverview
import me.shirazu.dshmizar.domain.AccentTint
import me.shirazu.dshmizar.domain.AgentCatalog
import me.shirazu.dshmizar.domain.AgentEngine
import me.shirazu.dshmizar.domain.AgentScoping
import me.shirazu.dshmizar.domain.AgentSurface
import me.shirazu.dshmizar.domain.AgentSwitchCoordinator
import me.shirazu.dshmizar.domain.AgentSwitchPolicy
import me.shirazu.dshmizar.domain.AgentTarget
import me.shirazu.dshmizar.domain.AppPreferences
import me.shirazu.dshmizar.domain.HostAgent
import me.shirazu.dshmizar.domain.NotificationContentFilterMode
import me.shirazu.dshmizar.domain.ReadingScale
import me.shirazu.dshmizar.domain.LiveTurnView
import me.shirazu.dshmizar.domain.OnboardingStorageKeys
import me.shirazu.dshmizar.domain.OnboardingVersion
import me.shirazu.dshmizar.domain.UsageOverview as UsageHistory
import me.shirazu.dshmizar.domain.toAppHistory
import me.shirazu.dshmizar.domain.toUi
import me.shirazu.dshmizar.ui.conversation.ConversationImageBridge
import me.shirazu.dshmizar.ui.conversation.ConversationImagePresenter
import me.shirazu.dshmizar.ui.conversation.PictureFacts
import me.shirazu.dshmizar.ui.conversation.ComposerDictation
import me.shirazu.dshmizar.ui.conversation.ComposerLocalModel
import me.shirazu.dshmizar.ui.conversation.MlKitComposerLocalModel
import me.shirazu.dshmizar.ui.settings.SettingsFileCache
import me.shirazu.dshmizar.ui.settings.SettingsTopic
import me.shirazu.dshmizar.domain.AnnouncementAction
import me.shirazu.dshmizar.domain.AnnouncementBannerState
import me.shirazu.dshmizar.domain.AnnouncementCoordinator
import me.shirazu.dshmizar.domain.AnnouncementFeed
import me.shirazu.dshmizar.domain.AnnouncementPreferenceStore
import me.shirazu.dshmizar.domain.SurveyCoordinator
import me.shirazu.dshmizar.domain.SurveysUiState
import me.shirazu.mizar.kit.account.AnnouncementClient
import me.shirazu.mizar.kit.probeHostId
import me.shirazu.dshmizar.ui.Format
import me.shirazu.mizar.kit.MizarConnection
import me.shirazu.mizar.kit.ModelCatalog
import me.shirazu.mizar.kit.ModelSelection
import me.shirazu.mizar.kit.PairedHost
import me.shirazu.mizar.kit.PairingTarget
import me.shirazu.mizar.kit.PairingClient
import me.shirazu.mizar.kit.PairingFailure
import me.shirazu.mizar.kit.PairingRoute
import me.shirazu.mizar.kit.HostRelay
import me.shirazu.mizar.kit.RelaySetResult
import me.shirazu.mizar.kit.RelayTier
import me.shirazu.mizar.kit.label
import me.shirazu.mizar.kit.ProtocolLog
import me.shirazu.mizar.kit.SyncProgress
import me.shirazu.mizar.kit.DeliveredFile
import me.shirazu.mizar.kit.PendingInteractions
import me.shirazu.mizar.kit.PermissionCatalog
import me.shirazu.mizar.kit.PreviewHistoryStore
import me.shirazu.mizar.kit.PreviewTarget
import me.shirazu.mizar.kit.QuestionAnswer
import me.shirazu.mizar.kit.RemoteDelegationDecision
import me.shirazu.mizar.kit.RemoteDelegationEndpoint
import me.shirazu.mizar.kit.RemoteDelegationPortal
import me.shirazu.mizar.kit.SessionActivityResult
import me.shirazu.mizar.kit.SessionBackgroundTask
import me.shirazu.mizar.kit.SessionFilesSnapshot
import me.shirazu.mizar.kit.WorkspaceGitDetail
import me.shirazu.mizar.kit.WorkspaceGitFileDiff
import me.shirazu.mizar.kit.WorkspaceGitFileEntry
import me.shirazu.mizar.kit.SessionIndex
import me.shirazu.mizar.kit.SessionIndexStore
import me.shirazu.mizar.kit.SessionListResult
import me.shirazu.mizar.kit.WIRE_JSON
import me.shirazu.mizar.kit.stringValue
import me.shirazu.mizar.kit.account.AccountDesktop
import kotlinx.serialization.json.contentOrNull
import me.shirazu.mizar.kit.SessionMessagesResult
import me.shirazu.mizar.kit.SessionRow
import me.shirazu.mizar.kit.SessionStatsFrame
import me.shirazu.mizar.kit.SessionStatsResult
import me.shirazu.mizar.kit.OkHttpStashTransport
import me.shirazu.mizar.kit.StashCache
import me.shirazu.mizar.kit.StashCacheState
import me.shirazu.mizar.kit.StashConversationProjection
import me.shirazu.mizar.kit.StashFileStore
import me.shirazu.mizar.kit.ServerFrame
import me.shirazu.mizar.kit.SelfHostedDesktop
import me.shirazu.mizar.kit.SelfHostedDirectoryClient
import me.shirazu.mizar.kit.ServerMode
import me.shirazu.mizar.kit.ServerProbe
import me.shirazu.mizar.kit.ServerProbeError
import me.shirazu.mizar.kit.ServerScope
import me.shirazu.mizar.kit.ServerSelection
import me.shirazu.mizar.kit.WorkspaceGroup
import me.shirazu.mizar.kit.WorkspaceListResult
import me.shirazu.mizar.kit.WorkspaceRow
import me.shirazu.mizar.kit.get
import me.shirazu.mizar.kit.intValue
import me.shirazu.mizar.kit.jsonBool
import me.shirazu.mizar.kit.jsonString
import me.shirazu.mizar.kit.longValue
import java.io.IOException
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** Which screen the app is on, which is a property of the connection rather than of navigation. */
enum class Phase { LAUNCHING, UNPAIRED, CONNECTING, READY, FAILED }

/** Which part of the first pairing is running, for the connecting screen. */
enum class PairingStage { PAIRING, SYNCING }

/** Where the account is, which is independent of the connection. */
enum class AccountPhase { IDLE, LOADING, READY, UNREACHABLE }

/** Which half of the signed-out form is showing. */
enum class AccountMode { SIGN_IN, REGISTER }

/**
 * The account, as the UI draws it.
 *
 * `UNREACHABLE` keeps the session: a phone on a train still shows whose account
 * it is and what plan it has. Only a 401/403 clears it, which is the one case
 * where the cached profile is known to be wrong rather than merely stale.
 */
data class AccountUiState(
    val phase: AccountPhase = AccountPhase.IDLE,
    val session: AccountSession? = null,
    val notice: AccountNotice? = null,
    val error: String? = null,
    val working: Boolean = false,
    val screenOpen: Boolean = false,
    val mode: AccountMode = AccountMode.SIGN_IN,
    /** The landing page's "type the code" fallback is showing. */
    val handoffEntry: Boolean = false,
    /** The password-reset form is showing instead of the sign-in form. */
    val resetOpen: Boolean = false,
    /** Set once the reset code has been asked for: which address, and for how long. */
    val resetChallenge: me.shirazu.mizar.kit.account.EmailChallenge? = null,
    /**
     * A registration waiting on its code. The service creates nothing until the
     * code is accepted, so the form's three fields are held here and sent again.
     */
    val pendingRegistration: PendingRegistration? = null,
    val registerChallenge: me.shirazu.mizar.kit.account.EmailChallenge? = null,
    /** The redeem-code dialog, and what the last successful redeem bought. */
    val redeemOpen: Boolean = false,
    val redeemNotice: String? = null,
    /** The computers this account can open without a pairing code. */
    val desktops: List<me.shirazu.mizar.kit.account.AccountDesktop> = emptyList(),
    val desktopsLoading: Boolean = false,
    val desktopsError: String? = null,
) {
    val profile get() = session?.profile
    val isPaid: Boolean get() = profile?.isPaid == true
}

/**
 * The balance screen's own state.
 *
 * Kept apart from the account's: the figure belongs to the computer, not to this
 * phone's login, and it is refreshed on demand rather than on every profile read.
 */
data class BalanceUiState(
    val loading: Boolean = false,
    val result: me.shirazu.mizar.kit.account.BalanceResult? = null,
    val failed: Boolean = false,
)

/**
 * The file preview screen.
 *
 * One file at a time, and the bytes are either text or an image: everything else
 * is "cannot preview here", which is a state rather than an error -- the file
 * exists and the computer can open it, this phone just cannot draw it.
 */
enum class FilePreviewFailure {
    READ,
    TOO_LARGE,
    CACHE,
    PDF,
    DOCX,
    SHARE,
}

data class FilePreviewUiState(
    val open: Boolean = false,
    /** The request that owns every asynchronous preview update. */
    val requestId: Long = 0,
    val sessionId: String? = null,
    val hostId: String? = null,
    val path: String = "",
    val name: String = "",
    val kind: FilePreviewKind = FilePreviewKind.OTHER,
    val loading: Boolean = false,
    val text: String? = null,
    val docxDocument: DocxDocument? = null,
    /** The bounded local source used by the sheet and by a one-off share copy. */
    val sourceFile: File? = null,
    /** PDF pages are rendered only when their lazy-list row approaches the viewport. */
    val pdfPages: Map<Int, android.graphics.Bitmap> = emptyMap(),
    val pdfLoadingPages: Set<Int> = emptySet(),
    val pdfFailedPages: Set<Int> = emptySet(),
    val pdfPageCount: Int = 0,
    /** The whole file's size, so a first page can say how much is missing. */
    val byteSize: Long = 0,
    /** Text is shown from the first 256 KB while sharing still uses the full source. */
    val truncated: Boolean = false,
    /** The file is real, and not something this screen can draw. */
    val unsupported: Boolean = false,
    val failure: FilePreviewFailure? = null,
    /** Content came from the persistent preview cache (offline or network fallback). */
    val fromCache: Boolean = false,
    val sharing: Boolean = false,
    val shareFailure: Boolean = false,
)

/** A registration whose code has been asked for and not yet typed. */
data class PendingRegistration(val username: String, val email: String, val password: String)

/** The full-screen Agent switch, while it runs or after it failed and recovered. */
data class AgentSwitchUiState(
    val target: AgentTarget,
    val running: Boolean = true,
    val error: String? = null,
)

/** Progress and recoverable failure for a host-confirmed cache rebuild. */
data class CacheRebuildUiState(
    val running: Boolean = false,
    val total: Int = 0,
    val done: Int = 0,
    val currentSessionId: String? = null,
    val failedSessionId: String? = null,
    val error: String? = null,
    val completed: Boolean = false,
)

/** Everything the UI draws. */
data class UiState(
    val phase: Phase = Phase.LAUNCHING,
    /** Set while a fresh pairing is between its steps; null once connected. */
    val pairingStage: PairingStage? = null,
    /** How far the first pairing's index warm-up has got, while it runs. */
    val syncProgress: SyncProgress? = null,
    /** Milliseconds left in that warm-up, once there is a rate to go on. */
    val syncEtaMillis: Long? = null,
    /** Showing the cached session list while the host is unreachable. */
    val offlineBrowser: Boolean = false,
    /** Titles read from the delegated children themselves, by session id. */
    val subagentTitles: Map<String, String> = emptyMap(),
    val subagentLoading: Boolean = false,
    val hosts: List<PairedHost> = emptyList(),
    val host: PairedHost? = null,
    val welcome: ServerFrame.Welcome? = null,
    val sessions: List<SessionRow> = emptyList(),
    val titles: Map<String, String> = emptyMap(),
    val workspacePaths: Set<String> = emptySet(),
    /** The workspaces the host lists now, with the names its operator gave them. */
    val workspaces: List<WorkspaceRow> = emptyList(),
    val groups: List<WorkspaceGroup> = emptyList(),
    val selectedSessionId: String? = null,
    /** The open session is archived or an offline cached copy: the screen is read-only. */
    val selectedSessionArchived: Boolean = false,
    val conversation: List<ConversationItem> = emptyList(),
    val turns: List<ConversationTurn> = emptyList(),
    val oldestSeq: Long? = null,
    val hasMore: Boolean = false,
    val exhausted: Boolean = false,
    val stats: SessionStatsFrame? = null,
    val pending: PendingInteractions? = null,
    val modelCatalog: ModelCatalog? = null,
    /** Why the last model-catalogue read failed; cleared on success or host switch. */
    val modelCatalogError: String? = null,
    val permissionCatalog: PermissionCatalog? = null,
    val modelChoice: Map<String, ModelSelection> = emptyMap(),
    /** Goal, plan, Git, skills and one-shot rewrite state for the live host. */
    val hostTools: HostToolsUiState = HostToolsUiState(),
    /** The open session's files page: delivered + modified outputs and preview history. */
    val sessionFiles: SessionFilesSnapshot = SessionFilesSnapshot.EMPTY,
    /** Detailed working-tree list for the open session; null until loaded / on old hosts. */
    val workspaceGitDetail: WorkspaceGitDetail? = null,
    val workspaceGitDetailLoading: Boolean = false,
    val workspaceGitDetailError: String? = null,
    /** The selected changed file's patch, shared by the Git card and preview diff. */
    val workspaceGitDiff: WorkspaceGitFileDiff? = null,
    val workspaceGitDiffPath: String? = null,
    val workspaceGitDiffLoading: Boolean = false,
    val workspaceGitDiffError: String? = null,
    /** A full-screen unified diff opened from a file preview or a files-page row. */
    val previewDiffOpen: Boolean = false,
    /** Background tasks of the open session, merged without terminal regressions. */
    val backgroundTasks: List<SessionBackgroundTask> = emptyList(),
    /** A transient Remote-delegation hop message shown above the conversation. */
    val delegationNotice: String? = null,
    /** The model a session started from the home screen should begin on. */
    val newSessionModel: ModelSelection? = null,
    val problem: String? = null,
    /** A dropped socket is being retried; the screen stays as it was. */
    val reconnecting: Boolean = false,
    /** Why the last connection ended, shown beside the reconnect notice. */
    val disconnectReason: String? = null,
    /** Round trip to the host, from the last poll that got an answer. */
    val latencyMillis: Long? = null,
    /** When the current link came up, for the connection panel's uptime. */
    val connectedAtMillis: Long? = null,
    /** The last few round trips, oldest first, for the panel's tiny chart. */
    val latencyHistory: List<Long> = emptyList(),
    /**
     * The host refused this phone's credential: only pairing again can help, so the
     * screen must offer that instead of a retry that cannot work.
     */
    val needsPairing: Boolean = false,
    /**
     * A pairing just succeeded and the operator has not yet been offered to name
     * the computer. Set by `pair`, cleared by `renameHost`/`dismissNaming` and by
     * switching computers: a naming prompt belongs to the pairing that raised it.
     */
    val pendingNameHostId: String? = null,
    val statsError: String? = null,
    val conversationError: String? = null,
    val loadingConversation: Boolean = false,
    val busy: Boolean = false,
    /** A refresh is in flight, so the screen can say so and refuse a second one. */
    val refreshing: Boolean = false,
    /** The log position this screen has read up to, so a refresh can ask for a delta. */
    val newestSeq: Long? = null,
    /** How the screen is lit; the settings dialog can override the system. */
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    /** Silence finished-turn notices at night; the settings dialog owns the switch. */
    val quietHours: Boolean = false,
    /** Four independent notice categories, as in iOS. */
    val notifyCompleted: Boolean = true,
    val notifyInterrupted: Boolean = true,
    val notifyQuestions: Boolean = true,
    val notifyApprovals: Boolean = true,
    /** Master switch for every haptic in the app. */
    val hapticsEnabled: Boolean = true,
    /** Diagnostic: stretch the typewriter to eight seconds so it can be watched. */
    val slowTypewriter: Boolean = false,
    /**
     * Send a message typed while a turn is running straight to the host as a steer,
     * instead of holding it above the composer until the turn settles. Off by
     * default, like iOS 0.9.9's 「默认引导发送」.
     */
    val steerByDefault: Boolean = false,
    /** Prefer a direct LAN socket over the relay when one can be found. */
    val localNetworkFirst: Boolean = false,
    /** The live link is a direct/LAN socket rather than the relay. */
    val isLocalNetwork: Boolean = false,
    /** A LAN scan is in flight, so the connection panel can say so. */
    val lanScanning: Boolean = false,
    /** The open turn's compact activity feed; only requested on a LAN link. */
    val activity: SessionActivityResult? = null,
    val activityExpanded: Boolean = false,
    val activityLoading: Boolean = false,
    val activityLoadingOlder: Boolean = false,
    val activityError: String? = null,
    /** Attachments staged for the next prompt, uploaded in the background. */
    val attachments: List<DraftAttachment> = emptyList(),
    /**
     * Bumped when the local sent-media archive changes, so user bubbles re-read
     * their local copies without polling the store on every recomposition.
     */
    val sentMediaRevision: Long = 0L,
    /** The draft and held prompt that belong to the open session. */
    val composer: ComposerInputUiState = ComposerInputUiState(),
    /** The host's advertised attachment limits, read once per connection. */
    val attachmentCapabilities: AttachmentCapabilities? = null,
    /** An upload is still running; send is refused until every draft is ready. */
    val attachmentBusy: Boolean = false,
    /** When each session was last on screen, so the list can mark what is new. */
    val seenAt: Map<String, Long> = emptyMap(),
    /** The account service, which is optional and never gates the free features. */
    val account: AccountUiState = AccountUiState(),
    val balance: BalanceUiState = BalanceUiState(),
    val filePreview: FilePreviewUiState = FilePreviewUiState(),
    /** A per-session replacement of the local session cache, when the operator asks. */
    val cacheRebuild: CacheRebuildUiState = CacheRebuildUiState(),
    /**
     * The open session's running turn, reduced from the host's state channel.
     *
     * Null when no turn is running, when nothing is selected, or when the host is
     * too old to push state frames — the screen then falls back to what the
     * transcript says, which is what it drew before the channel existed.
     */
    val liveTurn: LiveTurnView? = null,
    /**
     * The open session's process narrative, from `session.narrative`, history pages
     * or live narrative pushes. Null/empty means the host or cache has none and the
     * screen keeps the legacy state-frame path.
     */
    val narrative: NarrativeState? = null,
    /** Where a delegated child session came from, when this session has lineage. */
    val provenance: DelegationProvenance? = null,
    /** Folded compaction / model / effort notice separators for the open session. */
    val notices: List<ConversationNoticeLine> = emptyList(),
    /** The host's usage history for the home page, or null when it cannot be read. */
    val usageOverview: UsageHistory? = null,
    val usageLoading: Boolean = false,
    val usageUpdatedAtMillis: Long? = null,
    /** The agents this computer serves, and which one this phone is scoped to. */
    val agentCatalog: AgentCatalog = AgentCatalog(),
    /** The full-screen Agent switch covering the shell, or null when none is running. */
    val agentSwitch: AgentSwitchUiState? = null,
    /** The on-device agent's status, once the picker or settings asked for it. */
    val localAgentStatus: me.shirazu.dshmizar.localagent.LocalAgentStatus? = null,
    /** The screen is talking to the phone's own kernel, not to a computer. */
    val localAgentActive: Boolean = false,
    /** The first-run guide is on screen. */
    val onboardingOpen: Boolean = false,
    /** The guide is replaying because this build is newer than the stored version. */
    val onboardingUpdate: Boolean = false,
    /** The official or self-hosted relay this app is scoped to. */
    val serverSelection: ServerSelection = ServerSelection.official,
    /** A saved choice is verified; a failed new choice cannot be left in the guide. */
    val serverReady: Boolean = true,
    val serverVerifying: Boolean = false,
    val serverError: String? = null,
    /** The current self-hosted relay's own online-computer directory. */
    val selfHostedDesktops: List<SelfHostedDesktop> = emptyList(),
    val selfHostedDesktopsLoading: Boolean = false,
    val selfHostedDesktopsError: String? = null,
) {
    /**
     * The gate iOS uses for attachments and the running turn's detail: a paying
     * account anywhere, or any account on the LAN (which costs the relay nothing).
     */
    val isSelfHosted: Boolean get() = serverSelection.isSelfHosted

    val advancedFeaturesUnlocked: Boolean get() = isSelfHosted || account.isPaid || isLocalNetwork

    /**
     * The detailed Git list/diff gate. Never on the on-device local kernel; otherwise
     * only a paid account, a LAN link or a self-hosted relay may request it.
     */
    val gitDetailUnlocked: Boolean
        get() = me.shirazu.mizar.kit.workspaceGitDetailUnlocked(
            isLocalAgent = localAgentActive,
            isPaid = account.isPaid,
            isLocalNetwork = isLocalNetwork,
            isSelfHosted = isSelfHosted,
        )

    /** Drop every view of the previous computer/account scope. Preferences survive. */
    fun withoutHostScope(): UiState = copy(
        phase = Phase.UNPAIRED,
        pairingStage = null,
        syncProgress = null,
        syncEtaMillis = null,
        offlineBrowser = false,
        subagentTitles = emptyMap(),
        subagentLoading = false,
        hosts = emptyList(),
        host = null,
        welcome = null,
        sessions = emptyList(),
        titles = emptyMap(),
        workspacePaths = emptySet(),
        workspaces = emptyList(),
        groups = emptyList(),
        selectedSessionId = null,
        selectedSessionArchived = false,
        conversation = emptyList(),
        turns = emptyList(),
        oldestSeq = null,
        hasMore = false,
        exhausted = false,
        stats = null,
        pending = null,
        modelCatalog = null,
        modelCatalogError = null,
        permissionCatalog = null,
        modelChoice = emptyMap(),
        newSessionModel = null,
        problem = null,
        reconnecting = false,
        disconnectReason = null,
        latencyMillis = null,
        connectedAtMillis = null,
        latencyHistory = emptyList(),
        needsPairing = false,
        pendingNameHostId = null,
        statsError = null,
        conversationError = null,
        loadingConversation = false,
        busy = false,
        refreshing = false,
        newestSeq = null,
        isLocalNetwork = false,
        lanScanning = false,
        sessionFiles = SessionFilesSnapshot.EMPTY,
        workspaceGitDetail = null,
        workspaceGitDetailLoading = false,
        workspaceGitDetailError = null,
        workspaceGitDiff = null,
        workspaceGitDiffPath = null,
        workspaceGitDiffLoading = false,
        workspaceGitDiffError = null,
        previewDiffOpen = false,
        backgroundTasks = emptyList(),
        delegationNotice = null,
        activity = null,
        activityExpanded = false,
        activityLoading = false,
        activityLoadingOlder = false,
        activityError = null,
        attachments = emptyList(),
        attachmentCapabilities = null,
        attachmentBusy = false,
        seenAt = emptyMap(),
        liveTurn = null,
        narrative = null,
        provenance = null,
        notices = emptyList(),
        usageOverview = null,
        usageLoading = false,
        usageUpdatedAtMillis = null,
        agentCatalog = AgentCatalog(),
        localAgentActive = false,
    )
}

/**
 * The cache roots the settings file page counts and clears.
 *
 * User-sent media lives under `filesDir/sent-media` and is deliberately absent:
 * clearing preview/draft caches must never erase what the operator already sent.
 * The persistent preview cache (`filesDir/preview-cache`) is included because
 * the settings page says delivered files are kept on this phone and can be
 * cleared from there; preview-history footprints stay in their own store.
 */
internal object LocalFileCaches {
    val cacheSubdirectories: List<String> = listOf("attachments", "exports", "file-previews")
    const val previewFileName: String = "preview.pdf"
    const val previewCacheDirectoryName: String = PreviewCacheStore.DIRECTORY_NAME
    const val conversationCacheDirectoryName: String = "conversation-cache"

    fun cacheDirs(cacheDir: File): List<File> =
        cacheSubdirectories.map { name -> File(cacheDir, name) }

    fun previewCacheDir(filesDir: File): File = File(filesDir, previewCacheDirectoryName)

    fun conversationCacheDir(filesDir: File): File = File(filesDir, conversationCacheDirectoryName)

    fun clear(cacheDir: File, filesDir: File? = null) {
        cacheDirs(cacheDir).forEach { dir -> runCatching { dir.deleteRecursively() } }
        runCatching { File(cacheDir, previewFileName).delete() }
        if (filesDir != null) {
            runCatching { previewCacheDir(filesDir).deleteRecursively() }
            runCatching { conversationCacheDir(filesDir).deleteRecursively() }
        }
    }
}

private data class SessionFilesFoldKey(
    val sessionId: String?,
    val hostId: String?,
    val turns: List<ConversationTurn>,
    val narrative: NarrativeState?,
    val sessionCwd: String?,
    val hostHome: String?,
    val gitEntries: List<WorkspaceGitFileEntry>?,
    val previewOpen: Boolean,
    val previewSessionId: String?,
    val previewHostId: String?,
    val previewPath: String,
    val previewLoading: Boolean,
    val previewFailure: FilePreviewFailure?,
)

/**
 * Whether selecting [sessionId] opens a read-only page.
 *
 * An explicit archived hop keeps the page read-only wherever it came from; an
 * offline browser is read-only for every cached transcript it opens. No session
 * selected means nothing is read-only.
 */
internal fun resolveSelectedSessionArchived(
    sessionId: String?,
    archived: Boolean,
    offlineBrowser: Boolean,
): Boolean = sessionId != null && (archived || offlineBrowser)

/** The sentence a failed model catalogue read shows, with a localized fallback. */
internal fun modelCatalogErrorText(detail: String?, fallback: String): String =
    detail?.trim()?.takeIf { it.isNotEmpty() } ?: fallback

/** Drop the session-scoped P1 integration values when an engine/host scope is replaced. */
private fun UiState.clearedSessionIntegration(): UiState = copy(
    sessionFiles = SessionFilesSnapshot.EMPTY,
    workspaceGitDetail = null,
    workspaceGitDetailLoading = false,
    workspaceGitDetailError = null,
    workspaceGitDiff = null,
    workspaceGitDiffPath = null,
    workspaceGitDiffLoading = false,
    workspaceGitDiffError = null,
    previewDiffOpen = false,
    backgroundTasks = emptyList(),
    delegationNotice = null,
)

/**
 * The app's one state holder.
 *
 * It owns the connection, the session list, the open conversation and the
 * interaction surface, because all four are views of the same socket: a fresh
 * connection invalidates every one of them together.
 *
 * Two behaviours here are ports of bugs the iOS app paid for:
 *
 *  - **A refresh that arrives while one is running is remembered, not dropped.**
 *    Dropping it made the screen ignore the operator asking it to refresh.
 *  - **A load that returns nothing on a live connection is retried once.** The first
 *    request after a launch lands while the socket is still settling, and without
 *    the retry the figures above the composer and the transcript both stay blank
 *    until the operator leaves the session and comes back.
 */
class AppViewModel(application: Application) : AndroidViewModel(application) {

    private val credentials: CredentialStore = EncryptedCredentialStore(application)
    private val activity = ActivityStore(application)
    private val preferenceStore = PreferencesStore(application)
    private val indexStore: SessionIndexStore = FileSessionIndexStore(application)
    private val conversationCache = ConversationCache(application)
    /** Remembered preview history per session; footprint only, never cache bytes. */
    private val previewHistoryStore = PreviewHistoryStore.file(
        File(application.filesDir, "preview-history.json"),
    )
    /** Persistent preview bytes keyed by host/session/path; survives restarts and offline opens. */
    private val previewCacheStore = PreviewCacheStore(application)
    /** Background-task lists per session, merged without terminal regressions. */
    private val backgroundTaskCache = SessionBackgroundTaskCache()
    /** Phone-local copies of media the operator sent; survives cache clears and restarts. */
    internal val sentMediaStore = SentMediaStore(application)
    private val skillCache = FileAgentSkillStore(application)
    private val stashFileStore = StashFileStore(File(application.filesDir, "MizarStash"))
    private val stash = StashCoordinator(
        store = stashFileStore,
        sessionHeaders = { host ->
            if (_state.value.serverSelection.isSelfHosted) {
                emptyMap()
            } else {
                val accountId = _state.value.account.session?.profile?.id
                val currentScope = _state.value.serverSelection.scope(accountId)
                if (accountId == null || host.serverScope != currentScope) {
                    emptyMap()
                } else {
                    AccountIdentity.headers(
                        installId = accounts.installId,
                        token = _state.value.account.session?.token,
                        relayBaseUrl = host.baseUrl,
                        accountBaseUrl = BuildConfig.ACCOUNT_BASE_URL,
                    )
                }
            }
        },
        note = ::note,
        transport = OkHttpStashTransport(),
    )
    private val composerDrafts = SharedPreferencesComposerDraftStore(application)
    private val accounts: AccountStoring = EncryptedAccountStore(application)
    private val accountClient = AccountClient(
        baseUrl = BuildConfig.ACCOUNT_BASE_URL,
        appVersion = BuildConfig.VERSION_NAME,
    )

    private val _state = MutableStateFlow(storedPreferences(preferenceStore, activity))
    val state: StateFlow<UiState> = _state.asStateFlow()

    /**
     * First-use interface tour. Persisted separately from the onboarding guide;
     * shell readiness and capabilities are fed from MizarShell/RootScreen.
     */
    private val interfaceTourStore = InterfaceTourStore(
        SharedPreferencesInterfaceTourKeyValue(application),
    )
    val interfaceTour = InterfaceTourCoordinator(interfaceTourStore)

    /** What the domain coordinators read and write app state through. */
    private val store = FlowStateStore(_state)

    /** Per-session narrative rows, cache priming, owner isolation and refresh hints. */
    private val narratives = NarrativeCoordinator(
        store = store,
        scope = viewModelScope,
        note = ::note,
        hostKey = { _state.value.host?.storageKey },
        persist = { hostKey, sessionId, segments, provenance ->
            conversationCache.recordNarrative(hostKey, sessionId, segments, provenance)
        },
        scheduleRefresh = { sessionId ->
            if (_state.value.selectedSessionId == sessionId) refreshConversationQuietly()
        },
    )

    /** Host rows before stash-only inferred rows are merged into the sidebar. */
    private var hostSessionRows: List<SessionRow> = emptyList()
    /** Rows for the current engine before the surface filter, for same-socket refiltering. */
    private var engineSessionRows: List<SessionRow> = emptyList()
    /** `source` per session id from the live `session.list`, used for GUI/CLI filtering. */
    private var sessionSources: Map<String, String> = emptyMap()
    /** Whether the current live engine scope has its directory loaded. */
    private var directoryReady: Boolean = false
    /** Whether the directory on screen came from a cached offline switch. */
    private var browsingOfflineAgent: Boolean = false
    /** The engine of the last successful online connection, for the account return rule. */
    private var lastOnlineEngine: AgentEngine? = null
    /** The host whose disk-backed rows are currently allowed on screen. */
    private var hostCacheScope: String? = null

    /** One full-screen Agent switch: only one may be in flight at a time. */
    private val agentSwitches = AgentSwitchCoordinator()
    private var agentSwitchJob: Job? = null
    private var agentSwitchOrigin: AgentSwitchOrigin? = null
    private var agentSwitchForceReload: Boolean = false

    /** Everything a failed switch has to put back, captured before it starts. */
    private data class AgentSwitchOrigin(
        val host: PairedHost,
        val hosts: List<PairedHost>,
        val welcome: ServerFrame.Welcome?,
        val catalog: AgentCatalog,
        val target: AgentTarget,
        val phase: Phase,
        val offlineBrowser: Boolean,
        val problem: String?,
        val wasConnected: Boolean,
        val originSocket: MizarConnection?,
        val sessions: List<SessionRow>,
        val titles: Map<String, String>,
        val workspacePaths: Set<String>,
        val workspaces: List<WorkspaceRow>,
        val selectedSessionId: String?,
        val selectedSessionArchived: Boolean,
        val selectedSessionArchivedRequested: Boolean,
        val conversation: List<ConversationItem>,
        val turns: List<ConversationTurn>,
        val oldestSeq: Long?,
        val hasMore: Boolean,
        val exhausted: Boolean,
        val stats: SessionStatsFrame?,
        val narrative: NarrativeState?,
        val provenance: DelegationProvenance?,
        val notices: List<ConversationNoticeLine>,
        val liveTurn: LiveTurnView?,
        val newestSeq: Long?,
        val engineRows: List<SessionRow>,
        val hostRows: List<SessionRow>,
        val sources: Map<String, String>,
        val directoryReady: Boolean,
        val browsingOffline: Boolean,
        val lastOnlineEngine: AgentEngine?,
    )

    /** The settings switches; see [PreferencesCoordinator]. */
    private val preferences = PreferencesCoordinator(store, preferenceStore)

    /** The typed preference snapshot the settings screen and shell collect. */
    val appPreferences: StateFlow<AppPreferences> = preferences.appPreferences

    init {
        // The live update's stop button is a broadcast: it reaches this model through
        // a slot that exists only while the model does, so a dead process cannot be
        // asked to cancel anything and the receiver falls back to opening the app.
        LiveTurnCommands.install { sessionId ->
            cancelSession(sessionId)
            true
        }
    }

    override fun onCleared() {
        dictation.close()
        localEnhancementModel.close()
        LiveTurnCommands.install(null)
        LiveTurn.hide(getApplication())
        monitor.stopConnectionWatch()
        stopWatchers()
        localAgent.close()
        super.onCleared()
    }

    /**
     * The live socket, the epoch that identifies it, and why the last dial failed.
     *
     * The rules that used to be comments beside three separate fields -- a replaced
     * socket cannot act, and replacing comes before closing -- live in the object.
     */
    private val ownership = LinkOwnership()
    /** Bumped per settings request, so a late answer cannot overwrite a newer one. */
    private var settingsRevision = 0L
    private var localEnhancementJob: Job? = null
    private var localEnhancementRevision = 0L
    private var localEnhancementProbeJob: Job? = null
    private var localEnhancementProbeRevision = 0L
    /** Last presence we reported, re-asserted after a reconnect. */
    // False until an activity says otherwise: a process restarted in the background by
    // the foreground service is *not* being watched, and defaulting to true made the app
    // suppress exactly the notifications that restart exists to deliver.
    private var foreground = false

    /** When the screen last read the host, so returning to it can decide whether to refresh. */
    private var lastRefreshAt = 0L



    /** The app's own events, newest last, for the diagnostics export. */
    private val recentNotes = ArrayDeque<String>()

    /**
     * What crossed the wire, newest last, for the diagnostics export.
     *
     * The other half of [recentNotes]: a note says what the app decided, this says
     * whether the frame left and what came back. Bounded in the kit, so a long
     * session cannot grow it.
     */
    private val traffic = ProtocolLog()

    /** One LAN discovery at a time; a second trigger reuses the first. */
    private var lanSwitchJob: Job? = null

    /** The relay redial after a tier change, so two changes cannot stack two of them. */
    private var relaySwitchJob: Job? = null

    /**
     * The one in-flight re-read of the open conversation after a turn ended.
     *
     * Two things can say the transcript is stale -- the host's `turn.settled` event,
     * and the session list turning a row from running to idle -- and both can arrive
     * within the same second. One job, replaced never, keeps the two from fighting.
     */
    private var quietRefreshJob: Job? = null

    /** One optional `session.backgroundTasks` read at a time for the open session. */
    private var backgroundTasksJob: Job? = null

    /** A Remote-delegation hop waiting for a host/engine switch to finish before selecting. */
    private var pendingDelegation: PendingDelegationSelection? = null

    /**
     * Whether the open session was explicitly opened as archived (rather than only
     * read-only because the browser is offline). A reconnect clears the latter but
     * never makes an archived session writable.
     */
    private var selectedSessionArchivedRequested: Boolean = false

    // ── conversation prefetch ────────────────────────────────────────────────
    //
    // iOS warms the cache for the sessions in the list with one `session.sync` batch;
    // without it, opening a session costs a full page read before anything is drawn.
    // Android reads only the open session on demand, so the list read is the natural
    // moment to warm the next few -- one throttled batch, best effort, and skipped for
    // the rest of the connection once the host says it does not know the method.

    private var prefetchJob: Job? = null
    private var prefetchedAtMillis = 0L
    private var syncUnsupported = false

    /** The sentence the permanent notice currently shows, so it is only rewritten on change. */
    private var lastLinkNotice: String? = null

    private val appVersion: String get() = BuildConfig.VERSION_NAME
    private val deviceModel: String
        get() = listOf(Build.MANUFACTURER, Build.MODEL).filter { it.isNotBlank() }.joinToString(" ")

    private val isSelfHosted: Boolean get() = _state.value.isSelfHosted

    // ── launch, pairing, connection ──────────────────────────────────────────

    /** Load what is stored and connect to the most recent host. */
    fun start() {
        viewModelScope.launch {
            // The first-run guide comes before anything else: it is what explains the
            // computer to a person holding a phone with no pairing code yet. An
            // upgrade replays it once when the build is newer than the stored one.
            val (guide, update) = onboardingShouldOpen()
            if (guide) _state.update { it.copy(onboardingOpen = true, onboardingUpdate = update) }
            if (isSelfHosted) {
                PushTokens.store(getApplication(), null)
                _state.update { it.copy(account = AccountUiState(phase = AccountPhase.READY)) }
            } else {
                loadAccount()
            }
            val hosts = loadScopedHosts(migrateLegacy = true)
            val host = hosts.lastOrNull()
            // The account is a hard gate, so a signed-out phone does not dial: the
            // session list is kept on screen for after sign-in, and the gate owns the
            // window until then. Signing in redials through onAccountIdentityChanged().
            if (!isSelfHosted && _state.value.account.session == null) {
                _state.update { it.copy(phase = Phase.UNPAIRED, hosts = hosts, host = host) }
                return@launch
            }
            if (host == null) {
                _state.update { it.copy(phase = Phase.UNPAIRED, hosts = emptyList()) }
                if (isSelfHosted) {
                    loadSelfHostedDesktops()
                } else {
                    publishLinkNotice(getApplication<Application>().getString(R.string.link_no_host))
                }
                return@launch
            }
            _state.update { it.copy(phase = Phase.CONNECTING, hosts = hosts, host = host) }
            publishLinkNotice(getApplication<Application>().getString(R.string.link_connecting))
            connect(host)
        }
    }

    /**
     * Every stored host is scoped to exactly one server and account. Legacy
     * unscoped pairings are adopted only when their relay origin proves the scope.
     */
    private suspend fun loadScopedHosts(migrateLegacy: Boolean = false): List<PairedHost> {
        val selection = _state.value.serverSelection
        val accountId = _state.value.account.session?.profile?.id
        val migrated = mutableListOf<PairedHost>()
        for (host in credentials.loadAll()) {
            val assigned = if (host.serverScope != null) {
                host
            } else {
                if (!migrateLegacy || (!selection.isSelfHosted && accountId == null)) {
                    migrated += host
                    continue
                }
                val inferred = ServerScope.inferLegacy(host, selection)
                if (inferred == null) {
                    migrated += host
                    continue
                }
                val scoped = host.copy(serverScope = inferred)
                val committed = runCatching {
                    if (host.storageKey != scoped.storageKey) {
                        indexStore.load(host.storageKey)?.let { index ->
                            indexStore.save(index.copy(hostId = scoped.hostId, storageKey = scoped.storageKey))
                        }
                        conversationCache.moveHost(host.storageKey, scoped.storageKey)
                        stashFileStore.move(host.storageKey, scoped.storageKey)
                        activity.moveHostKeys(host.storageKey, scoped.storageKey)
                    }
                    credentials.save(scoped)
                }.isSuccess
                if (committed) scoped else host
            }
            migrated += assigned
        }
        return ServerScope.currentHosts(migrated, selection, accountId)
    }

    // ── account ──────────────────────────────────────────────────────────────
    //
    // The account domain lives in AccountCoordinator; these keep the names the
    // screens already call. What stays here is the wiring: where a string comes
    // from, how a browser is opened, and what a changed identity means for the
    // socket. The explanations sit with the code that does the work.

    private val strings = object : Text {
        override fun get(id: Int): String = this@AppViewModel.getApplication<Application>().getString(id)

        override fun get(id: Int, vararg args: Any): String =
            this@AppViewModel.getApplication<Application>().getString(id, *args)
    }

    private val account = AccountCoordinator(
        store = store,
        accounts = accounts,
        api = accountClient,
        scope = viewModelScope,
        text = strings,
        deviceName = deviceModel,
        deviceModel = Build.MODEL,
        appVersion = appVersion,
        openBrowser = ::openBrowser,
        onIdentityChanged = {
            // The account is a hard gate: signing out must stop the socket rather than
            // leave it carrying anonymous relay traffic behind the gate screen, and
            // signing in must redial with the new identity headers.
            onAccountIdentityChanged()
            // The announcement socket is per account session: a sign-in or sign-out
            // has to move it to the token that is current now.
            announcements.update(_state.value.account.session?.token, foregroundForAnnouncements)
        },
        // The plan decides which relay the host's tunnel uses; a change asks the
        // host to move. Nothing else in the account domain touches the socket.
        onPlanChanged = {
            if (!isSelfHosted) {
                ownership.current?.let { socket -> viewModelScope.launch { syncRelayTier(socket) } }
            }
        },
        onDeviceRemoved = ::onAccountDeviceRemoved,
        desktopsApi = accountClient,
    )

    /** Read the stored session and quietly refresh it. Never blocks a launch. */
    private suspend fun loadAccount() {
        account.load()
        // The stored session is what a cold start finds already signed in, and it
        // arrives after the activity's first onStart. The identity callback covers a
        // sign-in but not this, so the announcement socket would stay shut for a
        // signed-in phone until the next foreground cycle without this line.
        if (!isSelfHosted) {
            announcements.update(_state.value.account.session?.token, foregroundForAnnouncements)
        }
    }

    /**
     * Verify a server choice before persisting it.
     *
     * Official mode stays a switch back to the account service. Self-hosted mode
     * must prove its HTTPS origin, tunnel protocol and optional PIN first.
     */
    fun verifyAndApplyServer(selection: ServerSelection) {
        if (_state.value.serverVerifying) return
        if (selection.mode == ServerMode.OFFICIAL) {
            // Preserve the self-hosted origin and PIN so switching back is one tap,
            // while official scoping ignores both.
            viewModelScope.launch { applyServerSelection(selection.copy(mode = ServerMode.OFFICIAL)) }
            return
        }
        val origin = selection.normalizedOrigin
        if (origin == null) {
            _state.update {
                it.copy(
                    serverReady = false,
                    serverError = "Enter an HTTPS relay origin without a path.",
                )
            }
            return
        }
        val checked = selection.copy(origin = origin, pin = selection.pin.trim())
        _state.update { it.copy(serverReady = false, serverVerifying = true, serverError = null) }
        viewModelScope.launch {
            try {
                ServerProbe.check(checked)
                applyServerSelection(checked)
            } catch (error: ServerProbeError) {
                _state.update {
                    it.copy(serverReady = false, serverVerifying = false, serverError = error.message)
                }
            } catch (error: Throwable) {
                _state.update {
                    it.copy(
                        serverVerifying = false,
                        serverReady = false,
                        serverError = error.message ?: "The relay verification failed.",
                    )
                }
            }
        }
    }

    /** An edited saved server is not the verified choice until it is checked again. */
    fun serverDraftChanged(selection: ServerSelection) {
        val saved = _state.value.serverSelection
        val unchanged = selection.mode == saved.mode &&
            selection.origin.trim() == saved.origin.trim() &&
            selection.pin.trim() == saved.pin.trim()
        _state.update {
            it.copy(
                serverReady = selection.mode == ServerMode.OFFICIAL ||
                    (selection.mode == saved.mode && unchanged),
                serverError = if (unchanged) it.serverError else null,
            )
        }
    }

    /**
     * Switch scopes without deleting anything from either side.
     *
     * The live socket and every visible host cache belong to the old scope, so they
     * are cleared before the new scope's credentials are read. Official credentials
     * remain encrypted on disk while self-hosted mode runs without them.
     */
    private suspend fun applyServerSelection(selection: ServerSelection) {
        abortAgentSwitch()
        if (_state.value.localAgentActive) leaveLocalAgent()
        invalidateConnectionScope(unregisterPush = true, cancelVisibleScope = true)
        liveTurn.hide()
        announcements.clear()
        surveys.close()
        clearAttachments()

        activity.setServerSelection(selection)
        if (selection.isSelfHosted) PushTokens.store(getApplication(), null)
        _state.update {
            it.withoutHostScope().copy(
                serverSelection = selection,
                serverReady = true,
                serverVerifying = false,
                serverError = null,
                phase = Phase.UNPAIRED,
                host = null,
                welcome = null,
                hosts = emptyList(),
                sessions = emptyList(),
                groups = emptyList(),
                titles = emptyMap(),
                conversation = emptyList(),
                turns = emptyList(),
                stats = null,
                selectedSessionId = null,
                selfHostedDesktops = emptyList(),
                selfHostedDesktopsError = null,
                account = AccountUiState(phase = AccountPhase.READY),
            )
        }
        if (!selection.isSelfHosted) loadAccount()
        val hosts = loadScopedHosts()
        val restored = hosts.lastOrNull()
        _state.update {
            it.copy(
                hosts = hosts,
                host = restored,
                phase = if (restored == null) Phase.UNPAIRED else Phase.CONNECTING,
            )
        }
        if (selection.isSelfHosted) loadSelfHostedDesktops()
        if (restored != null) connect(restored)
        note("server: switched to ${selection.mode.name.lowercase()}")
    }

    /** Read the computers online on the configured self-hosted relay. */
    fun loadSelfHostedDesktops() {
        val selection = _state.value.serverSelection
        if (!selection.isSelfHosted || selection.normalizedOrigin == null) return
        if (_state.value.selfHostedDesktopsLoading) return
        _state.update {
            it.copy(selfHostedDesktopsLoading = true, selfHostedDesktopsError = null)
        }
        val generation = ownership.currentEpoch
        viewModelScope.launch {
            try {
                val desktops = SelfHostedDirectoryClient(selection).list()
                if (ownership.currentEpoch != generation || _state.value.serverSelection != selection) {
                    return@launch
                }
                _state.update {
                    it.copy(
                        selfHostedDesktops = desktops,
                        selfHostedDesktopsLoading = false,
                        selfHostedDesktopsError = null,
                    )
                }
            } catch (error: ServerProbeError) {
                if (ownership.currentEpoch != generation || _state.value.serverSelection != selection) {
                    return@launch
                }
                _state.update {
                    it.copy(
                        selfHostedDesktopsLoading = false,
                        selfHostedDesktopsError = error.message,
                    )
                }
            } catch (error: Throwable) {
                if (ownership.currentEpoch != generation || _state.value.serverSelection != selection) {
                    return@launch
                }
                _state.update {
                    it.copy(
                        selfHostedDesktopsLoading = false,
                        selfHostedDesktopsError = error.message ?: "The computer directory could not be read.",
                    )
                }
            }
        }
    }

    /** Pair one computer found in the self-hosted directory with its 8-character code. */
    fun pairSelfHosted(desktop: SelfHostedDesktop, code: String, deviceName: String) {
        val selection = _state.value.serverSelection
        val origin = selection.normalizedOrigin
        if (!selection.isSelfHosted || origin == null) return
        val room = desktop.room.trim().trim('/')
        if (room.isEmpty()) return
        pair(
            target = PairingTarget(
                authority = null,
                code = code,
                hostName = desktop.name,
                protocolVersion = 1,
                baseUrl = "$origin/r/$room",
            ),
            deviceName = deviceName,
        )
    }


    /** Pull the profile again; the account screen's retry and the foreground hook. */
    fun refreshAccount() = account.refresh()

    /** A phone that comes back to the foreground asks once, quietly. */
    fun refreshAccountOnForeground() = account.refreshOnForeground()

    fun openAccountScreen() = account.openScreen()

    // ── balance ─────────────────────────────────────────────────────────────

    fun refreshBalance() {
        _state.update { it.copy(balance = it.balance.copy(loading = true, failed = false)) }
        viewModelScope.launch {
            val socket = ownership.current
            if (socket == null) {
                _state.update { it.copy(balance = it.balance.copy(loading = false, failed = true)) }
                return@launch
            }
            // The host validates all three: a version, a locale and an offset, because
            // DeepSeek's own answer is formatted for whoever asks.
            val client = me.shirazu.mizar.kit.jsonObjectOf(
                "version" to jsonString(appVersion),
                "locale" to jsonString(java.util.Locale.getDefault().toLanguageTag()),
                "timezoneOffsetSeconds" to me.shirazu.mizar.kit.jsonInt(
                    java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 1000,
                ),
            )
            val result = runCatching {
                socket.call<me.shirazu.mizar.kit.account.BalanceResult>(
                    "account.balance",
                    payload("client" to client),
                )
            }
            result.fold(
                onSuccess = { answer ->
                    _state.update {
                        it.copy(balance = it.balance.copy(loading = false, failed = false, result = answer))
                    }
                    note("balance: ${answer.status}")
                },
                onFailure = { error ->
                    _state.update { it.copy(balance = it.balance.copy(loading = false, failed = true)) }
                    note("balance failed: ${error.message}")
                },
            )
        }
    }

    fun closeAccountScreen() = account.closeScreen()

    /** Read the account's computers for the account screen. */
    fun loadAccountDesktops() {
        if (!isSelfHosted) account.loadDesktops()
    }

    /**
     * Open a computer the account found, without a pairing code.
     *
     * The relay asks the computer to mint a token for this phone; the room it
     * answers in is the same shape a paired host stores, so everything after this
     * point is the ordinary connection path. The token is a bearer credential, so it
     * only travels over the account's TLS connection and is stored like a pairing's.
     */
    fun openAccountDesktop(
        desktop: me.shirazu.mizar.kit.account.AccountDesktop,
        engine: AgentEngine? = null,
    ) {
        if (isSelfHosted) return
        val session = _state.value.account.session ?: return
        val selection = _state.value.serverSelection
        if (_state.value.account.desktopsLoading) return
        val engineWire = engine?.wireName ?: activity.agentEngine()
        viewModelScope.launch {
            val generation = invalidateConnectionScope(unregisterPush = true)
            _state.update {
                it.withoutHostScope().copy(
                    phase = Phase.CONNECTING,
                    account = it.account.copy(desktopsLoading = true, desktopsError = null),
                )
            }
            try {
                val connection = accountClient.connectToDesktop(
                    token = session.token,
                    deviceId = desktop.deviceId,
                    engine = engineWire,
                )
                val currentSession = _state.value.account.session
                if (ownership.currentEpoch != generation ||
                    currentSession?.token != session.token ||
                    currentSession?.profile?.id != session.profile.id ||
                    _state.value.serverSelection != selection
                ) {
                    return@launch
                }
                val base = me.shirazu.mizar.kit.account.relayRoomUrl(
                    BuildConfig.ACCOUNT_BASE_URL,
                    connection.room,
                ) ?: throw IllegalStateException("the account service named a room this build cannot dial")
                val serverScope = _state.value.serverSelection.scope(session.profile.id)
                val existing = ServerScope.accountDesktopPairing(
                    hosts = credentials.loadAll(),
                    serverScope = serverScope,
                    accountDesktopId = desktop.deviceId,
                )
                val pending = PairedHost(
                    hostId = "",
                    hostName = desktop.name.ifBlank { desktop.model.ifBlank { desktop.deviceId } },
                    authority = null,
                    baseUrl = base.trimEnd('/'),
                    deviceId = "",
                    deviceToken = connection.token,
                    pairedAtMillis = existing?.pairedAtMillis ?: System.currentTimeMillis(),
                    pairingId = existing?.pairingId ?: UUID.randomUUID().toString(),
                    accountDesktopId = desktop.deviceId,
                    serverScope = serverScope,
                    label = existing?.label,
                )
                _state.update {
                    it.copy(
                        host = pending,
                        account = it.account.copy(desktopsLoading = false, screenOpen = false),
                        phase = Phase.CONNECTING,
                    )
                }
                connect(pending, engine = AgentEngine.fromWire(engineWire))
            } catch (error: Throwable) {
                val currentSession = _state.value.account.session
                if (ownership.currentEpoch != generation ||
                    currentSession?.token != session.token ||
                    currentSession?.profile?.id != session.profile.id ||
                    _state.value.serverSelection != selection
                ) {
                    return@launch
                }
                _state.update {
                    it.copy(
                        phase = Phase.UNPAIRED,
                        account = it.account.copy(
                            desktopsLoading = false,
                            desktopsError = messageOf(error, desktop.name),
                        ),
                    )
                }
            }
        }
    }

    /** Remove another signed-in device; the current one leaves through logout. */
    fun removeAccountDevice(deviceId: String) {
        if (isSelfHosted) return
        if (_state.value.host?.accountDesktopId == deviceId) {
            invalidateConnectionScope(unregisterPush = true)
            liveTurn.hide()
            announcements.clear()
            clearAttachments()
            _state.update {
                it.withoutHostScope().copy(phase = Phase.UNPAIRED)
            }
        }
        account.removeDevice(deviceId)
    }

    /**
     * A removed account computer cannot remain selected or paired in this account
     * scope. Other servers' pairings with the same host id are untouched.
     */
    private fun onAccountDeviceRemoved(deviceId: String) {
        viewModelScope.launch {
            val current = _state.value.host
            val open = current?.accountDesktopId == deviceId
            if (open) {
                invalidateConnectionScope(unregisterPush = true)
                liveTurn.hide()
            }
            val matches = credentials.loadAll().filter {
                it.accountDesktopId == deviceId &&
                    it.serverScope == _state.value.serverSelection.scope(_state.value.account.profile?.id)
            }
            for (host in matches) {
                AndroidPushNotifications.cancelScope(getApplication(), host.pushIdentity())
                credentials.remove(host.storageKey)
                indexStore.remove(host.storageKey)
                AgentTarget.all.forEach { indexStore.remove(agentDirectoryKey(host.storageKey, it)) }
                stash.remove(host.storageKey)
                conversationCache.removeHost(host.storageKey)
                hostTools.forgetHost(host.storageKey)
            }
            val hosts = loadScopedHosts()
            _state.update { current ->
                if (open) {
                    current.withoutHostScope().copy(hosts = hosts)
                } else {
                    current.copy(hosts = hosts)
                }
            }
        }
    }

    fun setAccountMode(mode: AccountMode) = account.setMode(mode)

    fun showHandoffEntry(show: Boolean) = account.showHandoffEntry(show)

    // ── delivered files ─────────────────────────────────────────────────────

    /**
     * Open one of the files a turn handed over.
     *
     * Online, the bytes are read in protocol slices into one request-scoped
     * working copy and, after a successful read, copied into the persistent
     * preview cache. Offline or after a network read failure a cached copy of the
     * same host/session/path opens through the same text/image/PDF/DOCX parser;
     * explicit "too large" and unsupported answers never fall back. Every update
     * is fenced by the request id and the live socket that supplied the bytes.
     */
    fun openFilePreview(path: String, name: String) {
        val requestId = ++filePreviewGeneration
        val previous = _state.value.filePreview.sourceFile
        val hostId = _state.value.host?.hostId
        val sessionId = _state.value.selectedSessionId
        val socket = ownership.current
        val epoch = ownership.currentEpoch
        val kind = FilePreviewPolicy.kindOf(name)
        val target = SessionAttachmentPreview.previewTargetFor(hostId, sessionId, path)
        _state.update {
            it.copy(
                filePreview = FilePreviewUiState(
                    open = true,
                    requestId = requestId,
                    sessionId = sessionId,
                    hostId = hostId,
                    path = path,
                    name = name,
                    kind = kind,
                    loading = true,
                ),
            )
        }
        if (socket == null || sessionId == null) {
            if (target != null && previewCacheStore.has(target)) {
                viewModelScope.launch {
                    withContext(Dispatchers.IO) { discardPreviewWorkingCopy(previous) }
                    val opened = showCachedPreview(
                        target = target,
                        name = name,
                        requestId = requestId,
                        hostId = hostId,
                        sessionId = sessionId,
                        path = path,
                    )
                    if (!opened) publishPreviewFailure(requestId, FilePreviewFailure.READ)
                }
            } else {
                publishPreviewFailure(requestId, FilePreviewFailure.READ)
            }
            return
        }
        viewModelScope.launch {
            withContext(Dispatchers.IO) { discardPreviewWorkingCopy(previous) }
            val source = runCatching {
                downloadFilePreview(socket, epoch, sessionId, path, name, requestId)
            }.onFailure { note("file.read failed: ${it.message}") }.getOrNull()
            if (source == null || source.failure != null) {
                val failure = source?.failure
                source?.let { discardPreviewWorkingCopy(it.file) }
                if (target != null && SessionAttachmentPreview.shouldFallbackToCache(kind, failure)) {
                    val opened = showCachedPreview(
                        target = target,
                        name = name,
                        requestId = requestId,
                        hostId = hostId,
                        sessionId = sessionId,
                        path = path,
                    )
                    if (opened) return@launch
                }
                publishPreviewFailure(requestId, failure ?: FilePreviewFailure.READ)
                return@launch
            }
            if (_state.value.filePreview.requestId != requestId) {
                discardPreviewWorkingCopy(source.file)
                return@launch
            }
            val file = source.file
            if (target != null && SessionAttachmentPreview.shouldPersistPreview(kind)) {
                withContext(Dispatchers.IO) {
                    runCatching { previewCacheStore.put(target, file, name) }
                }
            }
            presentPreviewFile(
                file = file,
                byteSize = source.byteSize,
                kind = kind,
                requestId = requestId,
                hostId = hostId,
                sessionId = sessionId,
                path = path,
                name = name,
                fromCache = false,
            )
        }
    }

    private fun publishPreviewFailure(
        requestId: Long,
        failure: FilePreviewFailure,
        fromCache: Boolean = false,
    ) {
        _state.update {
            if (it.filePreview.requestId != requestId) return@update it
            it.copy(
                filePreview = it.filePreview.copy(
                    loading = false,
                    failure = failure,
                    fromCache = fromCache,
                ),
            )
        }
    }

    /**
     * Copy a persistent cached file into this request's working directory and
     * display it through the normal parser. Returns false when there is no cache
     * hit or the working copy cannot be materialized.
     */
    private suspend fun showCachedPreview(
        target: PreviewTarget,
        name: String,
        requestId: Long,
        hostId: String?,
        sessionId: String?,
        path: String,
    ): Boolean {
        val cached = withContext(Dispatchers.IO) {
            runCatching { previewCacheStore.get(target) }.getOrNull()
        } ?: return false
        if (_state.value.filePreview.requestId != requestId) return true
        val file = withContext(Dispatchers.IO) {
            materializeCachedPreview(cached, name, requestId)
        } ?: return false
        if (_state.value.filePreview.requestId != requestId) {
            discardPreviewWorkingCopy(file)
            return true
        }
        presentPreviewFile(
            file = file,
            byteSize = file.length(),
            kind = FilePreviewPolicy.kindOf(name),
            requestId = requestId,
            hostId = hostId,
            sessionId = sessionId,
            path = path,
            name = name,
            fromCache = true,
        )
        return true
    }

    private fun materializeCachedPreview(cached: File, name: String, requestId: Long): File? {
        val directory = File(getApplication<Application>().cacheDir, "file-previews/$requestId")
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) return null
        val file = File(directory, FilePreviewPolicy.safeShareName(name))
        return try {
            cached.inputStream().use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            }
            if (file.isFile && file.length() == cached.length()) {
                file
            } else {
                runCatching { file.delete() }
                null
            }
        } catch (_: Throwable) {
            runCatching { file.delete() }
            null
        }
    }

    /**
     * Parse one already-local preview file and publish its state.
     *
     * Both network downloads and persistent-cache hits go through this path, so
     * text, Markdown, images, lazy PDF pages and DOCX behave identically offline.
     */
    private suspend fun presentPreviewFile(
        file: File,
        byteSize: Long,
        kind: FilePreviewKind,
        requestId: Long,
        hostId: String?,
        sessionId: String?,
        path: String,
        name: String,
        fromCache: Boolean,
    ) {
        if (kind == FilePreviewKind.PDF) {
            val count = withContext(Dispatchers.IO) { pdfPageCount(file) }
            if (_state.value.filePreview.requestId != requestId) {
                discardPreviewWorkingCopy(file)
                return
            }
            if (count == null) {
                discardPreviewWorkingCopy(file)
                _state.update {
                    if (it.filePreview.requestId != requestId) it
                    else it.copy(
                        filePreview = it.filePreview.copy(
                            loading = false,
                            failure = FilePreviewFailure.PDF,
                            fromCache = fromCache,
                        ),
                    )
                }
                return
            }
            _state.update {
                if (it.filePreview.requestId == requestId) {
                    it.copy(
                        filePreview = it.filePreview.copy(
                            loading = false,
                            sourceFile = file,
                            byteSize = byteSize,
                            pdfPageCount = count,
                            fromCache = fromCache,
                        ),
                    )
                } else {
                    it
                }
            }
            if (hostId != null && sessionId != null) rememberPreviewHistory(sessionId, hostId, path)
            return
        }

        var text: String? = null
        var truncated = false
        var docxDocument: DocxDocument? = null
        var docxFailure: FilePreviewFailure? = null
        when (kind) {
            FilePreviewKind.MARKDOWN, FilePreviewKind.TEXT -> {
                val prefix = withContext(Dispatchers.IO) {
                    runCatching {
                        file.inputStream().use { input ->
                            val output = java.io.ByteArrayOutputStream()
                            val buffer = ByteArray(16 * 1024)
                            var remaining = FilePreviewPolicy.MAX_TEXT_PREVIEW_BYTES
                            while (remaining > 0) {
                                val read = input.read(buffer, 0, minOf(buffer.size, remaining))
                                if (read < 0) break
                                output.write(buffer, 0, read)
                                remaining -= read
                            }
                            output.toByteArray()
                        }
                    }.getOrNull()
                }
                if (prefix == null) {
                    discardPreviewWorkingCopy(file)
                    publishPreviewFailure(requestId, FilePreviewFailure.READ, fromCache)
                    return
                }
                text = String(prefix, Charsets.UTF_8)
                truncated = byteSize > prefix.size
            }

            FilePreviewKind.DOCX -> {
                when (val parsed = withContext(Dispatchers.IO) {
                    runCatching { DocxPreview.render(file) }.getOrNull()
                }) {
                    is DocxPreviewResult.Document -> docxDocument = parsed.value
                    DocxPreviewResult.TooLarge -> docxFailure = FilePreviewFailure.TOO_LARGE
                    DocxPreviewResult.Invalid,
                    null,
                    -> docxFailure = FilePreviewFailure.DOCX
                }
            }

            FilePreviewKind.IMAGE,
            FilePreviewKind.OTHER,
            FilePreviewKind.PDF,
            -> Unit
        }
        if (_state.value.filePreview.requestId != requestId) {
            discardPreviewWorkingCopy(file)
            return
        }
        _state.update {
            if (it.filePreview.requestId == requestId) {
                it.copy(
                    filePreview = it.filePreview.copy(
                        loading = false,
                        sourceFile = file,
                        byteSize = byteSize,
                        text = text,
                        docxDocument = docxDocument,
                        truncated = truncated,
                        unsupported = kind == FilePreviewKind.OTHER,
                        failure = docxFailure,
                        fromCache = fromCache,
                    ),
                )
            } else {
                it
            }
        }
        if (docxFailure == null && hostId != null && sessionId != null) {
            rememberPreviewHistory(sessionId, hostId, path)
        }
    }

    /**
     * Remember a host file the operator opened, and refresh the session files page.
     * Only called from [openFilePreview]; locally sent attachments never pass here.
     */
    private fun rememberPreviewHistory(sessionId: String, hostId: String, path: String) {
        val target = SessionAttachmentPreview.previewTarget(sessionId, hostId, path)
        previewHistoryStore.remember(target)
        refreshSessionFiles()
    }

    /** Drop one preview-history footprint; cached bytes and the open sheet are untouched. */
    fun removePreviewHistory(id: String) {
        val sessionId = _state.value.selectedSessionId ?: return
        if (previewHistoryStore.remove(id, sessionId)) refreshSessionFiles()
    }

    /** Forget this session's preview history; cached bytes are untouched. */
    fun clearPreviewHistory() {
        val sessionId = _state.value.selectedSessionId ?: return
        previewHistoryStore.clear(sessionId)
        refreshSessionFiles()
    }

    /**
     * Re-fold the open session's files page.
     *
     * `cachedIds` asks the persistent preview cache about every preview-history
     * row scoped to this session and computer, not only the preview open now.
     */
    private fun refreshSessionFiles() {
        val current = _state.value
        val sessionId = current.selectedSessionId
        val hostId = current.host?.hostId
        val history = if (sessionId != null) previewHistoryStore.list(sessionId) else emptyList()
        val cachedIds = SessionAttachmentPreview.cachedPreviewCacheIds(
            history = history,
            sessionId = sessionId,
            hostId = hostId,
            isCached = { target -> previewCacheStore.has(target) },
        )
        val snapshot = SessionAttachmentPreview.aggregateSessionFiles(
            turns = current.turns,
            narrative = current.narrative,
            history = history,
            sessionId = sessionId,
            hostId = hostId,
            cachedIds = cachedIds,
            workspaceRoot = sessionWorkspaceRoot(current),
            gitPaths = current.workspaceGitDetail?.entries?.map { it.path }.orEmpty(),
        )
        if (snapshot != _state.value.sessionFiles) {
            _state.update { state ->
                if (state.selectedSessionId != sessionId || state.host?.hostId != hostId) state
                else state.copy(sessionFiles = snapshot)
            }
        }
    }

    /** The selected session's own directory, else the host home. */
    private fun sessionWorkspaceRoot(state: UiState): String? {
        val selected = state.selectedSessionId
        val cwd = state.sessions.firstOrNull { it.sessionId == selected }
            ?.cwd?.trim()?.takeIf { it.isNotEmpty() }
        return cwd ?: state.welcome?.home?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** Retry the open preview online; a successful download updates the persistent cache. */
    fun retryFilePreview() {
        val preview = _state.value.filePreview
        if (preview.path.isNotBlank() && preview.name.isNotBlank()) {
            openFilePreview(preview.path, preview.name)
        }
    }

    fun closeFilePreview() {
        filePreviewGeneration += 1
        val source = _state.value.filePreview.sourceFile
        gitDetail.closePreviewDiff()
        _state.update { it.copy(filePreview = FilePreviewUiState()) }
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                discardPreviewWorkingCopy(source)
            }
        }
    }

    /**
     * Delete a request-scoped working copy under `cacheDir/file-previews` only.
     *
     * A persistent preview-cache file lives under `filesDir/preview-cache`; even
     * if a caller ever hands one here, this guard refuses to delete it.
     */
    private fun discardPreviewWorkingCopy(file: File?) {
        if (file == null) return
        val root = runCatching {
            File(getApplication<Application>().cacheDir, "file-previews").canonicalFile
        }.getOrNull() ?: return
        val candidate = runCatching { file.canonicalFile }.getOrNull() ?: return
        if (!candidate.path.startsWith(root.path + File.separator)) return
        runCatching { file.parentFile?.deleteRecursively() }
    }

    /**
     * Render one PDF page when its row reaches the viewport.
     *
     * The renderer and input descriptor are opened for this page only. At most a
     * small window of bitmaps is retained, and a stale request cannot publish over
     * another document.
     */
    fun loadPdfPage(pageIndex: Int) {
        val preview = _state.value.filePreview
        val file = preview.sourceFile ?: return
        if (!preview.open ||
            preview.kind != FilePreviewKind.PDF ||
            pageIndex !in 0 until preview.pdfPageCount ||
            pageIndex in preview.pdfPages ||
            pageIndex in preview.pdfLoadingPages ||
            pageIndex in preview.pdfFailedPages
        ) {
            return
        }
        val requestId = preview.requestId
        _state.update {
            if (it.filePreview.requestId == requestId) {
                it.copy(filePreview = it.filePreview.copy(pdfLoadingPages = it.filePreview.pdfLoadingPages + pageIndex))
            } else {
                it
            }
        }
        viewModelScope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                runCatching { renderPdfPage(file, pageIndex) }.onFailure {
                    note("pdf page $pageIndex failed: ${it.message}")
                }.getOrNull()
            }
            _state.update {
                if (it.filePreview.requestId != requestId) return@update it
                val current = it.filePreview
                val loading = current.pdfLoadingPages - pageIndex
                if (bitmap == null) {
                    it.copy(
                        filePreview = current.copy(
                            pdfLoadingPages = loading,
                            pdfFailedPages = current.pdfFailedPages + pageIndex,
                        ),
                    )
                } else {
                    val retained = (current.pdfPages + (pageIndex to bitmap))
                        .entries
                        .sortedBy { entry -> kotlin.math.abs(entry.key - pageIndex) }
                        .take(FilePreviewPolicy.MAX_PDF_LOADED_PAGES)
                        .associate { entry -> entry.key to entry.value }
                    it.copy(
                        filePreview = current.copy(
                            pdfLoadingPages = loading,
                            pdfPages = retained,
                        ),
                    )
                }
            }
        }
    }

    /** Retry a PDF page that failed to render; a successful page is never re-rendered. */
    fun retryPdfPage(pageIndex: Int) {
        val preview = _state.value.filePreview
        if (!preview.open || preview.kind != FilePreviewKind.PDF) return
        if (pageIndex !in preview.pdfFailedPages) return
        val requestId = preview.requestId
        _state.update {
            if (it.filePreview.requestId != requestId) it
            else it.copy(
                filePreview = it.filePreview.copy(
                    pdfFailedPages = it.filePreview.pdfFailedPages - pageIndex,
                ),
            )
        }
        loadPdfPage(pageIndex)
    }

    /**
     * Materialize a fresh FileProvider-readable copy and return the system chooser.
     *
     * The permission-bearing intent is created here so the UI cannot accidentally
     * grant access to the private preview source. Each share gets a new directory
     * under the one FileProvider export root.
     */
    fun prepareFilePreviewShare(onReady: (Intent) -> Unit) {
        val preview = _state.value.filePreview
        val source = preview.sourceFile
        if (!preview.open || source == null || !source.isFile) {
            _state.update {
                it.copy(filePreview = it.filePreview.copy(sharing = false, shareFailure = true))
            }
            return
        }
        val requestId = preview.requestId
        _state.update {
            if (it.filePreview.requestId == requestId) {
                it.copy(filePreview = it.filePreview.copy(sharing = true, shareFailure = false))
            } else {
                it
            }
        }
        viewModelScope.launch {
            val intent = withContext(Dispatchers.IO) { createPreviewShareIntent(preview, source) }
            if (_state.value.filePreview.requestId != requestId) return@launch
            _state.update {
                it.copy(
                    filePreview = it.filePreview.copy(
                        sharing = false,
                        shareFailure = intent == null,
                    ),
                )
            }
            if (intent != null) onReady(intent)
        }
    }

    fun reportFilePreviewShareFailure() {
        _state.update {
            it.copy(filePreview = it.filePreview.copy(sharing = false, shareFailure = true))
        }
    }

    private var filePreviewGeneration = 0L

    private class DownloadedPreview(
        val file: File,
        val byteSize: Long,
        val failure: FilePreviewFailure? = null,
    )

    private suspend fun downloadFilePreview(
        socket: me.shirazu.mizar.kit.MizarConnection,
        epoch: Int,
        sessionId: String,
        path: String,
        name: String,
        requestId: Long,
    ): DownloadedPreview {
        val directory = File(getApplication<Application>().cacheDir, "file-previews/$requestId")
        val file = File(directory, FilePreviewPolicy.safeShareName(name))
        val prepared = withContext(Dispatchers.IO) { directory.exists() || directory.mkdirs() }
        if (!prepared) {
            return DownloadedPreview(file, 0, FilePreviewFailure.CACHE)
        }
        var offset = 0L
        var byteSize = 0L
        var output: java.io.OutputStream? = null
        try {
            output = withContext(Dispatchers.IO) { file.outputStream().buffered() }
            while (true) {
                if (!ownership.isCurrent(epoch) || ownership.current !== socket) {
                    throw IOException("preview connection changed")
                }
                val slice = socket.readFileSlice(sessionId, path, offset = offset)
                if (offset == 0L && slice.byteSize > FilePreviewPolicy.MAX_SOURCE_BYTES) {
                    withContext(Dispatchers.IO) { file.parentFile?.deleteRecursively() }
                    return DownloadedPreview(file, slice.byteSize, FilePreviewFailure.TOO_LARGE)
                }
                byteSize = slice.byteSize
                val bytes = slice.bytes()
                if (bytes.isEmpty() && !slice.eof) {
                    throw IOException("empty file slice")
                }
                if (offset + bytes.size > FilePreviewPolicy.MAX_SOURCE_BYTES) {
                    withContext(Dispatchers.IO) { file.parentFile?.deleteRecursively() }
                    return DownloadedPreview(file, byteSize, FilePreviewFailure.TOO_LARGE)
                }
                withContext(Dispatchers.IO) {
                    output!!.write(bytes)
                }
                offset += bytes.size
                if (slice.eof) break
            }
            withContext(Dispatchers.IO) { output?.close() }
            output = null
            return DownloadedPreview(file, byteSize)
        } catch (error: Throwable) {
            withContext(Dispatchers.IO) {
                runCatching { output?.close() }
                file.parentFile?.deleteRecursively()
            }
            throw error
        }
    }

    private fun pdfPageCount(file: File): Int? = runCatching {
        android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            android.graphics.pdf.PdfRenderer(descriptor).use { it.pageCount }
        }
    }.getOrNull()

    private fun renderPdfPage(file: File, pageIndex: Int): android.graphics.Bitmap? =
        android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            android.graphics.pdf.PdfRenderer(descriptor).use { renderer ->
                renderer.openPage(pageIndex).use { page ->
                    val basePixels = page.width.toLong() * page.height.toLong()
                    val scale = minOf(
                        2.0,
                        runCatching {
                            kotlin.math.sqrt(FilePreviewPolicy.MAX_PDF_PIXELS.toDouble() / basePixels.toDouble())
                        }.getOrDefault(1.0),
                    ).coerceAtLeast(0.1)
                    val width = (page.width * scale).toInt().coerceAtLeast(1)
                    val height = (page.height * scale).toInt().coerceAtLeast(1)
                    val bitmap = android.graphics.Bitmap.createBitmap(
                        width,
                        height,
                        android.graphics.Bitmap.Config.ARGB_8888,
                    )
                    bitmap.eraseColor(android.graphics.Color.WHITE)
                    page.render(bitmap, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmap
                }
            }
        }

    private fun createPreviewShareIntent(preview: FilePreviewUiState, source: File): Intent? = runCatching {
        val exportRoot = File(getApplication<Application>().cacheDir, "exports/shares")
        exportRoot.mkdirs()
        val directory = File(exportRoot, UUID.randomUUID().toString()).apply { mkdirs() }
        val copy = File(directory, FilePreviewPolicy.safeShareName(preview.name.ifBlank { preview.path }))
        source.copyTo(copy, overwrite = false)
        val uri = FileProvider.getUriForFile(
            getApplication(),
            "${BuildConfig.APPLICATION_ID}.fileprovider",
            copy,
        )
        val send = Intent(Intent.ACTION_SEND).apply {
            type = FilePreviewPolicy.mediaType(copy.name)
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(getApplication<Application>().contentResolver, copy.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        Intent.createChooser(send, getApplication<Application>().getString(R.string.file_preview_share)).apply {
            clipData = send.clipData
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }.getOrNull()

    /**
     * Copy one locally archived sent file under the one FileProvider export root
     * and return a chooser that opens it with the system's own viewer.
     *
     * The archived bytes stay in `filesDir/sent-media`; only a temporary export
     * copy (cleared with the other Cache/ exports) is shared. This path never
     * touches the host file-preview state or its preview history.
     */
    fun prepareSentMediaOpen(
        sessionId: String,
        bundleId: String,
        itemId: String,
        onReady: (Intent?) -> Unit,
    ) {
        viewModelScope.launch {
            val intent = withContext(Dispatchers.IO) {
                runCatching { createSentMediaOpenIntent(sessionId, bundleId, itemId) }.getOrNull()
            }
            onReady(intent)
        }
    }

    private fun createSentMediaOpenIntent(sessionId: String, bundleId: String, itemId: String): Intent? {
        if (sessionId.isEmpty()) return null
        val bundle = sentMediaStore.bundleById(bundleId) ?: return null
        if (bundle.sessionId != sessionId) return null
        val item = bundle.items.firstOrNull { it.id == itemId } ?: return null
        val lease = sentMediaStore.lease(bundle.id) ?: return null
        try {
            val source = sentMediaStore.itemFile(item, sessionId)
                ?: sentMediaStore.displayFile(item, sessionId)
                ?: return null
            if (!source.isFile) return null
            val app = getApplication<Application>()
            val exportRoot = File(app.cacheDir, "exports/sent-media")
            if (!exportRoot.isDirectory && !exportRoot.mkdirs() && !exportRoot.isDirectory) return null
            val directory = File(exportRoot, UUID.randomUUID().toString())
            if (!directory.mkdirs() && !directory.isDirectory) return null
            val copy = File(directory, FilePreviewPolicy.safeShareName(item.name.ifBlank { source.name }))
            source.copyTo(copy, overwrite = false)
            val uri = FileProvider.getUriForFile(
                app,
                "${BuildConfig.APPLICATION_ID}.fileprovider",
                copy,
            )
            val mediaType = item.mediaType
                .takeIf { it.isNotBlank() && it != "application/octet-stream" }
                ?: FilePreviewPolicy.mediaType(copy.name)
            val view = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mediaType)
                clipData = ClipData.newUri(app.contentResolver, copy.name, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            return Intent.createChooser(view, item.name).apply {
                clipData = view.clipData
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } finally {
            lease.close()
        }
    }

    // ── password reset, sign-in, invite ──────────────────────────────────────

    fun openPasswordReset() = account.openReset()

    fun closePasswordReset() = account.closeReset()

    fun startPasswordReset(email: String) = account.startReset(email)

    fun completePasswordReset(code: String, password: String) = account.completeReset(code, password)

    fun clearAccountError() = account.clearError()

    fun loginAccount(identifier: String, password: String) = account.login(identifier, password)

    fun registerAccount(username: String, email: String, password: String) =
        account.register(username, email, password)

    fun completeRegistration(code: String) = account.completeRegistration(code)

    fun cancelRegistration() = account.cancelRegistration()

    fun beginGitHubSignIn(link: Boolean = false) = account.beginGitHubSignIn(link)

    fun handleAuthUri(uri: String) = account.handleAuthUri(uri)

    fun redeemGitHubHandoff(handoff: String) = account.redeemHandoff(handoff)

    fun openRedeem() = account.openRedeem()

    fun closeRedeem() = account.closeRedeem()

    fun redeemInvite(code: String) = account.redeemInvite(code)

    fun logoutAccount() = account.logout()

    fun deleteAccount() = account.delete()

    /** Whether the account store has finished reading the stored session. */
    private fun sessionDecided(): Boolean =
        _state.value.account.phase != AccountPhase.IDLE &&
            _state.value.account.phase != AccountPhase.LOADING

    /**
     * What a changed account session means for the connection.
     *
     * Signing in redials with the new identity. Signing out is the gate closing: the
     * socket and the local kernel are stopped, because carrying either behind the
     * sign-in screen would be anonymous relay traffic — the exact thing the gate
     * exists to prevent. The host pairing is kept; signing back in redials it.
     */
    private fun onAccountIdentityChanged() {
        abortAgentSwitch()
        val session = _state.value.account.session
        if (session != null) {
            viewModelScope.launch {
                // A new account means a new namespace. Never adopt the previous
                // account's live socket or its visible host list.
                announcements.clear()
                surveys.close()
                clearAttachments()
                invalidateConnectionScope(unregisterPush = true, cancelVisibleScope = true)
                _state.update { it.withoutHostScope().copy(phase = Phase.CONNECTING) }
                val hosts = loadScopedHosts()
                val current = _state.value.host?.takeIf { host ->
                    hosts.any { it.storageKey == host.storageKey }
                }
                _state.update {
                    it.withoutHostScope().copy(
                        hosts = hosts,
                        host = current,
                        phase = if (current == null) Phase.UNPAIRED else Phase.CONNECTING,
                        selectedSessionId = null,
                        sessions = emptyList(),
                        groups = emptyList(),
                        titles = emptyMap(),
                        conversation = emptyList(),
                        turns = emptyList(),
                        stats = null,
                    )
                }
                if (current != null) connect(current)
            }
            return
        }
        viewModelScope.launch {
            if (_state.value.localAgentActive) leaveLocalAgent()
            invalidateConnectionScope(unregisterPush = true, cancelVisibleScope = true)
            liveTurn.hide()
            announcements.clear()
            clearAttachments()
            _state.update {
                it.withoutHostScope().copy(
                    phase = Phase.UNPAIRED,
                    problem = null,
                    host = null,
                    hosts = emptyList(),
                    selectedSessionId = null,
                    sessions = emptyList(),
                    conversation = emptyList(),
                    turns = emptyList(),
                    stats = null,
                )
            }
            composerInput.open(null)
        }
    }

    /** Open a URL, and say so when there is nothing to open it with. */
    private fun openBrowser(url: String): Boolean {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { getApplication<Application>().startActivity(intent) }.isSuccess
    }

    /** Redeem a scanned or typed pairing code. */
    fun pair(target: PairingTarget, deviceName: String) {
        // A pairing code is a credential for the relay; redeeming it before signing in
        // would make the first metered traffic anonymous, which is the one thing the
        // account gate exists to prevent. A deep link that arrives on the gate is
        // therefore ignored rather than queued -- the operator can scan again after
        // signing in.
        val selection = _state.value.serverSelection
        if (!selection.isSelfHosted && _state.value.account.session == null) {
            note("pairing ignored: sign in first")
            return
        }
        if (selection.isSelfHosted) {
            val configured = selection.normalizedOrigin
            val offered = target.baseUrl?.let(ServerScope::origin)
            if (configured == null || offered != configured) {
                _state.update {
                    it.copy(
                        phase = Phase.FAILED,
                        problem = "This pairing code belongs to a different relay. Choose that server in Settings first.",
                    )
                }
                return
            }
        }
        val accountId = _state.value.account.session?.profile?.id
        val generation = invalidateConnectionScope(unregisterPush = true)
        viewModelScope.launch {
            _state.update {
                it.withoutHostScope().copy(
                    phase = Phase.CONNECTING,
                    problem = null,
                    pairingStage = PairingStage.PAIRING,
                )
            }
            // Relay attempts carry the install's identity: pairing is the first
            // request a fresh install makes, and the one the relay meters. A
            // direct attempt gets none of this -- see PairingClient.
            val client = PairingClient(
                appVersion = appVersion,
                relayHeaders = if (selection.isSelfHosted) {
                    emptyMap()
                } else {
                    AccountIdentity.headers(
                        installId = accounts.installId,
                        token = _state.value.account.session?.token,
                        relayBaseUrl = target.baseUrl,
                        accountBaseUrl = BuildConfig.ACCOUNT_BASE_URL,
                    )
                },
            )
            try {
                // The QR carries a direct address and a relay; a phone that cannot
                // reach the first must still be able to pair through the second.
                val outcome = client.pairWithFallback(
                    code = target.code,
                    deviceName = deviceName.ifBlank { "Android" },
                    deviceModel = deviceModel,
                    authority = target.authority,
                    baseUrl = target.baseUrl,
                )
                if (ownership.currentEpoch != generation ||
                    _state.value.serverSelection != selection ||
                    _state.value.account.session?.profile?.id != accountId
                ) {
                    return@launch
                }
                val serverScope = selection.scope(accountId)
                val existing = ServerScope.manualPairing(
                    hosts = credentials.loadAll(),
                    serverScope = serverScope,
                    hostId = outcome.host.hostId,
                    deviceId = outcome.host.deviceId,
                )
                val paired = outcome.host.copy(
                    serverScope = serverScope,
                    pairedAtMillis = existing?.pairedAtMillis ?: outcome.host.pairedAtMillis,
                    pairingId = existing?.pairingId ?: UUID.randomUUID().toString(),
                    label = existing?.label ?: outcome.host.label,
                )
                note("paired over ${outcome.route.label}")
                credentials.save(paired)
                if (ownership.currentEpoch != generation ||
                    _state.value.serverSelection != selection ||
                    _state.value.account.session?.profile?.id != accountId
                ) {
                    return@launch
                }
                val hosts = loadScopedHosts()
                clearAttachments()
                _state.update {
                    it.withoutHostScope().copy(
                        hosts = hosts,
                        host = paired,
                        phase = Phase.CONNECTING,
                        pendingNameHostId = paired.hostId,
                        pairingStage = PairingStage.SYNCING,
                    )
                }
                // Start on the route that just answered, so the first connect does
                // not spend the other route's timeout before it.
                connect(paired, preferred = outcome.route, warm = true)
            } catch (error: Throwable) {
                // One line per route: "pairing failed" and "the relay refused the
                // code" are the same screen and different problems.
                if (error is PairingFailure) error.lines().forEach { note("pair route $it") }
                if (ownership.currentEpoch != generation ||
                    _state.value.serverSelection != selection ||
                    _state.value.account.session?.profile?.id != accountId
                ) {
                    return@launch
                }
                val cause = (error as? PairingFailure)?.finalError ?: error
                _state.update {
                    it.copy(
                        phase = Phase.FAILED,
                        problem = messageOf(cause, target.authority ?: target.baseUrl),
                        pairingStage = null,
                        syncProgress = null,
                    )
                }
            }
        }
    }

    private val routes = RouteRace(
        scope = viewModelScope,
        note = ::note,
        weight = { error, endpoint ->
            me.shirazu.mizar.kit.Diagnoses.weight(
                me.shirazu.mizar.kit.Diagnoses.of(
                    error,
                    addressOf(endpoint),
                    throughRelay = endpoint is MizarConnection.Endpoint.Relay,
                ),
            )
        },
    )

    /**
     * Invalidate every old dial and publication before closing its owner.
     *
     * Account/server/host transitions must not wait for a relay call. When requested,
     * `push.unregister` gets a short best-effort window on the detached socket and the
     * socket is closed in `finally` either way.
     */
    private fun invalidateConnectionScope(
        unregisterPush: Boolean,
        cancelReconnect: Boolean = true,
        cancelVisibleScope: Boolean = false,
    ): Int {
        if (cancelReconnect) reconnect.cancel()
        if (unregisterPush) {
            val identities = if (cancelVisibleScope) {
                _state.value.hosts + listOfNotNull(_state.value.host)
            } else {
                listOfNotNull(_state.value.host)
            }
            identities
                .distinctBy { it.storageKey }
                .forEach { host ->
                    AndroidPushNotifications.cancelScope(getApplication(), host.pushIdentity())
                }
        }
        val previous = ownership.current
        val generation = ownership.invalidate()
        stopWatchers()
        modelCatalogJob?.cancel()
        modelCatalogJob = null
        permissionCatalogJob?.cancel()
        permissionCatalogJob = null
        ownership.release(previous)
        hostTools.onDisconnected()
        gitDetail.onDisconnected()
        clearBackgroundTasks(clearCache = true)
        if (previous != null) {
            if (unregisterPush) {
                viewModelScope.launch {
                    try {
                        withTimeoutOrNull(3_000L) {
                            runCatching { previous.call<AcceptanceResult>("push.unregister") }
                        }
                    } finally {
                        previous.disconnect()
                    }
                }
            } else {
                viewModelScope.launch { previous.disconnect() }
            }
        }
        return generation
    }

    private fun hostBelongsCurrentScope(host: PairedHost): Boolean = ServerScope.currentHosts(
        hosts = listOf(host),
        selection = _state.value.serverSelection,
        accountId = _state.value.account.session?.profile?.id,
    ).size == 1

    private suspend fun connect(
        host: PairedHost,
        preferred: PairingRoute? = null,
        warm: Boolean = false,
        engine: AgentEngine? = null,
        surface: AgentSurface? = null,
        awaitDirectory: Boolean = false,
        restoreIndex: Boolean = true,
    ): Boolean {
        // A dial is for a computer. While the phone's own kernel is the host, a
        // reconnect that was already in flight must not take the screen back to the
        // computer the operator left; leaving local mode goes through
        // leaveLocalAgent(), which clears the flag before calling this.
        if (_state.value.localAgentActive) return false
        // The account is a hard gate. Nothing may dial the relay as an anonymous
        // client, so every dial path (launch, reconnect, LAN switch, identity change)
        // asks this one question. The account store's own load decides; a phone whose
        // session is still being read is not "signed out", it is "not decided yet".
        if (!isSelfHosted && (!sessionDecided() || _state.value.account.session == null)) return false
        val generation = invalidateConnectionScope(
            unregisterPush = false,
            cancelReconnect = false,
        )
        if (_state.value.host?.storageKey != host.storageKey) {
            clearAttachments()
            _state.update {
                it.withoutHostScope().copy(host = host, phase = Phase.CONNECTING)
            }
        }

        if (hostCacheScope != host.storageKey) {
            hostCacheScope = host.storageKey
            hostSessionRows = emptyList()
            engineSessionRows = emptyList()
            sessionSources = emptyMap()
            directoryReady = false
            _state.update {
                it.copy(
                    sessions = emptyList(),
                    titles = emptyMap(),
                    workspacePaths = emptySet(),
                    workspaces = emptyList(),
                    groups = emptyList(),
                    selectedSessionId = null,
                    selectedSessionArchived = false,
                    conversation = emptyList(),
                    turns = emptyList(),
                    stats = null,
                )
            }
        }
        // The stored list first: a phone with no network still shows what it knows.
        // An engine change deliberately skips this: the old index was the previous
        // engine's directory and must not flash under the new scope. Prefer the
        // selected target's cached directory; a host-wide legacy index is only
        // trusted for DSH and is filtered so another engine's rows never leak.
        if (restoreIndex) {
            val target = effectiveTarget()
            val directory = loadCachedAgentDirectory(host, target)
            if (directory != null) {
                index.apply(
                    SessionIndex(
                        hostId = host.hostId,
                        storageKey = host.storageKey,
                        sessions = directory.sessions,
                        titles = directory.titles,
                        workspacePaths = directory.workspacePaths,
                    ),
                )
                if (engineSessionRows.isEmpty()) {
                    engineSessionRows = directory.sessions
                    sessionSources = emptyMap()
                }
                hostSessionRows = _state.value.sessions
            } else if (target.engine == AgentEngine.DSH) {
                index.restore(host.storageKey)
                val filtered = AgentScoping.sessions(_state.value.sessions, AgentEngine.DSH)
                if (filtered.size != _state.value.sessions.size) {
                    _state.update { it.copy(sessions = filtered) }
                    index.regroup()
                }
                if (engineSessionRows.isEmpty()) {
                    engineSessionRows = filtered
                    sessionSources = emptyMap()
                }
                hostSessionRows = filtered
            } else {
                hostSessionRows = _state.value.sessions
            }
        }
        val helloEngine = engine ?: currentEngineChoice()
        val expectedSurface = surface ?: currentSurfaceChoice()
        // The route that just answered goes first; the other stays behind it.
        val endpoints = when (preferred) {
            is PairingRoute.Relay -> host.endpoints.sortedBy { it !is MizarConnection.Endpoint.Relay }
            is PairingRoute.Direct -> host.endpoints.sortedBy { it !is MizarConnection.Endpoint.Direct }
            null -> host.endpoints
        }
        // Every route is dialled at once, the first to answer wins and the rest are
        // cancelled; which failure to report when none answers is decided by weight,
        // not by who failed last. All of that lives in RouteRace.
        return when (val outcome = routes.race(endpoints) { endpoint -> dial(host, endpoint, helloEngine) }) {
            is RouteOutcome.Won ->
                adoptConnection(
                    host = host,
                    endpoint = outcome.endpoint,
                    candidate = outcome.value.first,
                    welcome = outcome.value.second,
                    warm = warm,
                    generation = generation,
                    expectedEngine = helloEngine,
                    surfaceOverride = expectedSurface,
                    awaitDirectory = awaitDirectory,
                )

            is RouteOutcome.Lost -> {
                val address = host.authority ?: host.baseUrl
                pendingDelegation = null
                ownership.recordFailure(
                    outcome.failure,
                    outcome.endpoint ?: host.endpoints.lastOrNull(),
                )
                _state.update {
                    it.copy(
                        phase = Phase.FAILED,
                        problem = messageOf(
                            outcome.failure ?: IOException("no address answered"),
                            address,
                            throughRelay = ownership.lastEndpoint is MizarConnection.Endpoint.Relay,
                        ),
                        needsPairing = outcome.failure?.isRepairNeeded() == true,
                        pairingStage = null,
                    )
                }
                publishLinkFailure()
                false
            }
        }
    }

    private suspend fun pullStash(host: PairedHost) {
        val known = hostSessionRows.mapTo(HashSet()) { it.sessionId }
        val result = stash.pull(host, known) ?: return
        when (result.deferred) {
            StashDeferredReason.CREDENTIAL_UNAVAILABLE ->
                note("stash: current pairing credential is unavailable; relay letters kept")

            StashDeferredReason.CRYPTO_UNAVAILABLE ->
                note("stash: ChaCha20-Poly1305 provider unavailable; capability was withheld")

            StashDeferredReason.PERSISTENCE_FAILURE ->
                note("stash: local commit failed; relay letters kept for retry")

            StashDeferredReason.NETWORK_TEMPORARY -> Unit
            null -> Unit
        }
        result.state?.let { state -> publishStashState(host.storageKey, state) }
        val selected = _state.value.selectedSessionId
        if (selected != null && _state.value.host?.storageKey == host.storageKey) {
            conversation.applyStashRestore(selected)
        }
    }

    private fun publishStashState(storageKey: String, state: StashCacheState) {
        if (_state.value.host?.storageKey != storageKey) return
        val rows = hostSessionRows.ifEmpty { _state.value.sessions }
        val inferredTitles = StashCache.overlays(state).associate { it.sessionId to it.title }
        _state.update {
            it.copy(
                sessions = StashCache.mergedSessions(rows, state),
                titles = it.titles + inferredTitles,
            )
        }
        index.regroup()
    }

    /**
     * One route's attempt: build the connection, complete the handshake.
     *
     * Disconnects its own candidate when the attempt fails or when the race is lost
     * mid-handshake, so a route that was cancelled after another one won does not
     * leave a socket open behind the connection the app is actually using.
     */
    private suspend fun dial(
        host: PairedHost,
        endpoint: MizarConnection.Endpoint,
        engine: AgentEngine?,
    ): Pair<MizarConnection, ServerFrame.Welcome> {
        val identityHeaders = if (isSelfHosted) {
            emptyMap()
        } else {
            AccountIdentity.headers(
                installId = accounts.installId,
                token = _state.value.account.session?.token,
                relayBaseUrl = host.baseUrl,
                accountBaseUrl = BuildConfig.ACCOUNT_BASE_URL,
            )
        }
        val candidate = MizarConnection(
            host.configurationFor(
                endpoint,
                appVersion,
                deviceModel,
                identityHeaders,
                // The agent scope travels in the hello frame: a socket cannot change
                // which agent it is bound to after the handshake.
                engine = engine?.wireName,
                locale = me.shirazu.mizar.kit.MizarClientLocale.wireCode(
                    java.util.Locale.getDefault().toLanguageTag(),
                ),
            ),
            traffic,
        )
        try {
            val welcome = candidate.connect()
            if (!kotlinx.coroutines.currentCoroutineContext().isActive) {
                candidate.disconnect()
                throw kotlinx.coroutines.CancellationException("another route answered first")
            }
            return candidate to welcome
        } catch (error: Throwable) {
            candidate.disconnect()
            throw error
        }
    }

    /**
     * Take the route that answered: state, watchers, the first page, push.
     *
     * Split out of [connect] because the race decides *which* route, and everything
     * here is the same whichever one it was.
     */
    private suspend fun adoptConnection(
        host: PairedHost,
        endpoint: MizarConnection.Endpoint,
        candidate: MizarConnection,
        welcome: ServerFrame.Welcome,
        warm: Boolean,
        generation: Int,
        requireScope: Boolean = true,
        expectedEngine: AgentEngine? = null,
        surfaceOverride: AgentSurface? = null,
        awaitDirectory: Boolean = false,
    ): Boolean {
        if (!ownership.isCurrent(generation) ||
            (requireScope && (
                !hostBelongsCurrentScope(host) ||
                    _state.value.host?.storageKey != host.storageKey
                ))
        ) {
            candidate.disconnect()
            return false
        }
        val boundHost = if (host.accountDesktopId != null) {
            if (welcome.hostId.isBlank() || welcome.deviceId.isNullOrBlank()) {
                candidate.disconnect()
                note("account desktop refused: welcome did not identify a host and device")
                return false
            }
            host.copy(hostId = welcome.hostId, deviceId = welcome.deviceId)
        } else {
            host
        }
        if (requireScope && !hostBelongsCurrentScope(boundHost)) {
            candidate.disconnect()
            return false
        }
        val expected = if (requireScope) expectedEngine ?: currentEngineChoice() else null
        // `host.info` is the authority for the engine catalog and the reported scope.
        // Read it before the connection becomes live: a host that names another agent
        // than the one selected is a wrong-scope connection and must not be adopted.
        val info: HostInfo? = if (requireScope) {
            try {
                candidate.call<HostInfo>("host.info", timeoutMillis = SCOPE_INFO_TIMEOUT_MILLIS)
            } catch (cancelled: CancellationException) {
                candidate.disconnect()
                throw cancelled
            } catch (_: Throwable) {
                null
            }
        } else {
            null
        }
        if (requireScope && expected != null) {
            val welcomeReported = welcome.engine
            val welcomeCheck = welcomeReported?.let { AgentSwitchPolicy.confirmation(expected, it) }
            val infoReported = info?.engine
            val infoCheck = info?.let { AgentSwitchPolicy.confirmation(expected, it.engine) }
            val rejected = (welcomeCheck != null && !AgentSwitchPolicy.accepts(welcomeCheck)) ||
                (infoCheck != null && !AgentSwitchPolicy.accepts(infoCheck))
            if (rejected) {
                candidate.disconnect()
                val reported = infoReported ?: welcomeReported
                val message = scopeMismatchText(expected, reported)
                note("scope rejected: expected ${expected.wireName}, got ${reported ?: "none"}")
                ownership.recordFailure(IllegalStateException(message), endpoint)
                _state.update {
                    it.copy(
                        phase = Phase.FAILED,
                        problem = message,
                        needsPairing = false,
                        pairingStage = null,
                        reconnecting = false,
                    )
                }
                return false
            }
        }
        val previousServed = _state.value.agentCatalog.served
        val (catalog, actualEngine) = if (requireScope) {
            buildAgentCatalog(info, welcome, expected, surfaceOverride, previousServed)
        } else {
            _state.value.agentCatalog to null
        }
        val hosts = if (requireScope) {
            credentials.save(boundHost)
            loadScopedHosts().filterNot { it.storageKey == boundHost.storageKey } + boundHost
        } else {
            _state.value.hosts
        }
        val plan = AdoptionPlan.of(
            warm = warm,
            relayed = endpoint !is MizarConnection.Endpoint.Direct,
            localNetworkFirst = _state.value.localNetworkFirst,
        )
        // The order is the point: the socket is live before anything reads it, the screen
        // is told before the index is read, and push is last because it is the only step
        // that waits on the account.
        if (!becomeLive(boundHost, endpoint, candidate, welcome, plan, generation, requireScope, catalog)) {
            candidate.disconnect()
            return false
        }
        if (requireScope) {
            val scopedEngine = actualEngine ?: expected
            if (scopedEngine != null) {
                activity.setAgentEngine(scopedEngine)
                val stored = AgentSwitchPolicy.storedSurface(
                    scopedEngine,
                    AgentSwitchPolicy.normalized(
                        AgentTarget.forConnection(scopedEngine, surfaceOverride ?: currentSurfaceChoice()),
                    ).surface,
                )
                activity.setAgentSurface(stored)
            }
            browsingOfflineAgent = false
            if (actualEngine != null) lastOnlineEngine = actualEngine
            directoryReady = false
        }
        _state.update { it.copy(hosts = hosts.sortedBy(PairedHost::pairedAtMillis)) }
        if (requireScope) {
            runCatching { stash.restore(boundHost) }.getOrNull()?.let { state ->
                publishStashState(boundHost.storageKey, state)
            }
            viewModelScope.launch { pullStash(boundHost) }
        }
        // The notice says who we are talking to and how far away it is; the distance
        // arrives with the first poll, a second from now.
        publishLinkNotice(linkConnectedText(boundHost, _state.value.latencyMillis))
        startWatchers(candidate)
        startStateChannel(candidate)
        watchConnection(candidate, boundHost)
        note("connected to $endpoint")
        // Usage history is best effort: an older host answers NOT_IMPLEMENTED and the
        // section hides rather than drawing zeroes. The agent catalog already arrived
        // with the scope check above.
        viewModelScope.launch { loadUsageOverview(force = true) }
        // The host can be reconfigured while the phone is away, and a fresh socket is the
        // one moment it is worth asking again: a cached catalog would offer a model the
        // computer no longer has.
        loadCatalogs(force = true)
        val directoryLoaded = when {
            plan.warmsTheIndex -> warmTheIndex()
            awaitDirectory -> {
                val loaded = refreshSessionsNow()
                if (loaded) lastRefreshAt = System.currentTimeMillis()
                loaded
            }
            else -> {
                refreshSessions()
                true
            }
        }
        if (!isSelfHosted) registerPush(candidate)
        // A relay socket is the fallback, not the goal: when the operator asked for
        // LAN-first, look for the computer's own addresses now that a socket exists to
        // ask `host.info` over.
        if (plan.looksForLan) maybeSwitchToLan(host, candidate, welcome)
        // A paid account's tunnel belongs on the account relay, and the host has no
        // account identity: the phone is the only side that knows the plan. Skipped by
        // hosts that predate relay tiers.
        if (!isSelfHosted && plan.syncsRelayTier) {
            viewModelScope.launch { syncRelayTier(candidate) }
        }
        return if (awaitDirectory) directoryLoaded else true
    }

    /** Make the new socket the live one, and put the screen where the plan says. */
    private fun becomeLive(
        host: PairedHost,
        endpoint: MizarConnection.Endpoint,
        candidate: MizarConnection,
        welcome: ServerFrame.Welcome,
        plan: AdoptionPlan,
        generation: Int,
        requireScope: Boolean,
        catalog: AgentCatalog,
    ): Boolean {
        if (!ownership.isCurrent(generation) ||
            (requireScope && (
                !hostBelongsCurrentScope(host) ||
                    _state.value.host?.storageKey != host.storageKey
                ))
        ) {
            return false
        }
        ownership.adopt(candidate)
        _state.update {
            val clearOfflineReadOnly = it.offlineBrowser &&
                it.selectedSessionArchived &&
                !selectedSessionArchivedRequested
            it.copy(
                host = host,
                phase = plan.phase,
                welcome = welcome,
                problem = null,
                needsPairing = false,
                pairingStage = plan.pairingStage,
                offlineBrowser = false,
                selectedSessionArchived = if (clearOfflineReadOnly) false else it.selectedSessionArchived,
                seenAt = activity.seenAt(host.storageKey),
                isLocalNetwork = endpoint is MizarConnection.Endpoint.Direct,
                connectedAtMillis = System.currentTimeMillis(),
                latencyHistory = emptyList(),
                agentCatalog = catalog,
            )
        }
        if (_state.value.localAgentActive) hostTools.onDisconnected() else hostTools.onConnected()
        return true
    }

    /**
     * The first page of a first pairing: the index, with progress on screen.
     *
     * `finally`: a host that goes away mid-warm must still land on the shell. Staying on
     * "reading sessions" for ever is the one failure mode of a progress screen.
     */
    private suspend fun warmTheIndex(): Boolean {
        var loaded = false
        try {
            loaded = refreshSessionsNow()
            index.warmTitles()
        } finally {
            _state.update {
                it.copy(
                    phase = Phase.READY,
                    pairingStage = null,
                    syncProgress = null,
                    syncEtaMillis = null,
                )
            }
        }
        return loaded
    }

    /**
     * What the notice says while the link is up: who, and how far away.
     *
     * The latency is omitted rather than guessed on the first frame; a "0 ms" that is
     * really "not measured yet" is the kind of detail that makes a monitor untrustworthy.
     */
    private fun linkConnectedText(host: PairedHost, latencyMillis: Long?): String {
        val context = getApplication<Application>()
        val name = host.displayName
        return if (latencyMillis == null) {
            context.getString(R.string.link_connected, name)
        } else {
            context.getString(R.string.link_connected_latency, name, latencyMillis)
        }
    }

    /**
     * Which half of the link is down.
     *
     * The relay answers with a status when it is up and something behind it is not:
     * 404/410 is "that room has no tunnel", which is the computer being offline rather
     * than the server. Everything else -- a timeout, a refused connection, 429 or a
     * 5xx from the relay itself -- is the server's side of the trip not answering. A
     * direct endpoint has no server in the middle: if it fails, the host is offline.
     */
    private fun publishLinkFailure() {
        val context = getApplication<Application>()
        val endpoint = ownership.lastEndpoint
        val status = (ownership.lastFailure as? me.shirazu.mizar.kit.UpgradeRefused)?.status
        val text = when {
            endpoint is MizarConnection.Endpoint.Direct -> context.getString(R.string.link_host_offline)
            status == 404 || status == 410 -> context.getString(R.string.link_host_offline)
            else -> context.getString(R.string.link_server_unresponsive)
        }
        publishLinkNotice(text)
    }

    /** Write the notice once; the same sentence twice in a row is not news. */
    private fun publishLinkNotice(text: String) {
        if (text == lastLinkNotice) return
        lastLinkNotice = text
        ConnectionService.update(getApplication(), text)
        note("link notice: $text")
    }

    /**
     * Remember the round trip, and say it in the notice when it is news.
     *
     * A few milliseconds of jitter is not news: the notice is a monitor, not a
     * speedometer, so it is rewritten only when the number has moved by something a
     * person would notice, or when it was never measured before.
     */
    private fun recordLatency(millis: Long) {
        val rounded = millis.coerceIn(1, 9_999)
        val previous = _state.value.latencyMillis
        _state.update {
            it.copy(
                latencyMillis = rounded,
                latencyHistory = (it.latencyHistory + rounded).takeLast(30),
            )
        }
        val host = _state.value.host ?: return
        if (previous == null || kotlin.math.abs(rounded - previous) >= LATENCY_NOTICE_STEP_MILLIS) {
            publishLinkNotice(linkConnectedText(host, rounded))
        }
    }

    /**
     * Notice when the live connection dies, and reconnect.
     *
     * The connection layer already reports a close — `closeSocket` ends on
     * `State.Failed` — but nothing in this app ever watched that state. So a dropped
     * socket left the app looking connected: sessions still listed, every poll failing
     * silently, no error anywhere, and no way back except relaunching the app. That is
     * exactly what a host restart used to do to the phone.
     */
    /** Notice a close the connection layer already reports, and act on the live one only. */
    private fun watchConnection(socket: MizarConnection, host: PairedHost) {
        monitor.watchConnection(
            socket = SocketMonitor(socket),
            // A replaced socket failing later is old news, and two loops would fight.
            isLive = { ownership.owns(socket) },
            onFailed = { message ->
                hostTools.onDisconnected()
                gitDetail.onDisconnected()
                clearBackgroundTasks(clearCache = true)
                beginReconnect(host, message)
            },
        )
    }

    // ── reconnecting ────────────────────────────────────────────────────────
    //
    // The loop lives in ReconnectCoordinator: it never gives up, it waits before
    // showing the banner, and it stops when the credential is refused. What stays here
    // is the dialling it asks for and the two things that follow a success.

    private val reconnect = ReconnectCoordinator(
        store = store,
        scope = viewModelScope,
        strings = strings,
        note = ::note,
        stopWatchers = ::stopWatchers,
        redial = { host -> connect(host) },
        afterReconnected = ::refreshAfterReconnect,
        announcePresence = { setPresence(foreground) },
        publishNotice = ::publishLinkNotice,
        connected = { ownership.current != null },
    )

    /** Retry a dropped connection; the loop and its rules live in the domain. */
    private fun beginReconnect(host: PairedHost, reason: String) {
        // The local kernel is not redialled: its synthetic host cannot be reached by
        // an ordinary dial, and the product promise is foreground-only. A reconnect
        // that slipped through here would also silently swap the screen back to the
        // computer the operator just left.
        if (_state.value.localAgentActive) {
            onLocalKernelLost(reason)
            return
        }
        reconnect.begin(host, reason)
    }

    // ── notifications ───────────────────────────────────────────────────────
    //
    // The rules live in NotificationCoordinator: a transition is what counts, only in
    // the background, and quiet hours never silence a blocked agent. What stays here
    // is the wiring: the transcript tail a notice describes itself from, and the one
    // call that actually posts.

    private val notifier = NotificationCoordinator(
        store = store,
        baseline = object : me.shirazu.dshmizar.domain.RunningBaseline {
            private fun key(): String? = _state.value.host?.storageKey

            override fun runningSession(hostId: String, sessionId: String): Boolean =
                key()?.let { activity.runningSession(it, sessionId) } == true

            override fun setRunningSession(hostId: String, sessionId: String, running: Boolean) {
                key()?.let { activity.setRunningSession(it, sessionId, running) }
            }
        },
        text = strings,
        note = ::note,
        quietHours = { activity.quietHours() },
        hourOfDay = { java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY) },
        isForeground = { foreground },
        tail = { sessionId ->
            ownership.current?.let { socket ->
                runCatching {
                    socket.call<SessionMessagesResult>(
                        "session.messages",
                        payload(*pageAddress(sessionId), "maxMessages" to me.shirazu.mizar.kit.jsonInt(12)),
                    )
                }.getOrNull()
            }
        },
        postNotice = { title, body, sessionId, finished ->
            val app = getApplication<Application>()
            runCatching {
                // Its own range: a completion must not replace a waiting card.
                if (finished) {
                    Notifications.show(
                        app,
                        title,
                        body,
                        sessionId,
                        baseId = me.shirazu.dshmizar.push.Notifications.FINISHED_NOTIFICATION_BASE,
                    )
                } else {
                    Notifications.show(app, title, body, sessionId)
                }
            }.getOrDefault(false)
        },
    )

    /** Notify the sessions whose turn just ended, while the operator is elsewhere. */
    private suspend fun announceFinishedTurns(rows: List<SessionRow>) = notifier.announceFinished(rows)

    /** Try the stored host again, patiently. */
    fun retry() {
        reconnect.cancel()
        val host = _state.value.host
        if (host == null) {
            start()
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(phase = Phase.CONNECTING, problem = null, offlineBrowser = false) }
            connect(host)
        }
    }

    /**
     * Read the sessions the phone already knows while the host is away.
     *
     * The session list and the transcript cache are on disk; an unreachable computer
     * is not a reason to make them unreadable. Sending still fails, which is what the
     * shell's own error surfaces say.
     */
    fun browseOffline() {
        _state.update { it.copy(offlineBrowser = true) }
    }

    /**
     * Read the delegated children's own names, once per child.
     *
     * The session list carries the children but not their titles; iOS shows the
     * title from the child's usage frame, else its first prompt. Same sources here,
     * read only when the board is opened -- the app deliberately never syncs
     * subagent pages in bulk.
     */
    fun loadSubagentTitles() {
        val selected = _state.value.selectedSessionId ?: return
        if (_state.value.subagentLoading) return
        val children = _state.value.sessions.filter {
            it.isSubagent && it.parentSessionId == selected
        }
        val pending = children.map { it.sessionId }.filterNot { it in _state.value.subagentTitles }.take(20)
        if (pending.isEmpty()) return
        val socket = ownership.current ?: return
        _state.update { it.copy(subagentLoading = true) }
        viewModelScope.launch {
            try {
                for (childId in pending) {
                    val title = readSubagentTitle(socket, childId)
                    if (title != null) {
                        _state.update { it.copy(subagentTitles = it.subagentTitles + (childId to title)) }
                    }
                }
            } finally {
                _state.update { it.copy(subagentLoading = false) }
            }
        }
    }

    /** The child's usage-frame title, else the first line of its first prompt. */
    private suspend fun readSubagentTitle(socket: MizarConnection, childId: String): String? {
        val fromStats = runCatching {
            socket.call<SessionStatsResult>("session.stats", sessionPayload(childId))
        }.getOrNull()?.stats?.title?.takeIf { it.isNotBlank() }
        if (fromStats != null) {
            note("subagent title $childId -> stats")
            return fromStats
        }
        val title = runCatching {
            // The tail of a short delegated session usually contains its whole log;
            // 200 records is the same page size the conversation asks for and enough
            // to reach the prompt the child was given.
            val page = socket.call<SessionMessagesResult>(
                "session.messages",
                payload(*pageAddress(childId), "maxMessages" to me.shirazu.mizar.kit.jsonInt(200)),
            )
            Conversation.items(page)
                .filterIsInstance<ConversationItem.Message>()
                .firstOrNull { it.role == ConversationItem.Role.USER }
                ?.text
                ?.lineSequence()
                ?.map { it.trim() }
                ?.firstOrNull { it.isNotEmpty() }
                ?.take(80)
        }.getOrNull()
        note("subagent title $childId -> ${title ?: "miss"}")
        return title
    }

    /**
     * Open another Mac that is already paired.
     *
     * The session list and the open conversation are cleared first: they belong to
     * the previous host, and leaving them on screen while the new one connects shows
     * one machine's conversations under another machine's name.
     */
    fun openHost(hostId: String) {
        openHostInternal(hostId, pending = null)
    }

    private fun openHostInternal(hostId: String, pending: PendingDelegationSelection?) {
        abortAgentSwitch()
        pendingDelegation = pending
        gitDetail.clear()
        invalidateConnectionScope(unregisterPush = true)
        viewModelScope.launch {
            val host = credentials.loadAll().firstOrNull { it.storageKey == hostId }
            if (host == null) {
                pendingDelegation = null
                return@launch
            }
            _state.update {
                it.withoutHostScope().copy(
                    host = host,
                    phase = Phase.CONNECTING,
                )
            }
            composerInput.open(null)
            connect(host)
        }
    }

    // ── Remote delegation hops ──────────────────────────────────────────────

    /**
     * Follow a delegation target or a provenance return arrow.
     *
     * The hop decision is the pure [RemoteDelegationPortal.decide]; this method
     * only executes it: same host/engine selects directly, same host other engine
     * goes through [chooseAgent] and remembers the session to select after the
     * switch, another paired host switches host and then resumes the pending hop,
     * an offline host opens its cached transcript read-only when one exists, and
     * otherwise the current screen stays put with a transient notice.
     */
    fun openDelegation(endpoint: RemoteDelegationEndpoint) {
        if (endpoint.sessionId.isBlank()) {
            showDelegationNotice(string(R.string.integration_delegation_unavailable))
            return
        }
        val current = _state.value
        val currentHostId = current.host?.hostId
        val currentEngine = currentEngineWire()
        val endpointHostId = endpoint.hostId?.trim()?.takeIf { it.isNotEmpty() }
        val destinationHost = endpointHostId?.let { id ->
            current.hosts.firstOrNull {
                it.hostId == id || it.storageKey == id || it.accountDesktopId == id
            } ?: current.host?.takeIf {
                it.hostId == id || it.storageKey == id || it.accountDesktopId == id
            }
        }
        val sameHost = endpointHostId == null ||
            endpointHostId == currentHostId ||
            (destinationHost != null && current.host?.storageKey == destinationHost.storageKey)
        val hostOnline = if (sameHost) {
            ownership.current != null
        } else {
            destinationHost?.let(::hostOnlineForDelegation) == true
        }
        val cacheHost = destinationHost ?: if (endpointHostId == null) current.host else null
        val cacheRoot = File(getApplication<Application>().filesDir, "conversation-cache")
        val cacheAvailable = cacheHost != null &&
            cachedTranscriptFile(cacheRoot, cacheHost.storageKey, endpoint.sessionId).isFile
        val decision = RemoteDelegationPortal.decide(
            currentHostId = currentHostId,
            currentEngine = currentEngine,
            destination = endpoint,
            hostOnline = hostOnline,
            cacheAvailable = cacheAvailable,
        )
        when (decision) {
            is RemoteDelegationDecision.SelectSession -> {
                pendingDelegation = null
                _state.update { it.copy(delegationNotice = null) }
                val offline = ownership.current == null
                if (offline) {
                    // Offline: the cached transcript is read-only.
                    _state.update { it.copy(offlineBrowser = true) }
                }
                selectSession(
                    decision.sessionId,
                    archived = decision.archived || offline,
                )
            }

            is RemoteDelegationDecision.SwitchEngine -> {
                val target = DelegationRouting.agentTargetFor(decision.engine, effectiveTarget())
                if (target == null) {
                    showDelegationNotice(string(R.string.integration_delegation_engine_unavailable))
                    return
                }
                if (target == effectiveTarget()) {
                    pendingDelegation = null
                    _state.update { it.copy(delegationNotice = null) }
                    selectSession(
                        decision.sessionId,
                        archived = decision.archived || ownership.current == null,
                    )
                    return
                }
                if (current.localAgentActive) {
                    showDelegationNotice(string(R.string.integration_delegation_engine_unavailable))
                    return
                }
                pendingDelegation = PendingDelegationSelection(
                    hostId = currentHostId,
                    engine = decision.engine,
                    sessionId = decision.sessionId,
                    archived = decision.archived,
                )
                chooseAgent(target)
            }

            is RemoteDelegationDecision.SwitchHost -> {
                val targetHost = destinationHost
                if (targetHost == null) {
                    showDelegationNotice(string(R.string.integration_delegation_host_unavailable))
                    return
                }
                if (DelegationRouting.agentTargetFor(decision.engine, null) == null) {
                    showDelegationNotice(string(R.string.integration_delegation_engine_unavailable))
                    return
                }
                openHostInternal(
                    targetHost.storageKey,
                    pending = PendingDelegationSelection(
                        hostId = targetHost.hostId,
                        engine = decision.engine,
                        sessionId = decision.sessionId,
                        archived = decision.archived,
                    ),
                )
            }

            is RemoteDelegationDecision.OpenOfflineCache -> openDelegationOfflineCache(
                hostId = decision.hostId,
                engine = decision.engine,
                sessionId = decision.sessionId,
                hostName = decision.hostName,
            )

            is RemoteDelegationDecision.StayOffline -> showDelegationNotice(
                RemoteDelegationPortal.offlineNotice(decision.hostName),
            )
        }
    }

    /** Follow the provenance card's return arrow back to the caller session. */
    fun returnFromDelegation(provenance: DelegationProvenance?) {
        if (provenance == null) return
        openDelegation(RemoteDelegationPortal.endpoint(provenance))
    }

    fun dismissDelegationNotice() {
        _state.update { if (it.delegationNotice == null) it else it.copy(delegationNotice = null) }
    }

    private fun showDelegationNotice(text: String) {
        _state.update { it.copy(delegationNotice = text) }
    }

    private fun currentEngineWire(): String {
        val state = _state.value
        return state.agentCatalog.current?.engine?.wireName
            ?: state.welcome?.engine?.takeIf { it.isNotBlank() }
            ?: effectiveTarget().engine.wireName
    }

    private fun hostOnlineForDelegation(host: PairedHost): Boolean {
        val desktops = _state.value.account.desktops
        if (desktops.isEmpty()) return true
        val desktop = desktops.firstOrNull {
            it.deviceId == host.accountDesktopId ||
                it.deviceId == host.hostId ||
                it.name == host.hostName
        }
        return desktop?.online ?: true
    }

    /**
     * Best-effort resume after a host connection or engine switch completes.
     * A failed switch clears the pending hop; a matching active host/engine selects
     * the remembered session; a host that just connected with the wrong engine
     * starts the switch next.
     */
    private fun resumePendingDelegation() {
        val pending = pendingDelegation ?: return
        val state = _state.value
        val hostId = state.host?.hostId
        val engine = currentEngineWire()
        if (!DelegationRouting.shouldSelectAfterSwitch(pending, hostId, engine)) {
            if (state.phase != Phase.READY) return
            val target = DelegationRouting.agentTargetFor(pending.engine, effectiveTarget())
            if (target == null) {
                pendingDelegation = null
                showDelegationNotice(string(R.string.integration_delegation_engine_unavailable))
                return
            }
            if (target != effectiveTarget() && agentSwitches.active == null) {
                chooseAgent(target)
            }
            return
        }
        val offline = ownership.current == null
        if (offline) {
            _state.update { it.copy(offlineBrowser = true) }
        }
        pendingDelegation = null
        selectSession(pending.sessionId, archived = pending.archived || offline)
    }

    private fun openDelegationOfflineCache(
        hostId: String,
        engine: String,
        sessionId: String,
        hostName: String,
    ) {
        viewModelScope.launch {
            val current = _state.value
            val host = current.hosts.firstOrNull {
                it.hostId == hostId || it.storageKey == hostId || it.accountDesktopId == hostId
            } ?: current.host?.takeIf {
                it.hostId == hostId || it.storageKey == hostId || it.accountDesktopId == hostId
            } ?: loadScopedHosts().firstOrNull {
                it.hostId == hostId || it.storageKey == hostId || it.accountDesktopId == hostId
            }
            if (host == null) {
                showDelegationNotice(string(R.string.integration_delegation_host_unavailable))
                return@launch
            }
            val cacheRoot = File(getApplication<Application>().filesDir, "conversation-cache")
            if (!cachedTranscriptFile(cacheRoot, host.storageKey, sessionId).isFile) {
                showDelegationNotice(RemoteDelegationPortal.offlineNotice(hostName))
                return@launch
            }
            val targetEngine = AgentEngine.fromWire(engine)
                ?: AgentEngine.fromWire(currentEngineWire())
                ?: AgentEngine.DSH
            val target = DelegationRouting.agentTargetFor(engine, effectiveTarget())
                ?: AgentTarget.forConnection(targetEngine)
            abortAgentSwitch()
            reconnect.cancel()
            resetEngineScopedRuntime()
            invalidateConnectionScope(unregisterPush = false)
            activity.setAgentEngine(target.engine)
            activity.setAgentSurface(AgentSwitchPolicy.storedSurface(target.engine, target.surface))
            val directory = loadCachedAgentDirectory(host, target)
            val cachedRows = directory?.sessions.orEmpty().let { rows ->
                if (rows.any { it.sessionId == sessionId }) {
                    rows
                } else {
                    listOf(
                        SessionRow(
                            sessionId = sessionId,
                            updatedAt = 0.0,
                            running = false,
                            blank = false,
                            agentAvailable = false,
                        ),
                    ) + rows
                }
            }
            applyCachedDirectory(
                host = host,
                target = target,
                directory = AgentSwitchPolicy.CachedDirectory(
                    sessions = cachedRows,
                    titles = directory?.titles.orEmpty(),
                    workspacePaths = directory?.workspacePaths.orEmpty(),
                    workspaces = directory?.workspaces.orEmpty(),
                    hasDirectory = true,
                ),
                phase = Phase.FAILED,
                offlineBrowser = true,
            )
            browsingOfflineAgent = true
            selectSession(sessionId, archived = true)
            showDelegationNotice(RemoteDelegationPortal.offlineCacheNotice(hostName))
        }
    }

    /**
     * Give a paired computer a label of the operator's own, or take one away.
     * An empty label means "use the machine's own name" (`PairedHost.renamed`).
     */
    fun renameHost(hostId: String, label: String?) {
        viewModelScope.launch {
            val current = credentials.loadAll().firstOrNull { it.storageKey == hostId } ?: return@launch
            val renamed = current.renamed(to = label)
            credentials.save(renamed)
            val hosts = loadScopedHosts()
            _state.update {
                it.copy(
                    hosts = hosts,
                    host = if (it.host?.storageKey == hostId) renamed else it.host,
                    pendingNameHostId = if (it.pendingNameHostId == current.hostId) null else it.pendingNameHostId,
                )
            }
        }
    }

    /** The naming prompt was declined: naming is optional, and "skip" is final. */
    fun dismissNaming() {
        _state.update { it.copy(pendingNameHostId = null) }
    }

    /**
     * Go to the pairing screen without forgetting anything.
     *
     * The connection is dropped while pairing, because a code is redeemed by a phone
     * that is not yet a client of anything.
     */
    fun startPairing() {
        abortAgentSwitch()
        invalidateConnectionScope(unregisterPush = true)
        viewModelScope.launch {
            clearAttachments()
            hostTools.onDisconnected()
            _state.update {
                it.withoutHostScope()
            }
            composerInput.open(null)
        }
    }

    /** Forget one Mac, here and at the relay. */
    fun forget(hostId: String) {
        viewModelScope.launch {
            val target = credentials.loadAll().firstOrNull { it.storageKey == hostId }
            val wasOpen = _state.value.host?.storageKey == hostId
            if (wasOpen) abortAgentSwitch()
            if (wasOpen) {
                invalidateConnectionScope(unregisterPush = true)
            } else if (target != null) {
                AndroidPushNotifications.cancelScope(getApplication(), target.pushIdentity())
            }
            credentials.remove(hostId)
            indexStore.remove(hostId)
            AgentTarget.all.forEach { indexStore.remove(agentDirectoryKey(hostId, it)) }
            stash.remove(hostId)
            hostTools.forgetHost(hostId)
            val hosts = loadScopedHosts()
            if (wasOpen) {
                _state.update {
                    it.withoutHostScope().copy(
                        phase = if (hosts.isEmpty()) Phase.UNPAIRED else Phase.CONNECTING,
                        hosts = hosts,
                    )
                }
                composerInput.open(null)
                hosts.lastOrNull()?.let { connect(it) }
            } else {
                _state.update { it.copy(hosts = hosts) }
            }
        }
    }

    // ── sessions ────────────────────────────────────────────────────────────

    fun refreshSessions() {
        // A manual refresh is also a natural moment to look for the LAN again: the
        // operator pulled because something looked stale, often after moving onto the
        // same Wi-Fi as the computer.
        val host = _state.value.host
        val socket = ownership.current
        val welcome = _state.value.welcome
        if (host != null && socket != null && welcome != null) maybeSwitchToLan(host, socket, welcome)
        if (_state.value.refreshing) return
        _state.update { it.copy(refreshing = true) }
        viewModelScope.launch {
            try {
                refreshSessionsNow()
                lastRefreshAt = System.currentTimeMillis()
            } finally {
                _state.update { it.copy(refreshing = false) }
            }
        }
    }

    /** Read `session.list` while keeping each row's wire `source` for surface filtering. */
    private suspend fun fetchSessionDirectory(socket: MizarConnection): Pair<SessionListResult, Map<String, String>> {
        val raw = socket.request("session.list")
            ?: throw me.shirazu.mizar.kit.MizarError("EMPTY_RESULT", "session.list answered without a result")
        val list = WIRE_JSON.decodeFromJsonElement(SessionListResult.serializer(), raw)
        val sources = HashMap<String, String>()
        val items = (raw as? JsonObject)?.get("items") as? JsonArray
        if (items != null) {
            for (element in items) {
                val obj = element as? JsonObject ?: continue
                val id = obj["sessionId"]?.stringValue() ?: continue
                val source = obj["source"]?.stringValue() ?: continue
                if (source.isNotBlank()) sources[id] = source
            }
        }
        return list to sources
    }

    /**
     * Mock fixtures and older desktop snapshots use `<engine>-gui` / `<engine>-cli`
     * while the desktop protocol names GUI transcripts `<engine>_desktop` and omits
     * CLI's source. Normalise the documented legacy spellings before applying the
     * shared surface rule.
     */
    private fun normalizeWireSource(engine: AgentEngine, source: String?): String? = when (source) {
        "${engine.wireName}-gui" -> "${engine.wireName}_desktop"
        "${engine.wireName}-cli" -> null
        else -> source
    }

    private fun filterSessionsForScope(
        rows: List<SessionRow>,
        engine: AgentEngine?,
        surface: AgentSurface?,
        sources: Map<String, String>,
    ): List<SessionRow> {
        val engineScoped = if (engine == null) rows else AgentScoping.sessions(rows, engine)
        if (engine == null) return engineScoped
        val normalizedSurface = AgentSwitchPolicy.normalized(
            AgentTarget.forConnection(engine, surface),
        ).surface
        return engineScoped.filter { row ->
            AgentSwitchPolicy.surfaceMatches(
                engine,
                normalizedSurface,
                normalizeWireSource(engine, sources[row.sessionId]),
            )
        }
    }

    private fun agentDirectoryKey(storageKey: String, target: AgentTarget): String =
        "$storageKey.agent.${AgentSwitchPolicy.normalized(target).id}"

    private suspend fun persistEngineDirectory(
        host: PairedHost,
        target: AgentTarget,
        sessions: List<SessionRow>,
        titles: Map<String, String>,
        workspacePaths: List<String>,
    ) {
        val normalized = AgentSwitchPolicy.normalized(target)
        val ids = sessions.mapTo(HashSet()) { it.sessionId }
        runCatching {
            val storageKey = agentDirectoryKey(host.storageKey, normalized)
            val now = System.currentTimeMillis()
            val local = SessionIndex(
                hostId = host.hostId,
                storageKey = storageKey,
                sessions = sessions,
                titles = titles.filterKeys { it in ids },
                workspacePaths = workspacePaths.distinct(),
                updatedAtMillis = now,
            )
            // Let the shared directory snapshot own the normalized rows while the
            // shell preserves its agent-scoped storage key and epoch milliseconds.
            val persisted = DirectoryCore().let { directory ->
                directory.adoptIndex(local, now)
                directory.currentIndex(host.hostId, now)?.copy(
                    storageKey = storageKey,
                    updatedAtMillis = local.updatedAtMillis,
                ) ?: local
            }
            indexStore.save(persisted)
        }.onFailure { note("agent directory cache write failed: ${it.message}") }
    }

    private suspend fun refreshSessionsNow(): Boolean {
        val socket = ownership.current ?: return false
        val (list, sources) = try {
            fetchSessionDirectory(socket)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            _state.update { it.copy(problem = messageOf(error, addressOf())) }
            return false
        }

        // Best effort, and an empty answer is treated as no answer: a host that
        // genuinely has no workspaces is a host with no sessions, and clearing the
        // set here would empty the list it is used to filter.
        val workspaces = runCatching {
            socket.call<WorkspaceListResult>("workspace.list").items
        }.getOrNull()

        // A connection is scoped to one agent on a computer that fronts several:
        // the host's list may describe all of them, but this screen may only draw
        // the ones the open scope owns. A row naming no engine is kept -- an older
        // host, or a single-agent one, has no markers to filter on.
        val target = effectiveTarget()
        val engine = target.engine
        val engineScoped = AgentScoping.sessions(list.items, engine)
        val surface = AgentSwitchPolicy.normalized(
            AgentTarget.forConnection(engine, target.surface),
        ).surface
        val scoped = engineScoped.filter { row ->
            AgentSwitchPolicy.surfaceMatches(
                engine,
                surface,
                normalizeWireSource(engine, sources[row.sessionId]),
            )
        }
        val scopedWorkspaces = workspaces?.let { rows -> AgentScoping.workspaces(rows, engine) }
        engineSessionRows = engineScoped
        sessionSources = sources
        hostSessionRows = scoped
        val stashState = _state.value.host
            ?.let { host ->
                runCatching {
                    stash.pruneIndex(host, scoped.mapTo(HashSet()) { it.sessionId })
                }.getOrNull()
            }

        _state.update { current ->
            current.copy(
                sessions = stashState?.let { StashCache.mergedSessions(scoped, it) } ?: scoped,
                workspaces = if (scopedWorkspaces == null) current.workspaces else scopedWorkspaces,
                workspacePaths = if (scopedWorkspaces.isNullOrEmpty()) current.workspacePaths else scopedWorkspaces.map { it.path }.toSet(),
                problem = null,
            )
        }
        directoryReady = true
        index.regroup()
        index.persist()
        val host = _state.value.host
        if (host != null) {
            val current = _state.value
            persistEngineDirectory(
                host = host,
                target = target,
                sessions = scoped,
                titles = current.titles,
                workspacePaths = current.workspacePaths.toList(),
            )
        }
        // The host's list is the authority on whether the selected turn is still
        // running. If the open conversation still thinks it is, that copy is stale --
        // a host that does not broadcast `turn.settled` (an older plugin) would
        // otherwise leave the row running for ever.
        val selected = _state.value.selectedSessionId
        if (selected != null) {
            val rowRunning = list.items.firstOrNull { it.sessionId == selected }?.running == true
            val lastInFlight = _state.value.turns.lastOrNull()?.let { it.isRunning || it.isPending } == true
            if (!rowRunning && lastInFlight) {
                refreshConversationQuietly()
                refreshBackgroundTasks()
                gitDetail.refreshLoaded()
            }
            // The transcript becomes the settled turn's owner as soon as the host says
            // the turn is over; keeping the live copy too would draw the answer twice.
            if (!rowRunning) dropCaughtUpLiveTurn(selected)
        }
        announceFinishedTurns(list.items)
        liveTurn.sync(list.items)
        // A delegation hop that crossed hosts resumes before the last-session restore,
        // so the remembered last session cannot open on top of the delegated one.
        if (agentSwitches.active == null) resumePendingDelegation()
        // The screen opens on what was last read, once: after that the operator is in
        // control of where they are.
        index.restoreLastSession()
        prefetchRecentConversations(socket, scoped)
        return true
    }

    /**
     * Warm the cache for the next few sessions with one `session.sync` batch.
     *
     * Best effort by design: a host that predates the method is remembered for the
     * connection's lifetime, a failure is dropped (the on-demand read still works),
     * and the batch is bounded in sessions, messages and bytes so a metered relay is
     * not asked to carry a second copy of everything.
     */
    private fun prefetchRecentConversations(socket: MizarConnection, sessions: List<SessionRow>) {
        if (syncUnsupported) return
        val host = _state.value.host ?: return
        if (_state.value.localAgentActive) return
        val now = System.currentTimeMillis()
        if (now - prefetchedAtMillis < PREFETCH_INTERVAL_MILLIS) return
        if (prefetchJob?.isActive == true) return
        val candidates = ConversationPrefetch.candidates(sessions, _state.value.selectedSessionId)
        if (candidates.isEmpty()) return
        prefetchedAtMillis = now
        prefetchJob = viewModelScope.launch(Dispatchers.IO) {
            val requests = candidates.map { row ->
                val cached = runCatching { conversationCache.load(host.storageKey, row.sessionId) }.getOrNull()
                val needsRepair = cached?.needsSeqPrecisionRepair == true
                val lastSeq = if (needsRepair) null else cached?.messages?.records?.lastOrNull()?.let(::seqOf)
                // A cache that holds records covers up to its own write instant; claiming
                // the row's timestamp instead would ask "is my row newer than my row".
                SessionSyncRequest(
                    sessionId = row.sessionId,
                    cursor = lastSeq?.let { SessionMessagesCursor.After(it) } ?: SessionMessagesCursor.Empty,
                    updatedAt = if (lastSeq == null) null else cached?.updatedAtMillis?.toDouble(),
                    maxMessages = PREFETCH_MESSAGES,
                )
            }
            val outcome = runCatching {
                socket.syncSessions(requests, maxBytes = PREFETCH_MAX_BYTES, maxItems = requests.size)
            }.onFailure {
                // Prefetch is an optimisation: never let its failure look like a broken
                // connection, but keep one line so "why is the cache cold?" is answerable.
                note("prefetch failed: ${it.message}")
            }.getOrNull() ?: return@launch
            when (outcome) {
                SessionSyncOutcome.Unsupported -> {
                    syncUnsupported = true
                    note("prefetch: host predates session.sync")
                }

                is SessionSyncOutcome.Answered -> {
                    var warmed = 0
                    for (item in outcome.result.items) {
                        if (item.error != null || item.unchanged == true) continue
                        val page = item.messages ?: continue
                        if (!ownership.owns(socket)) return@launch
                        conversationCache.record(host.storageKey, item.sessionId, page)
                        warmed += 1
                    }
                    note("prefetch: warmed $warmed of ${requests.size} session(s)")
                }
            }
        }
    }

    /** The log position inside a cached record, wrapped or bare. */
    private fun seqOf(record: JsonElement): Long? {
        val obj = record as? JsonObject ?: return null
        val seq = (obj["event"] as? JsonObject)?.get("seq") ?: obj["seq"]
        return seq.longValue()
    }

    // ── catalog change bursts ───────────────────────────────────────────────
    //
    // A computer that is working creates, renames and settles sessions in bursts.
    // One `session.list` per event would be one round trip per event over a metered
    // relay, so many events become one read: 250 ms of quiet, and never more often
    // than once every two seconds.

    private var catalogRefreshJob: Job? = null
    private var catalogRefreshedAt = 0L

    private fun scheduleCatalogRefresh() {
        catalogRefreshJob?.cancel()
        catalogRefreshJob = viewModelScope.launch {
            delay(CATALOG_MERGE_MILLIS)
            val since = System.currentTimeMillis() - catalogRefreshedAt
            if (since in 0 until CATALOG_SILENCE_MILLIS) {
                delay(CATALOG_SILENCE_MILLIS - since)
            }
            runCatching { refreshSessionsNow() }
            // If the open conversation belongs to a session the host just changed, its
            // last page is stale in the same way a settled turn leaves it stale.
            if (_state.value.selectedSessionId != null) refreshConversationQuietly()
            catalogRefreshedAt = System.currentTimeMillis()
        }
    }

    /**
     * Throw the local copy of the session data away and read it again.
     *
     * The settings screen's 「完全刷新本地会话数据」: it clears the transcript cache
     * (not the index of what exists), drops the in-memory page, then re-reads the
     * list and the open conversation. Useful when a phone has been away long enough
     * that merging a delta would keep a half-page the host no longer agrees with.
     *
     * [onDone] reports how many sessions the host listed and whether it answered at
     * all, so the guide's refresh step can say what happened instead of guessing.
     */
    fun clearSessionDataAndReload(onDone: (sessions: Int, reached: Boolean) -> Unit = { _, _ -> }) {
        if (_state.value.refreshing || _state.value.cacheRebuild.running) {
            onDone(_state.value.sessions.size, false)
            return
        }
        _state.update {
            it.copy(
                refreshing = true,
                cacheRebuild = CacheRebuildUiState(running = true),
            )
        }
        viewModelScope.launch {
            try {
                val socket = ownership.current
                val host = _state.value.host
                if (socket == null || host == null) {
                    _state.update {
                        it.copy(
                            cacheRebuild = it.cacheRebuild.copy(
                                running = false,
                                error = getApplication<Application>().getString(R.string.cache_rebuild_offline),
                            ),
                        )
                    }
                    onDone(_state.value.sessions.size, false)
                    return@launch
                }

                // Confirmation precedes every destructive step. If this read
                // fails, no old host row, transcript or stash row is touched.
                val (list, sources) = runCatching { fetchSessionDirectory(socket) }.getOrElse {
                    _state.update { current ->
                        current.copy(
                            cacheRebuild = current.cacheRebuild.copy(
                                running = false,
                                error = messageOf(it, addressOf()),
                            ),
                        )
                    }
                    onDone(_state.value.sessions.size, false)
                    return@launch
                }
                val target = effectiveTarget()
                val engine = target.engine
                val confirmed = filterSessionsForScope(list.items, engine, target.surface, sources)
                engineSessionRows = AgentScoping.sessions(list.items, engine)
                sessionSources = sources
                hostSessionRows = confirmed
                val workspaces = runCatching {
                    socket.call<WorkspaceListResult>("workspace.list").items
                }.getOrNull()
                val scopedWorkspaces = workspaces?.let { rows -> AgentScoping.workspaces(rows, engine) }
                val stashState = runCatching {
                    stash.pruneIndex(
                        host,
                        confirmed.mapTo(HashSet()) { it.sessionId },
                    )
                }.getOrNull()
                _state.update {
                    it.copy(
                        sessions = stashState?.let { state ->
                            StashCache.mergedSessions(confirmed, state)
                        } ?: confirmed,
                        workspaces = if (scopedWorkspaces == null) it.workspaces else scopedWorkspaces,
                        workspacePaths = if (scopedWorkspaces.isNullOrEmpty()) {
                            it.workspacePaths
                        } else {
                            scopedWorkspaces.map { row -> row.path }.toSet()
                        },
                        cacheRebuild = CacheRebuildUiState(
                            running = true,
                            total = confirmed.size,
                        ),
                    )
                }
                index.regroup()
                index.persist()

                var done = 0
                for (row in confirmed) {
                    _state.update {
                        it.copy(
                            cacheRebuild = it.cacheRebuild.copy(
                                running = true,
                                currentSessionId = row.sessionId,
                                failedSessionId = null,
                                error = null,
                            ),
                        )
                    }
                    val page = try {
                        socket.call<SessionMessagesResult>(
                            "session.messages",
                            payload(
                                *pageAddress(row.sessionId),
                                "maxMessages" to me.shirazu.mizar.kit.jsonInt(FULL_PAGE),
                                "afterSeq" to kotlinx.serialization.json.JsonNull,
                            ),
                        )
                    } catch (error: Throwable) {
                        // Previous sessions were replaced one at a time. This
                        // session keeps its old file because replace() was not
                        // reached. Retry starts with the same confirmed host.
                        _state.update {
                            it.copy(
                                cacheRebuild = it.cacheRebuild.copy(
                                    running = false,
                                    done = done,
                                    failedSessionId = row.sessionId,
                                    error = messageOf(error, addressOf()),
                                ),
                            )
                        }
                        onDone(confirmed.size, true)
                        return@launch
                    }
                    conversationCache.replace(host.storageKey, row.sessionId, page)
                    runCatching {
                        socket.call<SessionStatsResult>(
                            "session.stats",
                            sessionPayload(row.sessionId),
                        )
                    }.getOrNull()?.let { stats ->
                        runCatching {
                            conversationCache.recordStats(host.storageKey, row.sessionId, stats)
                        }
                    }
                    done += 1
                    _state.update {
                        it.copy(
                            cacheRebuild = it.cacheRebuild.copy(
                                done = done,
                                currentSessionId = null,
                            ),
                        )
                    }
                }

                // The host list is now confirmed and every listed session has
                // a fresh file. Only now may stale host-local transcript files
                // be removed.
                conversationCache.retainSessions(
                    host.storageKey,
                    confirmed.mapTo(HashSet()) { it.sessionId },
                )
                val selected = _state.value.selectedSessionId
                if (selected != null && confirmed.any { it.sessionId == selected }) {
                    conversationCache.load(host.storageKey, selected)?.let { cached ->
                        narratives.prime(selected, cached.narratives, cached.provenance)
                        conversation.show(cached.messages, forSession = selected)
                        cached.stats?.let { stats -> applyStats(stats.stats) }
                    }
                    conversation.applyStashRestore(selected)
                    viewModelScope.launch { alignNarrative(selected) }
                    reload(tail = FULL_PAGE)
                    openLiveStream(selected)
                }
                _state.update {
                    it.copy(
                        cacheRebuild = it.cacheRebuild.copy(
                            running = false,
                            done = confirmed.size,
                            currentSessionId = null,
                            failedSessionId = null,
                            error = null,
                            completed = true,
                        ),
                    )
                }
                lastRefreshAt = System.currentTimeMillis()
                onDone(confirmed.size, true)
            } catch (error: Throwable) {
                _state.update {
                    if (!it.cacheRebuild.running) {
                        it
                    } else {
                        it.copy(
                            cacheRebuild = it.cacheRebuild.copy(
                                running = false,
                                failedSessionId = it.cacheRebuild.currentSessionId,
                                error = messageOf(error, addressOf()),
                            ),
                        )
                    }
                }
                onDone(_state.value.sessions.size, true)
            } finally {
                _state.update { it.copy(refreshing = false) }
            }
        }
    }

    fun dismissCacheRebuild() {
        if (_state.value.cacheRebuild.running) return
        _state.update { it.copy(cacheRebuild = CacheRebuildUiState()) }
    }

    /**
     * Re-read the session list, as the guide's refresh step does.
     *
     * Unlike [clearSessionDataAndReload] this keeps the cached transcripts: it is the
     * "refresh what the computer has" step, not "throw my copy away".
     */
    fun refreshSessionMetadata(onDone: (sessions: Int, reached: Boolean) -> Unit = { _, _ -> }) {
        viewModelScope.launch {
            val reached = runCatching { refreshSessionsNow() }.isSuccess
            onDone(_state.value.sessions.size, reached)
        }
    }

    // ── the state channel: the running turn, live ───────────────────────────
    //
    // The host pushes one small binary frame per state change and one heartbeat
    // every five seconds; `protocol/state-channel-v1.md` is the contract. The
    // reducer lives in mizarkit (`TurnStream`, ported from iOS); the app maps its
    // snapshot onto the screen and, when a turn ends, refreshes the transcript.

    private val stream = TurnStream()
    private var streamSession: String? = null
    private var streamJob: Job? = null
    private var lastStreamFrameAtMillis: Long? = null

    private fun startStateChannel(socket: MizarConnection) {
        streamJob?.cancel()
        note("state channel listening")
        streamJob = viewModelScope.launch {
            socket.stateFrames.collect { delivered ->
                if (!ownership.owns(socket)) return@collect
                onStateFrame(delivered)
            }
        }
    }

    private fun onStateFrame(delivered: DeliveredStateFrame) {
        val selected = _state.value.selectedSessionId ?: return
        if (delivered.sessionId != selected) return
        if (streamSession != selected) {
            streamSession = selected
            stream.beginTurn(null)
        }
        lastStreamFrameAtMillis = System.currentTimeMillis()
        val changed = stream.apply(delivered.frame)
        // A heartbeat renews an interval without changing anything the screen draws;
        // republishing it would rebuild the conversation once every five seconds.
        if (changed) publishLiveTurn()
    }

    /**
     * Start the live turn for [sessionId], replaying what the host kept for it.
     *
     * The journal replay is the only way to see a turn that started while the phone
     * was away: state frames are forward-only and heartbeats carry no text. A host
     * that answers `NOT_IMPLEMENTED` simply has no replay — the live frames still
     * work, and an empty snapshot draws nothing until they arrive.
     */
    private fun openLiveStream(sessionId: String?) {
        if (sessionId == null) {
            streamSession = null
            lastStreamFrameAtMillis = null
            _state.update { it.copy(liveTurn = null) }
            return
        }
        streamSession = sessionId
        stream.beginTurn(null)
        lastStreamFrameAtMillis = null
        publishLiveTurn()
        viewModelScope.launch {
            val replay = runCatching { ownership.current?.streamSession(sessionId) }.getOrNull()
                ?: return@launch
            if (_state.value.selectedSessionId != sessionId) return@launch
            stream.replace(replay)
            publishLiveTurn()
        }
    }

    private fun publishLiveTurn() {
        val selected = _state.value.selectedSessionId
        if (selected == null || streamSession != selected) {
            _state.update { it.copy(liveTurn = null) }
            return
        }
        val snapshot = stream.snapshot()
        val last = _state.value.turns.lastOrNull()
        // The stream itself is the witness that a turn is running: a prompt that the
        // host has opened but the transcript has not caught up with yet has no
        // history row, and trusting the history alone drew it as already settled.
        // An empty replay lands on IDLE, which is not a running turn.
        val streamRunning = snapshot.isActive
        val running = streamRunning || last?.isRunning == true
        val view = snapshot.toUi(
            sessionId = selected,
            running = running,
            // Times only mean something when the history row really is this turn; a
            // live stream that arrived before its row would otherwise borrow the
            // previous turn's clock and show a made-up duration.
            startedAtMillis = last?.takeIf { it.isRunning }?.startedAtMillis,
            endedAtMillis = if (running) null else last?.takeIf { !it.isRunning }?.endedAtMillis,
            lastFrameAtMillis = lastStreamFrameAtMillis,
        )
        _state.update { it.copy(liveTurn = view) }
    }

    /**
     * Drop a settled live copy once the transcript has the same ending.
     *
     * The session list is the first place that says a turn is over; the conversation
     * refresh follows within a round trip. Clearing only when both agree keeps the
     * stream's answer visible until the history can draw it, and stops a duplicate
     * "completed" block afterwards.
     */
    private fun dropCaughtUpLiveTurn(sessionId: String) {
        if (streamSession != sessionId) return
        val view = _state.value.liveTurn ?: return
        if (!view.settled || view.stream.blocks.isEmpty()) return
        val last = _state.value.turns.lastOrNull() ?: return
        if (last.isRunning || last.isPending) return
        stream.beginTurn(null)
        streamSession = null
        lastStreamFrameAtMillis = null
        _state.update { it.copy(liveTurn = null) }
    }

    // ── narrative.v1 ────────────────────────────────────────────────────────
    //
    // The current AGI Mizar host pushes narrative.update / narrative.answer
    // instead of state frames. The reducer and models live in mizarkit; this block
    // owns only the socket edge: decoding a live event, draining events buffered
    // while the screen was away, and taking one optional session.narrative snapshot
    // when a session opens or the link returns. A host without the capability
    // answers NOT_IMPLEMENTED (null), and the legacy liveTurn path above stays in
    // charge.

    /** One live narrative frame from the connection monitor's event stream. */
    private fun onNarrativeEvent(frame: ServerFrame.Event) {
        val decoded = NarrativeReducer.decode(frame.name, frame.data) ?: return
        val socket = ownership.current
        // The connection buffers the same event before publishing it. Drain the
        // session's buffer so an answer delta is applied once, not once live and
        // again on the next drain.
        val buffered = socket?.drainNarrativeEvents(decoded.sessionId).orEmpty()
        if (buffered.isNotEmpty()) {
            buffered.forEach(narratives::onEvent)
        } else {
            narratives.onEvent(decoded)
        }
    }

    /**
     * Cache was already shown; align the open session with the host's snapshot.
     *
     * Best effort by contract: a host without `session.narrative` returns null and
     * any failure is logged without surfacing an error or clearing history.
     */
    private suspend fun alignNarrative(sessionId: String) {
        if (sessionId.isEmpty()) return
        val hostKey = _state.value.host?.storageKey ?: return
        val socket = ownership.current ?: return
        if (_state.value.selectedSessionId != sessionId) return
        drainNarrative(socket, sessionId, hostKey)
        val snapshot = runCatching { socket.sessionNarrative(sessionId) }
            .onFailure { note("narrative snapshot failed for $sessionId: ${it.message}") }
            .getOrNull()
        if (_state.value.host?.storageKey != hostKey || !ownership.owns(socket)) return
        if (_state.value.selectedSessionId != sessionId) return
        if (snapshot != null) {
            if (snapshot.sessionId == sessionId) {
                narratives.onEvent(NarrativeEvent.Snapshot(snapshot))
                note("narrative snapshot $sessionId: revision=${snapshot.revision} segments=${snapshot.segments.size}")
            } else {
                note("narrative snapshot for ${snapshot.sessionId} ignored while opening $sessionId")
            }
        } else {
            note("narrative snapshot unavailable for $sessionId; using history")
        }
        drainNarrative(socket, sessionId, hostKey)
    }

    private fun drainNarrative(socket: MizarConnection, sessionId: String, hostKey: String) {
        if (_state.value.host?.storageKey != hostKey) return
        for (event in socket.drainNarrativeEvents(sessionId)) {
            narratives.onEvent(event)
        }
    }

    // ── usage, agents, the guide ────────────────────────────────────────────

    /**
     * Read the home page's usage history.
     *
     * A host without the method (an older AGI Mizar) answers `NOT_IMPLEMENTED`; the
     * null result keeps the section hidden rather than drawing zeroes.
     */
    fun loadUsageOverview(force: Boolean = false) {
        if (_state.value.usageLoading) return
        if (!force && _state.value.usageOverview != null) return
        val socket = ownership.current ?: return
        _state.update { it.copy(usageLoading = true) }
        viewModelScope.launch {
            val answered = runCatching { socket.usageOverview() }.getOrNull()
            _state.update {
                it.copy(
                    usageLoading = false,
                    usageOverview = answered?.toAppHistory() ?: it.usageOverview,
                    usageUpdatedAtMillis = if (answered != null) System.currentTimeMillis() else it.usageUpdatedAtMillis,
                )
            }
        }
    }

    // ── inline pictures ─────────────────────────────────────────────────────
    //
    // The store lives once per process so scrolling back does not re-read the
    // computer; the bridge is the only place that knows the socket, and the gate is
    // read from the same `advancedFeaturesUnlocked` the file preview uses. A locked
    // link never asks: the presenter returns `Locked` before any call is made.

    private val images = ConversationImagePresenter(
        object : ConversationImageBridge {
            override val isUnlocked: Boolean
                get() = _state.value.advancedFeaturesUnlocked
            override val isLocalAgent: Boolean
                get() = false

            override suspend fun stat(sessionId: String, path: String): PictureFacts? {
                val socket = ownership.current ?: return null
                val stat = socket.fileStat(sessionId, path) ?: return null
                return PictureFacts(
                    path = stat.path.ifEmpty { path },
                    name = stat.name,
                    byteSize = stat.byteSize,
                    mediaType = stat.mediaType,
                    modifiedAt = stat.modifiedAt,
                )
            }

            override suspend fun read(
                sessionId: String,
                path: String,
                expectedBytes: Long,
            ): ByteArray? {
                val socket = ownership.current ?: return null
                val out = java.io.ByteArrayOutputStream()
                var offset = 0L
                // A file that claims more than the picture budget is refused by the
                // policy before this runs; the bound here is a loop guard, not a rule.
                while (offset < expectedBytes) {
                    val slice = socket.readFileSlice(
                        sessionId,
                        path,
                        offset = offset,
                        length = minOf(expectedBytes - offset, FileSlice.MAX_SLICE_BYTES.toLong()).toInt(),
                    )
                    val bytes = slice.bytes()
                    out.write(bytes)
                    offset += bytes.size
                    if (slice.eof || bytes.isEmpty()) break
                }
                return out.toByteArray().takeIf { it.isNotEmpty() }
            }
        },
    )

    /** The one inline-picture store the conversation and its history share. */
    val conversationImages: ConversationImagePresenter get() = images

    /**
     * What the app's local caches hold, for the settings file page.
     *
     * Counted on the caller's thread because the page opens rarely and the trees are
     * small; walking them on every recomposition would not be. The counts are facts
     * about this phone, never about the computer.
     */
    fun fileCacheFacts(): SettingsFileCache {
        val app = getApplication<Application>()
        val roots = listOf(
            LocalFileCaches.conversationCacheDir(app.filesDir),
            LocalFileCaches.previewCacheDir(app.filesDir),
        ) + LocalFileCaches.cacheDirs(app.cacheDir)
        var files = 0
        var bytes = 0L
        for (root in roots) {
            if (!root.exists()) continue
            if (root.isFile) {
                files += 1
                bytes += root.length()
                continue
            }
            runCatching {
                root.walkTopDown().forEach { entry ->
                    if (entry.isFile) {
                        files += 1
                        bytes += entry.length()
                    }
                }
            }
        }
        return SettingsFileCache(files = files, bytes = bytes)
    }

    /** Drop the local caches the file page owns; conversations re-read from the host. */
    fun clearFileCache() {
        val app = getApplication<Application>()
        viewModelScope.launch {
            conversationCache.clearAll()
            withContext(Dispatchers.IO) {
                // Only drafts/previews/exports plus the persistent preview cache:
                // filesDir/sent-media is the operator's sent archive and must survive.
                previewCacheStore.clear()
                LocalFileCaches.clear(app.cacheDir, app.filesDir)
            }
            filePreviewGeneration += 1
            _state.update { it.copy(filePreview = FilePreviewUiState()) }
            refreshSessionFiles()
        }
    }

    // ── agent switching ─────────────────────────────────────────────────────
    //
    // A connection is scoped to one engine/surface for its whole life. Choosing
    // another destination goes through one single-flight ticket and the pure
    // AgentSwitchPolicy decisions: same-engine surface changes refilter without a
    // redial, account desktops mint a fresh engine-scoped token, stored pairings
    // redial, an offline target opens its cached directory, and a failure restores
    // the original scope before at most one reconnect of the original connection.

    private class AgentSwitchFailure(message: String) : Exception(message)
    private class AgentSwitchSuperseded : Exception()

    private fun currentEngineChoice(): AgentEngine? = AgentEngine.fromWire(activity.agentEngine())

    private fun currentSurfaceChoice(): AgentSurface? = AgentSurface.fromWire(activity.agentSurface())

    private fun effectiveTarget(): AgentTarget {
        val catalog = _state.value.agentCatalog
        val target = catalog.current
            ?: AgentTarget.forConnection(currentEngineChoice(), currentSurfaceChoice())
        return AgentSwitchPolicy.normalized(target)
    }

    private fun string(id: Int, vararg args: Any): String =
        getApplication<Application>().getString(id, *args)

    private fun scopeMismatchText(expected: AgentEngine, reported: String?): String {
        val name = AgentEngine.fromWire(reported)?.productName
            ?: reported?.takeIf { it.isNotBlank() }
            ?: "?"
        return string(R.string.agent_switch_scope_mismatch, expected.productName, name)
    }

    /**
     * Build the picker model from `host.info` plus the welcome engine.
     *
     * A reported scope that differs from the selected engine is rejected before
     * this runs; an older host that omits the field keeps the compatibility path,
     * where the connection tag (the selected engine sent in hello) proves scope.
     */
    private fun buildAgentCatalog(
        info: HostInfo?,
        welcome: ServerFrame.Welcome?,
        expected: AgentEngine?,
        surfaceOverride: AgentSurface?,
        previousServed: List<HostAgent>,
    ): Pair<AgentCatalog, AgentEngine?> {
        val served = if (info != null) {
            AgentCatalog.parseHostEngines(info.engines.orEmpty())
        } else {
            previousServed
        }
        val reported = info?.engine ?: welcome?.engine
        val parsedReported = AgentEngine.fromWire(reported)
        // An older single-agent host omits the scope; the default is the first
        // engine the computer serves, falling back to DSH, never "all engines".
        val actual = parsedReported ?: expected ?: served.firstOrNull()?.engine
        val surface = surfaceOverride ?: currentSurfaceChoice()
        val engineWire = parsedReported?.wireName ?: expected?.wireName ?: served.firstOrNull()?.engine?.wireName
        val catalog = AgentCatalog.from(served, engineWire, surface?.wireName)
        val current = catalog.current ?: actual?.let { AgentTarget.forConnection(it, surface) }
        val normalizedCatalog = if (current != null) {
            catalog.copy(current = AgentSwitchPolicy.normalized(current))
        } else {
            catalog
        }
        return normalizedCatalog to actual
    }

    private fun storeAgentChoice(target: AgentTarget) {
        val normalized = AgentSwitchPolicy.normalized(target)
        activity.setAgentEngine(normalized.engine)
        activity.setAgentSurface(AgentSwitchPolicy.storedSurface(normalized.engine, normalized.surface))
        _state.update { it.copy(agentCatalog = it.agentCatalog.copy(current = normalized)) }
    }

    private fun resetEngineScopedRuntime() {
        streamJob?.cancel()
        streamJob = null
        streamSession = null
        lastStreamFrameAtMillis = null
        stream.beginTurn(null)
        liveTurn.hide()
        activityPanel.cancel()
        narratives.reset()
        clearAttachments()
        quietRefreshJob?.cancel()
        quietRefreshJob = null
        catalogRefreshJob?.cancel()
        catalogRefreshJob = null
        prefetchJob?.cancel()
        prefetchJob = null
        hostTools.onDisconnected()
        gitDetail.clear()
        clearBackgroundTasks(clearCache = true)
        composerInput.open(null)
    }

    private fun abortAgentSwitch() {
        val active = agentSwitches.active
        agentSwitchJob?.cancel()
        agentSwitchJob = null
        if (active != null) agentSwitches.finish(active)
        agentSwitchOrigin = null
        agentSwitchForceReload = false
        pendingDelegation = null
        if (_state.value.agentSwitch != null) {
            _state.update { it.copy(agentSwitch = null) }
        }
    }

    private fun captureAgentSwitchOrigin(host: PairedHost, target: AgentTarget): AgentSwitchOrigin {
        val current = _state.value
        return AgentSwitchOrigin(
            host = host,
            hosts = current.hosts,
            welcome = current.welcome,
            catalog = current.agentCatalog,
            target = AgentSwitchPolicy.normalized(target),
            phase = current.phase,
            offlineBrowser = current.offlineBrowser,
            problem = current.problem,
            wasConnected = ownership.current != null,
            originSocket = ownership.current,
            sessions = current.sessions,
            titles = current.titles,
            workspacePaths = current.workspacePaths,
            workspaces = current.workspaces,
            selectedSessionId = current.selectedSessionId,
            selectedSessionArchived = current.selectedSessionArchived,
            selectedSessionArchivedRequested = selectedSessionArchivedRequested,
            conversation = current.conversation,
            turns = current.turns,
            oldestSeq = current.oldestSeq,
            hasMore = current.hasMore,
            exhausted = current.exhausted,
            stats = current.stats,
            narrative = current.narrative,
            provenance = current.provenance,
            notices = current.notices,
            liveTurn = current.liveTurn,
            newestSeq = current.newestSeq,
            engineRows = engineSessionRows,
            hostRows = hostSessionRows,
            sources = sessionSources,
            directoryReady = directoryReady,
            browsingOffline = browsingOfflineAgent,
            lastOnlineEngine = lastOnlineEngine,
        )
    }

    private fun restoreAgentSwitchOrigin(origin: AgentSwitchOrigin, phase: Phase) {
        hostCacheScope = origin.host.storageKey
        engineSessionRows = origin.engineRows
        hostSessionRows = origin.hostRows
        sessionSources = origin.sources
        directoryReady = origin.directoryReady
        browsingOfflineAgent = origin.browsingOffline
        lastOnlineEngine = origin.lastOnlineEngine
        selectedSessionArchivedRequested = origin.selectedSessionArchivedRequested
        _state.update { current ->
            current.copy(
                host = origin.host,
                hosts = origin.hosts,
                welcome = origin.welcome,
                phase = phase,
                offlineBrowser = origin.offlineBrowser,
                problem = origin.problem,
                sessions = origin.sessions,
                titles = origin.titles,
                workspacePaths = origin.workspacePaths,
                workspaces = origin.workspaces,
                groups = emptyList(),
                selectedSessionId = origin.selectedSessionId,
                selectedSessionArchived = origin.selectedSessionArchived,
                conversation = origin.conversation,
                turns = origin.turns,
                oldestSeq = origin.oldestSeq,
                hasMore = origin.hasMore,
                exhausted = origin.exhausted,
                stats = origin.stats,
                narrative = origin.narrative,
                provenance = origin.provenance,
                notices = origin.notices,
                liveTurn = origin.liveTurn,
                newestSeq = origin.newestSeq,
                pending = null,
                modelCatalog = null,
                modelCatalogError = null,
                permissionCatalog = null,
                modelChoice = emptyMap(),
                newSessionModel = null,
                agentCatalog = origin.catalog,
                pairingStage = null,
                reconnecting = false,
                disconnectReason = null,
                needsPairing = false,
                statsError = null,
                conversationError = null,
                loadingConversation = false,
                busy = false,
                refreshing = false,
                activity = null,
                activityExpanded = false,
                activityLoading = false,
                activityLoadingOlder = false,
                activityError = null,
                attachments = emptyList(),
                attachmentCapabilities = null,
                attachmentBusy = false,
                account = current.account.copy(desktopsLoading = false, desktopsError = null),
            ).clearedSessionIntegration()
        }
        index.regroup()
        composerInput.open(composerScope())
    }

    private suspend fun applyCachedDirectory(
        host: PairedHost,
        target: AgentTarget,
        directory: AgentSwitchPolicy.CachedDirectory,
        phase: Phase,
        offlineBrowser: Boolean,
    ) {
        val normalized = AgentSwitchPolicy.normalized(target)
        hostCacheScope = host.storageKey
        engineSessionRows = directory.sessions
        hostSessionRows = directory.sessions
        sessionSources = emptyMap()
        directoryReady = true
        _state.update { current ->
            AgentSwitchPolicy.clearedForEngineChange(current, normalized).copy(
                host = host,
                phase = phase,
                offlineBrowser = offlineBrowser,
                selectedSessionArchived = false,
                modelCatalogError = null,
                sessions = directory.sessions,
                titles = directory.titles,
                workspacePaths = directory.workspacePaths.toSet(),
                workspaces = directory.workspaces,
                problem = null,
                agentCatalog = current.agentCatalog.copy(current = normalized),
            ).clearedSessionIntegration()
        }
        index.regroup()
        composerInput.open(null)
    }

    /** The cached directory for one exact engine/surface, or null when none exists. */
    private suspend fun loadCachedAgentDirectory(
        host: PairedHost,
        target: AgentTarget,
    ): AgentSwitchPolicy.CachedDirectory? {
        val normalized = AgentSwitchPolicy.normalized(target)
        val scoped = runCatching {
            indexStore.load(agentDirectoryKey(host.storageKey, normalized))
        }.getOrNull()
        if (scoped != null) {
            val directory = AgentSwitchPolicy.cachedDirectory(scoped, normalized, targetScoped = true)
            if (directory.hasDirectory) return directory
        }
        val legacy = runCatching { indexStore.load(host.storageKey) }.getOrNull() ?: return null
        val directory = AgentSwitchPolicy.cachedDirectory(legacy, normalized, targetScoped = false)
        return directory.takeIf { it.hasDirectory }
    }

    private suspend fun restoreOriginCacheIfNeeded(origin: AgentSwitchOrigin, phase: Phase) {
        if (origin.sessions.isNotEmpty()) return
        val cached = loadCachedAgentDirectory(origin.host, origin.target) ?: return
        applyCachedDirectory(
            host = origin.host,
            target = origin.target,
            directory = cached,
            phase = phase,
            offlineBrowser = origin.offlineBrowser || origin.phase == Phase.FAILED,
        )
    }

    private fun isAccountRecord(record: PairedHost): Boolean {
        if (_state.value.isSelfHosted) return false
        val usesAccountRelay = record.baseUrl?.let {
            AccountClient.isAccountOrigin(it, BuildConfig.ACCOUNT_BASE_URL)
        } == true
        if (!usesAccountRelay) return false
        return record.accountDesktopId != null ||
            AgentSwitchPolicy.isAccountPairing(
                isSelfHosted = false,
                deviceId = record.deviceId,
                hostId = record.hostId,
                usesAccountRelay = true,
            )
    }

    private suspend fun ensureAccountDesktop(record: PairedHost): AccountDesktop {
        val id = record.accountDesktopId?.takeIf { it.isNotBlank() } ?: record.hostId
        fun find(list: List<AccountDesktop>): AccountDesktop? = list.firstOrNull {
            it.deviceId == id || it.deviceId == record.hostId || it.deviceId == record.accountDesktopId
        }
        find(_state.value.account.desktops)?.let { return it }
        val session = _state.value.account.session
            ?: throw AgentSwitchFailure(string(R.string.agent_switch_default_error))
        val fetched = runCatching { accountClient.desktops(session.token) }.getOrNull()
        if (fetched != null) {
            _state.update { it.copy(account = it.account.copy(desktops = fetched)) }
        }
        return find(fetched.orEmpty())
            ?: throw AgentSwitchFailure(string(R.string.agent_switch_account_desktop_missing))
    }

    private suspend fun beginEngineChange(
        record: PairedHost,
        target: AgentTarget,
        account: Boolean,
    ) {
        val normalized = AgentSwitchPolicy.normalized(target)
        storeAgentChoice(normalized)
        reconnect.cancel()
        resetEngineScopedRuntime()
        invalidateConnectionScope(unregisterPush = account)
        selectedSessionArchivedRequested = false
        _state.update { current ->
            AgentSwitchPolicy.clearedForEngineChange(current, normalized).copy(
                host = record,
                phase = Phase.CONNECTING,
                problem = null,
                offlineBrowser = false,
                selectedSessionArchived = false,
                modelCatalogError = null,
            ).clearedSessionIntegration()
        }
        directoryReady = false
        engineSessionRows = emptyList()
        hostSessionRows = emptyList()
        sessionSources = emptyMap()
        hostCacheScope = record.storageKey
        browsingOfflineAgent = false
    }

    /**
     * Dial the original host record for [target], minting a fresh engine-scoped
     * token through the account service when this is an account desktop.
     */
    private suspend fun connectRecordForTarget(
        record: PairedHost,
        target: AgentTarget,
        isAccountHost: Boolean,
        awaitDirectory: Boolean,
        valid: () -> Boolean,
    ): Boolean {
        val normalized = AgentSwitchPolicy.normalized(target)
        if (isAccountHost) {
            val desktop = ensureAccountDesktop(record)
            val session = _state.value.account.session
                ?: throw AgentSwitchFailure(string(R.string.agent_switch_default_error))
            val selection = _state.value.serverSelection
            val connection = accountClient.connectToDesktop(
                token = session.token,
                deviceId = desktop.deviceId,
                engine = normalized.engine.wireName,
            )
            if (!valid()) throw AgentSwitchSuperseded()
            val currentSession = _state.value.account.session
            if (currentSession?.token != session.token ||
                currentSession?.profile?.id != session.profile.id ||
                _state.value.serverSelection != selection
            ) {
                throw AgentSwitchSuperseded()
            }
            val base = me.shirazu.mizar.kit.account.relayRoomUrl(
                BuildConfig.ACCOUNT_BASE_URL,
                connection.room,
            ) ?: throw AgentSwitchFailure(string(R.string.agent_switch_default_error))
            val serverScope = selection.scope(session.profile.id)
            val existing = ServerScope.accountDesktopPairing(
                hosts = credentials.loadAll(),
                serverScope = serverScope,
                accountDesktopId = desktop.deviceId,
            )
            val pending = PairedHost(
                hostId = record.hostId.takeIf { it.isNotBlank() } ?: "",
                hostName = desktop.name.ifBlank { desktop.model.ifBlank { desktop.deviceId } },
                authority = null,
                baseUrl = base.trimEnd('/'),
                deviceId = record.deviceId.takeIf { it.isNotBlank() } ?: "",
                deviceToken = connection.token,
                pairedAtMillis = existing?.pairedAtMillis ?: record.pairedAtMillis,
                pairingId = existing?.pairingId ?: record.pairingId ?: UUID.randomUUID().toString(),
                accountDesktopId = desktop.deviceId,
                serverScope = serverScope,
                label = existing?.label ?: record.label,
            )
            if (!valid()) throw AgentSwitchSuperseded()
            _state.update {
                it.copy(
                    host = pending,
                    account = it.account.copy(desktopsLoading = false, screenOpen = false),
                    phase = Phase.CONNECTING,
                    problem = null,
                    offlineBrowser = false,
                )
            }
            return connect(
                host = pending,
                engine = normalized.engine,
                surface = normalized.surface,
                awaitDirectory = awaitDirectory,
                restoreIndex = false,
            )
        }
        if (!valid()) throw AgentSwitchSuperseded()
        _state.update {
            it.copy(
                host = record,
                phase = Phase.CONNECTING,
                problem = null,
                offlineBrowser = false,
            )
        }
        return connect(
            host = record,
            engine = normalized.engine,
            surface = normalized.surface,
            awaitDirectory = awaitDirectory,
            restoreIndex = false,
        )
    }

    private suspend fun switchAgentOfflineTo(
        target: AgentTarget,
        record: PairedHost,
        valid: () -> Boolean,
    ): Boolean {
        val normalized = AgentSwitchPolicy.normalized(target)
        val directory = loadCachedAgentDirectory(record, normalized) ?: return false
        if (!valid()) throw AgentSwitchSuperseded()
        storeAgentChoice(normalized)
        reconnect.cancel()
        resetEngineScopedRuntime()
        val previousPhase = _state.value.phase
        invalidateConnectionScope(unregisterPush = false)
        val phase = AgentSwitchPolicy.offlineDirectoryPhase(previousPhase)
        applyCachedDirectory(
            host = record,
            target = normalized,
            directory = directory,
            phase = phase,
            offlineBrowser = true,
        )
        browsingOfflineAgent = true
        if (!valid()) throw AgentSwitchSuperseded()
        return true
    }

    private suspend fun applySameEngineSurface(
        target: AgentTarget,
        persist: Boolean = true,
    ) {
        val normalized = AgentSwitchPolicy.normalized(target)
        if (ownership.current != null && !directoryReady) {
            if (!refreshSessionsNow()) {
                throw AgentSwitchFailure(
                    _state.value.problem ?: string(R.string.agent_switch_directory_failed),
                )
            }
        }
        activity.setAgentSurface(AgentSwitchPolicy.storedSurface(normalized.engine, normalized.surface))
        _state.update { it.copy(agentCatalog = it.agentCatalog.copy(current = normalized)) }
        val visible = filterSessionsForScope(
            rows = engineSessionRows,
            engine = normalized.engine,
            surface = normalized.surface,
            sources = sessionSources,
        )
        hostSessionRows = visible
        _state.update { it.copy(sessions = visible, problem = null) }
        directoryReady = true
        index.regroup()
        val selected = _state.value.selectedSessionId
        if (selected != null && visible.none { it.sessionId == selected }) {
            clearSelectedSessionForScope()
        }
        if (persist) {
            index.persist()
            _state.value.host?.let { host ->
                val current = _state.value
                persistEngineDirectory(
                    host = host,
                    target = normalized,
                    sessions = visible,
                    titles = current.titles,
                    workspacePaths = current.workspacePaths.toList(),
                )
            }
        }
    }

    private fun clearSelectedSessionForScope() {
        backgroundTasksJob?.cancel()
        backgroundTasksJob = null
        gitDetail.sessionChanged()
        selectedSessionArchivedRequested = false
        _state.update {
            it.copy(
                selectedSessionId = null,
                selectedSessionArchived = false,
                conversation = emptyList(),
                turns = emptyList(),
                stats = null,
                oldestSeq = null,
                hasMore = false,
                exhausted = false,
                conversationError = null,
                statsError = null,
                pending = null,
                newestSeq = null,
                backgroundTasks = emptyList(),
                sessionFiles = SessionFilesSnapshot.EMPTY,
                delegationNotice = null,
                activity = null,
                activityExpanded = false,
                activityLoading = false,
                activityLoadingOlder = false,
                activityError = null,
            )
        }
        narratives.select(null)
        composerInput.open(null)
        hostTools.sessionChanged()
        activityPanel.cancel()
        clearAttachments()
        openLiveStream(null)
    }

    private suspend fun applyAgentChoice(
        target: AgentTarget,
        origin: AgentSwitchOrigin,
        forceReload: Boolean,
        valid: () -> Boolean,
    ) {
        val normalized = AgentSwitchPolicy.normalized(target)
        val state = _state.value
        val record = state.host?.takeIf { it.storageKey == origin.host.storageKey } ?: origin.host
        val isSelfHosted = state.isSelfHosted
        val usesAccountRelay = record.baseUrl?.let {
            AccountClient.isAccountOrigin(it, BuildConfig.ACCOUNT_BASE_URL)
        } == true
        val isAccountHost = !isSelfHosted && usesAccountRelay && (
            record.accountDesktopId != null ||
                AgentSwitchPolicy.isAccountPairing(
                    isSelfHosted = isSelfHosted,
                    deviceId = record.deviceId,
                    hostId = record.hostId,
                    usesAccountRelay = usesAccountRelay,
                )
            )
        val currentEngine = effectiveTarget().engine
        val isConnected = ownership.current != null
        val targetAvailable: Boolean? = if (isConnected && state.agentCatalog.served.isNotEmpty()) {
            state.agentCatalog.isAvailable(normalized)
        } else {
            null
        }
        val route = AgentSwitchPolicy.route(
            isOpenHost = state.host?.storageKey == record.storageKey,
            isAccountHost = isAccountHost,
            isSelfHosted = isSelfHosted,
            currentEngine = currentEngine,
            targetEngine = normalized.engine,
            targetAvailable = targetAvailable,
        )
        val returningToAccountEngine = AgentSwitchPolicy.isReturningToAccountEngine(
            route = route,
            browsingOfflineAgent = browsingOfflineAgent,
            recordEngine = lastOnlineEngine,
            targetEngine = normalized.engine,
        )
        val disconnectedSwitch = AgentSwitchPolicy.shouldUseOfflineDirectory(
            route = route,
            isConnected = isConnected,
            forceReload = forceReload,
            returningToAccountEngine = returningToAccountEngine,
        )
        if (route == AgentSwitchPolicy.Route.CACHED_DIRECTORY || disconnectedSwitch) {
            val switched = switchAgentOfflineTo(normalized, record, valid)
            if (!valid()) throw AgentSwitchSuperseded()
            if (!switched) throw AgentSwitchFailure(string(R.string.agent_switch_no_cache))
            return
        }
        if (route == AgentSwitchPolicy.Route.STORED_PREFERENCE) {
            storeAgentChoice(normalized)
            return
        }
        if (route == AgentSwitchPolicy.Route.SAME_ENGINE_SURFACE) {
            if (!forceReload && normalized == effectiveTarget() && directoryReady) return
            if (!isConnected) {
                if (!forceReload) {
                    val switched = switchAgentOfflineTo(normalized, record, valid)
                    if (!valid()) throw AgentSwitchSuperseded()
                    if (!switched) throw AgentSwitchFailure(string(R.string.agent_switch_no_cache))
                    return
                }
                beginEngineChange(record, normalized, account = isAccountHost)
                val connected = connectRecordForTarget(
                    record = record,
                    target = normalized,
                    isAccountHost = isAccountHost,
                    awaitDirectory = true,
                    valid = valid,
                )
                if (!valid()) throw AgentSwitchSuperseded()
                if (!connected) {
                    throw AgentSwitchFailure(
                        _state.value.problem ?: string(R.string.agent_switch_directory_failed),
                    )
                }
                return
            }
            applySameEngineSurface(normalized, persist = true)
            if (!valid()) throw AgentSwitchSuperseded()
            if (forceReload) {
                val loaded = refreshSessionsNow()
                if (!valid()) throw AgentSwitchSuperseded()
                if (!loaded) {
                    throw AgentSwitchFailure(
                        _state.value.problem ?: string(R.string.agent_switch_directory_failed),
                    )
                }
            }
            return
        }
        // Online reconnect routes: account desktop mints an engine-scoped token,
        // stored/self-hosted pairings redial the same record.
        if (!forceReload && normalized == effectiveTarget() && isConnected && directoryReady) return
        beginEngineChange(record, normalized, account = isAccountHost)
        if (!valid()) throw AgentSwitchSuperseded()
        val connected = connectRecordForTarget(
            record = record,
            target = normalized,
            isAccountHost = isAccountHost,
            awaitDirectory = true,
            valid = valid,
        )
        if (!valid()) throw AgentSwitchSuperseded()
        if (!connected) {
            throw AgentSwitchFailure(
                _state.value.problem ?: string(
                    if (ownership.current != null) R.string.agent_switch_directory_failed
                    else R.string.agent_switch_default_error,
                ),
            )
        }
    }

    private suspend fun reconnectOriginOnce(origin: AgentSwitchOrigin): Boolean {
        return try {
            connectRecordForTarget(
                record = origin.host,
                target = origin.target,
                isAccountHost = isAccountRecord(origin.host),
                awaitDirectory = true,
                valid = { true },
            )
        } catch (superseded: AgentSwitchSuperseded) {
            false
        }
    }

    private suspend fun recoverFailedAgentSwitch(origin: AgentSwitchOrigin) {
        reconnect.cancel()
        val state = _state.value
        val scopeChanged = state.host?.storageKey != origin.host.storageKey ||
            effectiveTarget() != origin.target
        // "connectedNow" is about the original connection still being live, not a
        // target socket that the failure cleanup is about to close.
        val originalStillLive = origin.originSocket?.let { ownership.owns(it) } == true &&
            state.host?.storageKey == origin.host.storageKey
        val connectedNow = originalStillLive
        val recovery = AgentSwitchPolicy.recovery(
            origin = AgentSwitchPolicy.Origin(
                hostId = origin.host.hostId,
                target = origin.target,
                phase = origin.phase,
                wasConnected = origin.wasConnected,
            ),
            scopeChanged = scopeChanged,
            connectedNow = connectedNow,
        )
        val fullRestore = recovery.restoreHost || recovery.loadCachedDirectory || scopeChanged ||
            state.host?.storageKey != origin.host.storageKey || effectiveTarget() != origin.target
        if (fullRestore) {
            if (!originalStillLive && (ownership.current != null || state.host?.storageKey != origin.host.storageKey)) {
                resetEngineScopedRuntime()
                invalidateConnectionScope(unregisterPush = false)
            }
            activity.setAgentEngine(origin.target.engine)
            activity.setAgentSurface(AgentSwitchPolicy.storedSurface(origin.target.engine, origin.target.surface))
            restoreAgentSwitchOrigin(origin, recovery.phase)
            restoreOriginCacheIfNeeded(origin, recovery.phase)
            // A failed target token must not replace the original pairing on disk.
            runCatching { credentials.save(origin.host) }
        } else {
            _state.update { it.copy(phase = recovery.phase) }
        }
        if (recovery.retryOriginalConnection) {
            val reconnected = try {
                reconnectOriginOnce(origin)
            } catch (_: Throwable) {
                false
            }
            if (reconnected) {
                browsingOfflineAgent = false
                _state.update {
                    it.copy(
                        phase = Phase.READY,
                        offlineBrowser = false,
                        problem = null,
                        agentCatalog = it.agentCatalog.copy(current = origin.target),
                    )
                }
                activity.setAgentEngine(origin.target.engine)
                activity.setAgentSurface(AgentSwitchPolicy.storedSurface(origin.target.engine, origin.target.surface))
                lastOnlineEngine = origin.target.engine
            } else {
                if (ownership.current != null) {
                    resetEngineScopedRuntime()
                    invalidateConnectionScope(unregisterPush = false)
                }
                activity.setAgentEngine(origin.target.engine)
                activity.setAgentSurface(AgentSwitchPolicy.storedSurface(origin.target.engine, origin.target.surface))
                val hasCache = origin.sessions.isNotEmpty() ||
                    loadCachedAgentDirectory(origin.host, origin.target) != null
                val offlinePhase = AgentSwitchPolicy.recoveredOfflinePhase(hasCache)
                val phase = offlinePhase ?: recovery.phase
                restoreAgentSwitchOrigin(origin, phase)
                restoreOriginCacheIfNeeded(origin, phase)
                runCatching { credentials.save(origin.host) }
                _state.update {
                    it.copy(
                        phase = phase,
                        offlineBrowser = offlinePhase != null || origin.offlineBrowser,
                        problem = null,
                        agentCatalog = it.agentCatalog.copy(current = origin.target),
                    )
                }
                browsingOfflineAgent = offlinePhase != null
                lastOnlineEngine = origin.lastOnlineEngine ?: origin.target.engine
            }
        } else if (fullRestore) {
            restoreOriginCacheIfNeeded(origin, recovery.phase)
        }
        if (_state.value.host?.storageKey == origin.host.storageKey) {
            composerInput.open(composerScope())
        }
    }

    private suspend fun performAgentSwitch(
        ticket: AgentSwitchCoordinator.Ticket,
        origin: AgentSwitchOrigin,
        forceReload: Boolean,
    ): String? {
        val target = AgentSwitchPolicy.normalized(ticket.target)
        val valid: () -> Boolean = {
            agentSwitches.isCurrent(ticket) &&
                _state.value.host?.storageKey == origin.host.storageKey
        }
        return try {
            applyAgentChoice(target, origin, forceReload, valid)
            if (!valid()) return null
            val current = effectiveTarget()
            if (current.engine != target.engine ||
                (target.engine.hasSurfaces && current.surface != target.surface)
            ) {
                throw AgentSwitchFailure(
                    scopeMismatchText(target.engine, current.engine.wireName),
                )
            }
            if (ownership.current != null) {
                val reported = _state.value.agentCatalog.current?.engine
                if (reported != null && reported != target.engine) {
                    throw AgentSwitchFailure(scopeMismatchText(target.engine, reported.wireName))
                }
            }
            if (!directoryReady) {
                throw AgentSwitchFailure(
                    string(
                        if (ownership.current != null) R.string.agent_switch_directory_failed
                        else R.string.agent_switch_no_cache,
                    ),
                )
            }
            null
        } catch (superseded: AgentSwitchSuperseded) {
            null
        } catch (cancelled: CancellationException) {
            if (!agentSwitches.isCurrent(ticket)) return null
            withContext(NonCancellable) { recoverFailedAgentSwitch(origin) }
            string(R.string.agent_switch_default_error)
        } catch (failure: Throwable) {
            if (!agentSwitches.isCurrent(ticket)) return null
            withContext(NonCancellable) { recoverFailedAgentSwitch(origin) }
            if (failure is AgentSwitchFailure) {
                failure.message?.takeIf { it.isNotBlank() }
                    ?: string(R.string.agent_switch_default_error)
            } else {
                messageOf(failure, origin.host.authority ?: origin.host.baseUrl)
            }
        }
    }

    private fun startAgentSwitch(
        target: AgentTarget,
        originalTarget: AgentTarget?,
        forceReload: Boolean,
    ) {
        if (_state.value.localAgentActive) {
            pendingDelegation = null
            return
        }
        val normalized = AgentSwitchPolicy.normalized(target)
        val ticket = agentSwitches.begin(normalized)
        if (ticket == null) {
            pendingDelegation = null
            return
        }
        val host = _state.value.host
        if (host == null) {
            agentSwitches.finish(ticket)
            pendingDelegation = null
            _state.update {
                it.copy(
                    agentSwitch = AgentSwitchUiState(
                        target = normalized,
                        running = false,
                        error = string(R.string.agent_switch_no_computer),
                    ),
                )
            }
            return
        }
        val originTarget = AgentSwitchPolicy.normalized(originalTarget ?: effectiveTarget())
        val origin = captureAgentSwitchOrigin(host, originTarget)
        agentSwitchOrigin = origin
        agentSwitchForceReload = forceReload
        reconnect.cancel()
        _state.update {
            it.copy(agentSwitch = AgentSwitchUiState(target = normalized, running = true, error = null))
        }
        agentSwitchJob = viewModelScope.launch {
            // Let the full-screen cover draw before disk or network work starts.
            yield()
            if (!agentSwitches.isCurrent(ticket)) return@launch
            val error = performAgentSwitch(ticket, origin, forceReload)
            if (!agentSwitches.isCurrent(ticket)) return@launch
            if (agentSwitches.finish(ticket)) {
                agentSwitchJob = null
                pendingDelegation = DelegationRouting.pendingAfterSwitchResult(
                    pendingDelegation,
                    succeeded = error == null,
                )
                if (error != null) {
                    _state.update {
                        it.copy(
                            agentSwitch = AgentSwitchUiState(
                                target = normalized,
                                running = false,
                                error = error,
                            ),
                        )
                    }
                } else {
                    agentSwitchOrigin = null
                    agentSwitchForceReload = false
                    _state.update { it.copy(agentSwitch = null) }
                    resumePendingDelegation()
                }
            }
        }
    }

    /** Switch the conversation scope to another agent on the same computer. */
    fun chooseAgent(target: AgentTarget) {
        startAgentSwitch(target, originalTarget = null, forceReload = false)
    }

    /** Retry the failed switch with a forced directory reload; only after the previous ticket closed. */
    fun retryAgentSwitch() {
        val ui = _state.value.agentSwitch ?: return
        if (ui.running || ui.error == null) return
        val origin = agentSwitchOrigin ?: return
        startAgentSwitch(ui.target, originalTarget = origin.target, forceReload = true)
    }

    /** Leave the failure card on the already-restored original scope. */
    fun dismissAgentSwitchError() {
        val ui = _state.value.agentSwitch ?: return
        if (ui.running || ui.error == null) return
        agentSwitchOrigin = null
        agentSwitchForceReload = false
        pendingDelegation = null
        _state.update { it.copy(agentSwitch = null) }
    }

    // ── the local agent ─────────────────────────────────────────────────────
    //
    // The on-device kernel is a host like any other: the same MizarConnection, the
    // same adoption, the same screens. Only the transport differs, and that is one
    // constructor argument. Nothing is stored as a paired host — the kernel has no
    // pairing, and clearing the app's data is what forgetting it means.

    private val localAgent: me.shirazu.dshmizar.localagent.LocalAgentHost by lazy {
        me.shirazu.dshmizar.localagent.LocalAgentHost(
            getApplication(),
            appVersion,
            deviceModel,
            locale = me.shirazu.mizar.kit.MizarClientLocale.wireCode(
                Locale.getDefault().toLanguageTag(),
            ),
        )
    }

    /** Open a short-lived settings connection to the local model configuration. */
    fun newLocalModelSettingsSession(): me.shirazu.dshmizar.localagent.LocalModelSettingsSession =
        me.shirazu.dshmizar.localagent.LocalModelSettingsSession(localAgent)

    /**
     * Create a folder in the local kernel, refresh the existing workspace list,
     * and return its path so the composer can select it immediately.
     */
    fun createLocalWorkspace(
        name: String,
        onFinished: (Result<String>) -> Unit,
    ) {
        viewModelScope.launch {
            val socket = ownership.current
            if (!_state.value.localAgentActive || socket == null) {
                onFinished(Result.failure(IllegalStateException("the local agent is not connected")))
                return@launch
            }
            val result = runCatching {
                val answer = socket.request(
                    "workspace.create",
                    me.shirazu.dshmizar.localagent.LocalWorkspaceProtocol.createPayload(name),
                )
                val path = me.shirazu.dshmizar.localagent.LocalWorkspaceProtocol.createdPath(answer)
                    ?: throw IllegalStateException("workspace.create answered without a path")
                refreshSessionsNow()
                path
            }
            withContext(Dispatchers.Main) { onFinished(result) }
        }
    }

    /** Read the on-device agent's status for the picker, the settings page and the guide. */
    fun refreshLocalAgentStatus() {
        viewModelScope.launch {
            val status = runCatching { localAgent.status() }.getOrNull()
            _state.update { it.copy(localAgentStatus = status) }
        }
    }

    /** Run conversations on this phone instead of on a computer. */
    fun useLocalAgent() {
        if (_state.value.localAgentActive) return
        abortAgentSwitch()
        val generation = invalidateConnectionScope(unregisterPush = true)
        viewModelScope.launch {
            _state.update {
                it.withoutHostScope().copy(
                    phase = Phase.CONNECTING,
                    problem = null,
                    pairingStage = null,
                    hosts = it.hosts,
                )
            }
            val report = runCatching { localAgent.ensureBooted() }.getOrNull()
            if (ownership.currentEpoch != generation) return@launch
            if (report?.ready != true) {
                _state.update {
                    it.copy(
                        phase = Phase.UNPAIRED,
                        problem = report?.bootError
                            ?: getApplication<Application>().getString(R.string.localagent_switch_unavailable),
                    )
                }
                return@launch
            }
            val host = PairedHost(
                hostId = LOCAL_HOST_ID,
                // The kernel's own host name is the emulator's model string; the row
                // above the sessions should say what the operator chose, not the
                // hardware id.
                hostName = getApplication<Application>().getString(R.string.localagent_switch_title),
                authority = me.shirazu.dshmizar.localagent.LocalAgentHost.AUTHORITY,
                deviceId = LOCAL_HOST_ID,
                deviceToken = me.shirazu.dshmizar.localagent.LocalAgentHost.LOCAL_TOKEN,
            )
            val socket = MizarConnection(
                localAgent.configuration(),
                traffic,
                makeTransport = { localAgent.openTransport() },
            )
            try {
                val welcome = socket.connect()
                adoptConnection(
                    host,
                    MizarConnection.Endpoint.Direct(me.shirazu.dshmizar.localagent.LocalAgentHost.AUTHORITY),
                    socket,
                    welcome,
                    warm = false,
                    generation = generation,
                    requireScope = false,
                )
                if (!ownership.owns(socket)) return@launch
                _state.update { it.copy(localAgentActive = true) }
                // A reconnect that was arming while the kernel booted would dial the
                // old computer a moment from now; stop it once the local socket owns
                // the screen.
                reconnect.cancel()
                refreshInteractionsNow()
                note("local agent connected")
            } catch (error: Throwable) {
                socket.disconnect()
                if (ownership.currentEpoch != generation) return@launch
                _state.update {
                    it.copy(
                        phase = Phase.FAILED,
                        localAgentActive = false,
                        pending = null,
                        problem = messageOf(
                            error,
                            me.shirazu.dshmizar.localagent.LocalAgentHost.AUTHORITY,
                        ),
                    )
                }
            }
            refreshLocalAgentStatus()
        }
    }

    /** Leave the phone's kernel and go back to the computer this phone is paired with. */
    fun leaveLocalAgent() {
        if (!_state.value.localAgentActive) return
        abortAgentSwitch()
        val host = _state.value.host
            ?.takeIf { it.deviceToken != me.shirazu.dshmizar.localagent.LocalAgentHost.LOCAL_TOKEN }
            ?: _state.value.hosts.lastOrNull()
        viewModelScope.launch {
            val generation = invalidateConnectionScope(unregisterPush = true)
            withContext(Dispatchers.IO) { localAgent.close() }
            if (ownership.currentEpoch != generation) return@launch
            _state.update {
                it.copy(
                    localAgentActive = false,
                    pending = null,
                    selectedSessionId = null,
                    selectedSessionArchived = false,
                    sessions = emptyList(),
                    groups = emptyList(),
                    conversation = emptyList(),
                    turns = emptyList(),
                    stats = null,
                    phase = Phase.CONNECTING,
                ).clearedSessionIntegration()
            }
            if (host != null) {
                connect(host)
            } else {
                _state.update { it.copy(phase = Phase.UNPAIRED) }
            }
        }
    }

    /** Forget what the on-device kernel stored, then report the new size. */
    fun clearLocalAgentData(onDone: () -> Unit = {}) {
        viewModelScope.launch {
            val wasActive = _state.value.localAgentActive
            val remoteHost = _state.value.hosts
                .lastOrNull { it.deviceToken != me.shirazu.dshmizar.localagent.LocalAgentHost.LOCAL_TOKEN }
            if (wasActive) closeLocalAgentConnection()
            val status = runCatching {
                withContext(Dispatchers.IO) {
                    localAgent.clearData()
                    localAgent.status().also { localAgent.close() }
                }
            }.getOrNull()
            _state.update { it.copy(localAgentStatus = status) }
            if (wasActive) {
                _state.update {
                    it.copy(
                        selectedSessionId = null,
                        selectedSessionArchived = false,
                        sessions = emptyList(),
                        groups = emptyList(),
                        conversation = emptyList(),
                        turns = emptyList(),
                        stats = null,
                        phase = if (remoteHost == null) Phase.UNPAIRED else Phase.CONNECTING,
                    ).clearedSessionIntegration()
                }
                if (remoteHost != null) connect(remoteHost)
            }
            withContext(Dispatchers.Main) { onDone() }
        }
    }

    /**
     * Stop everything that can answer for a local kernel before its engine goes
     * away. The pending set belongs to that socket, so it is cleared here rather
     * than left as an answerable card whose request no longer exists.
     */
    private suspend fun closeLocalAgentConnection() {
        monitor.stopConnectionWatch()
        stopWatchers()
        streamJob?.cancel()
        streamJob = null
        streamSession = null
        lastStreamFrameAtMillis = null
        stream.beginTurn(null)
        liveTurn.hide()
        val socket = ownership.release()
        runCatching { socket?.disconnect() }
        _state.update {
            it.copy(
                localAgentActive = false,
                pending = null,
                reconnecting = false,
                disconnectReason = null,
            )
        }
    }

    private fun onLocalKernelLost(reason: String) {
        if (!_state.value.localAgentActive) return
        viewModelScope.launch {
            closeLocalAgentConnection()
            withContext(Dispatchers.IO) { localAgent.close() }
            _state.update {
                it.copy(
                    phase = Phase.FAILED,
                    problem = reason,
                    pending = null,
                    liveTurn = null,
                    localAgentStatus = me.shirazu.dshmizar.localagent.LocalAgentStatus(
                        available = false,
                        bootError = reason,
                    ),
                )
            }
        }
    }

    // ── the first-run guide ─────────────────────────────────────────────────

    /** Open the guide; [replay] starts it from the top even when it was finished. */
    fun startOnboarding(replay: Boolean = false) {
        if (replay) {
            activity.setOnboardingStarted(true)
            activity.setOnboardingDone(false)
        }
        _state.update { it.copy(onboardingOpen = true, onboardingUpdate = false) }
    }

    /** The guide finished: remember it for this build and close it. */
    fun finishOnboarding() {
        activity.setOnboardingDone(true)
        activity.setOnboardingVersion(OnboardingVersion.REQUIRED)
        _state.update { it.copy(onboardingOpen = false, onboardingUpdate = false) }
    }

    private fun onboardingShouldOpen(): Pair<Boolean, Boolean> {
        val done = activity.onboardingDone()
        val stored = activity.onboardingVersion()
        return when {
            !done -> true to false
            OnboardingVersion.isUpdate(done, stored) -> true to true
            else -> false to false
        }
    }

    // ── the lock screen's card ──────────────────────────────────────────────
    //
    // The rules live in LiveTurnCoordinator: one card, rewritten only when it would
    // read differently, with a clock that starts at the first moment this phone could
    // see the turn running. What stays here is the one call that touches the system.

    private val liveTurn = LiveTurnCoordinator(
        store = store,
        now = { System.currentTimeMillis() },
        showCard = { sessionId, title, since ->
            LiveTurn.show(getApplication(), sessionId, title, since)
        },
        hideCard = { LiveTurn.hide(getApplication()) },
    )

    // ── the session list's index ────────────────────────────────────────────
    //
    // Grouping, what is remembered across launches, and the names behind the rows all
    // live in SessionIndexCoordinator. What stays here is the one navigation call it
    // cannot make itself: opening a session.

    private val index = SessionIndexCoordinator(
        store = store,
        scope = viewModelScope,
        note = ::note,
        indexStore = indexStore,
        link = { ownership.current?.let { socket -> SocketTitlesLink(socket) } },
        lastSession = { hostId -> activity.lastSession(hostId) },
        openSession = { sessionId -> selectSession(sessionId) },
    )

    /** Load titles for rows about to be drawn, one request per session, once each. */
    fun loadTitles(sessionIds: List<String>) = index.loadTitles(sessionIds)
    /**
     * Open a session, and remember it.
     *
     * "Where was I" is the one piece of navigation state worth persisting: a phone is
     * put down and picked up constantly, and re-walking list → workspace → row each
     * time is the cost of not having it.
     */
    fun selectSession(sessionId: String?, archived: Boolean = false) {
        selectedSessionArchivedRequested = sessionId != null && archived
        val hostKey = _state.value.host?.storageKey
        if (hostKey != null) {
            activity.rememberLastSession(hostKey, sessionId)
            if (sessionId != null) {
                val now = System.currentTimeMillis()
                activity.markSeen(hostKey, sessionId, now)
                _state.update { it.copy(seenAt = it.seenAt + (sessionId to now)) }
            }
        }
        backgroundTasksJob?.cancel()
        backgroundTasksJob = null
        gitDetail.sessionChanged()
        _state.update {
            it.copy(
                selectedSessionId = sessionId,
                selectedSessionArchived = resolveSelectedSessionArchived(
                    sessionId = sessionId,
                    archived = selectedSessionArchivedRequested,
                    offlineBrowser = it.offlineBrowser,
                ),
                conversation = emptyList(),
                turns = emptyList(),
                stats = null,
                oldestSeq = null,
                hasMore = false,
                exhausted = false,
                conversationError = null,
                statsError = null,
                pending = null,
                newestSeq = null,
                backgroundTasks = backgroundTaskCache.tasksFor(sessionId),
                delegationNotice = null,
                activity = null,
                activityExpanded = false,
                activityLoading = false,
                activityLoadingOlder = false,
                activityError = null,
            )
        }
        // Narrative rows belong to the session that was open: switching drops them at
        // once, and the cache prime / snapshot below repopulates the new selection.
        narratives.select(sessionId)
        composerInput.open(composerScope())
        hostTools.sessionChanged()
        activityPanel.cancel()
        clearAttachments()
        // The state channel belongs to the open session: switching away drops the
        // live turn, switching to one replays whatever the host kept for it.
        openLiveStream(sessionId)
        if (sessionId == null) return
        refreshBackgroundTasks()
        viewModelScope.launch {
            // What was on screen last time, before the first round trip: opening a
            // session offline shows its conversation rather than an empty card.
            val activeHost = _state.value.host?.storageKey ?: return@launch
            if (activeHost.isNotEmpty()) {
                conversationCache.load(activeHost, sessionId)?.let { cached ->
                    if (_state.value.selectedSessionId == sessionId) {
                        narratives.prime(sessionId, cached.narratives, cached.provenance)
                        conversation.show(cached.messages, forSession = sessionId)
                        cached.stats?.let { stats -> applyStats(stats.stats) }
                    }
                }
                conversation.applyStashRestore(sessionId)
            }
            // Cached rows were painted first; the optional snapshot and any buffered
            // live events align them without blocking the history page read.
            viewModelScope.launch { alignNarrative(sessionId) }
            reload()
            refreshInteractions()
        }
    }

    /** Create a session whose first prompt is already typed: create, then send. */
    fun createSessionWithPrompt(cwd: String, prompt: String) {
        viewModelScope.launch {
            val socket = ownership.current ?: return@launch
            _state.update { it.copy(busy = true) }
            try {
                val created = socket.call<CreateSessionResult>(
                    "session.create",
                    buildJsonObject { put("cwd", cwd) },
                )
                applyNewSessionModel(socket, created.sessionId)
                refreshSessionsNow()
                selectSession(created.sessionId)
                sendPrompt(prompt)
            } catch (error: Throwable) {
                _state.update { it.copy(problem = messageOf(error, addressOf())) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    /** Create a session in a directory, which the host turns into a workspace. */
    fun createSession(cwd: String) {
        viewModelScope.launch {
            val socket = ownership.current ?: return@launch
            _state.update { it.copy(busy = true) }
            try {
                // Only `cwd`. The host resolves it to a workspace and creates one when
                // DSH has none; sending `workspaceId` as well is refused outright, and
                // a session that belongs to no workspace is one the Mac never lists.
                val created = socket.call<CreateSessionResult>(
                    "session.create",
                    buildJsonObject { put("cwd", cwd) },
                )
                applyNewSessionModel(socket, created.sessionId)
                // Workspaces too, or the new session's directory is not in the set the
                // list filters by and the session would vanish from this screen.
                refreshSessionsNow()
                selectSession(created.sessionId)
            } catch (error: Throwable) {
                _state.update { it.copy(problem = messageOf(error, addressOf())) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    // ── the open conversation ───────────────────────────────────────────────
    //
    // The latch that keeps two reads from overlapping, the epoch check that drops a
    // page from a replaced socket, the paging cursors and the cache write all live in
    // ConversationCoordinator. These keep the names the screens already call, and hand
    // the socket over as a link so the domain never sees one.

    private val conversation = ConversationCoordinator(
        store = store,
        scope = viewModelScope,
        note = ::note,
        describe = { error -> messageOf(error, addressOf()) },
        epoch = { ownership.currentEpoch },
        link = { ownership.current?.let { socket -> SocketConversationLink(socket) } },
        // A lambda, not a method reference: the settings coordinator is built further
        // down this class, and a bound reference would capture it before it exists.
        applyStats = { frame -> settings.applyStats(frame) },
        recordPage = { storageKey, sessionId, page ->
            conversationCache.record(storageKey, sessionId, page)
        },
        recordStats = { storageKey, sessionId, stats ->
            conversationCache.recordStats(storageKey, sessionId, stats)
        },
        stashProjection = { storageKey, sessionId, existingTurns ->
            stash.state(storageKey)?.let { state ->
                StashCache.projection(state, sessionId, existingTurns)
            }
        },
        onPageNarrative = { forSession, page, older ->
            narratives.onPage(forSession, page, older)
        },
    )

    /** Load the open session: latch, epoch guard and the one retry live in the domain. */
    suspend fun reload(tail: Int = FULL_PAGE, afterSeq: Long? = null) = conversation.reload(tail, afterSeq)

    /** One page of records, then the figures. */
    private suspend fun loadOnce(tail: Int = FULL_PAGE, afterSeq: Long? = null) =
        conversation.readOnce(tail, afterSeq)

    /** One round trip for the whole screen, when the host implements it. */
    private suspend fun loadBundle(tail: Int, afterSeq: Long?): Boolean =
        conversation.refreshBundle(tail, afterSeq)

    suspend fun loadOlder(): Int? = conversation.loadOlder()

    fun loadTurnDetail(turn: Int) = conversation.loadTurnDetail(turn)

    /** The complete identity a draft belongs to; no session id is treated as global. */
    private fun composerScope(): ComposerScope? {
        val current = _state.value
        val host = current.host ?: return null
        val sessionId = current.selectedSessionId ?: return null
        val accountId = current.account.session?.profile?.id
        val serverId = when {
            current.localAgentActive -> "local"
            current.isSelfHosted -> current.serverSelection.scope(null)
            accountId != null -> current.serverSelection.scope(accountId)
            else -> return null
        }
        return ComposerScope(
            serverId = serverId,
            accountId = accountId ?: if (current.localAgentActive) "local" else "selfhost",
            hostId = host.storageKey,
            sessionId = sessionId,
        )
    }


    /** An archived/offline read-only session refuses every write path from the UI or outside it. */
    private fun selectedSessionIsReadOnly(): Boolean = _state.value.selectedSessionArchived

    fun sendPrompt(text: String) {
        if (selectedSessionIsReadOnly()) return
        hostTools.cancelEnhancement()
        prompts.send(text, steer = shouldSteer())
    }

    /** Submit the open field, keeping text on the phone while a turn is running. */
    fun submitComposer(running: Boolean) {
        if (selectedSessionIsReadOnly()) return
        hostTools.cancelEnhancement()
        composerInput.submit(
            running = running,
            steerByDefault = _state.value.steerByDefault,
            hasAttachments = _state.value.attachments.any { it.readyId != null },
        )
    }

    /** Send the one held prompt now. A running turn receives it as steer. */
    fun sendPendingComposer(running: Boolean) {
        if (selectedSessionIsReadOnly()) return
        hostTools.cancelEnhancement()
        composerInput.sendPending(running)
    }

    fun returnPendingComposer() = composerInput.returnPending()

    fun deletePendingComposer() = composerInput.deletePending()

    fun dismissComposerNotice() = composerInput.dismissNotice()

    fun composerDictationSupported(): Boolean =
        ComposerDictation.isSupported(getApplication())

    fun showComposerNotice(notice: ComposerNotice) = composerInput.showNotice(notice)

    fun beginComposerDictation() {
        if (selectedSessionIsReadOnly()) return
        if (!appPreferences.value.holdToDictateEnabled) return
        val composer = _state.value.composer
        dictation.begin(composer.selectionStart, composer.selectionEnd)
    }

    fun endComposerDictation() = dictation.finish()

    /** Whether this submission should guide the running turn instead of queueing. */
    private fun shouldSteer(): Boolean =
        _state.value.steerByDefault && _state.value.turns.lastOrNull()?.isRunning == true

    /**
     * Run the computer's own context compaction on the open session.
     *
     * The answer is only an acknowledgement: the effect on screen arrives through
     * the state channel (`compacting`, then a terminal state), not from this result.
     */
    fun compactSession() {
        if (selectedSessionIsReadOnly()) return
        val sessionId = _state.value.selectedSessionId ?: return
        val socket = ownership.current ?: return
        viewModelScope.launch {
            runCatching { socket.compactSession(sessionId) }
                .onSuccess { result ->
                    if (result == null) {
                        _state.update { it.copy(problem = getApplication<Application>().getString(R.string.host_too_old)) }
                    }
                }
                .onFailure { error -> _state.update { it.copy(problem = messageOf(error, addressOf())) } }
        }
    }

    /**
     * Branch the open conversation at one finished turn's boundary.
     *
     * @param atSeq the turn's true inclusive `turn/end.seq`, never a turn number:
     *   the host validates that the boundary exists and is complete.
     */
    fun forkSession(atSeq: Long) {
        if (selectedSessionIsReadOnly()) return
        val sessionId = _state.value.selectedSessionId ?: return
        val socket = ownership.current ?: return
        viewModelScope.launch {
            runCatching { socket.forkSession(sessionId, atSeq) }
                .onSuccess { fork ->
                    if (fork == null) {
                        _state.update { it.copy(problem = getApplication<Application>().getString(R.string.host_too_old)) }
                        return@onSuccess
                    }
                    refreshSessionsNow()
                    selectSession(fork.sessionId)
                }
                .onFailure { error -> _state.update { it.copy(problem = messageOf(error, addressOf())) } }
        }
    }

    // ── attachments ─────────────────────────────────────────────────────────
    //
    // The domain lives in AttachmentCoordinator; these keep the names the composer
    // already calls. The upload is handed over as a provider, so the coordinator
    // never sees a socket and its own tests need no server.

    private val attachments = AttachmentCoordinator(
        store = store,
        scope = viewModelScope,
        io = Dispatchers.IO,
        text = strings,
        note = ::note,
        transport = { ownership.current?.let { socket -> AttachmentUploader(socket.attachmentRpc()) } },
    )

    fun addAttachment(
        file: File,
        name: String,
        kind: String,
        mediaType: String?,
        pixelWidth: Int? = null,
        pixelHeight: Int? = null,
        displayFile: File? = null,
        thumbnailFile: File? = null,
    ) {
        if (selectedSessionIsReadOnly()) return
        attachments.add(
            file = file,
            name = name,
            kind = kind,
            mediaType = mediaType,
            pixelWidth = pixelWidth,
            pixelHeight = pixelHeight,
            displayFile = displayFile,
            thumbnailFile = thumbnailFile,
        )
    }

    /** Drop one staged attachment, and its local copy. */
    fun removeAttachment(key: String) = attachments.remove(key)

    /** Drop every staged attachment after a send, or when the session changes. */
    fun clearAttachments() = attachments.clear()

    /**
     * Archive accepted media into private storage and wake user bubbles.
     *
     * Runs on the send coordinator's IO dispatcher while the staged files still
     * exist; a failure here is logged but never changes the accepted result.
     */
    private suspend fun archiveSentMedia(
        sessionId: String,
        promptText: String,
        drafts: List<DraftAttachment>,
    ) {
        if (sessionId.isEmpty()) return
        val sources = drafts
            .filter { it.isArchivableSentMedia() }
            .map { it.toSentMediaSource() }
        if (sources.isEmpty()) return
        val bundle = runCatching {
            sentMediaStore.record(
                sessionId = sessionId,
                promptText = promptText,
                sourceFiles = sources,
                rawUserText = promptText,
            )
        }.onFailure { error ->
            note("sent media archive failed: ${error.message}")
        }.getOrNull()
        if (bundle != null) {
            note("sent media archived: ${bundle.id} (${bundle.items.size} item(s))")
        }
        _state.update { it.copy(sentMediaRevision = sentMediaStore.revision) }
    }

    // ── sending and stopping ────────────────────────────────────────────────
    //
    // The domain lives in SendCoordinator: what may be sent, the fresh request id per
    // submission, the bounded re-read that waits for the log, and the stop that takes
    // the card down without waiting for the host.

    private val prompts = SendCoordinator(
        store = store,
        scope = viewModelScope,
        strings = strings,
        describe = { error -> messageOf(error, addressOf()) },
        link = { ownership.current?.let { socket -> SocketSendLink(socket) } },
        reload = { conversation.reload() },
        readOnce = { conversation.readOnce() },
        clearAttachments = { attachments.clear() },
        hideCard = { liveTurn.hide() },
        io = Dispatchers.IO,
        archive = { sessionId, promptText, drafts ->
            archiveSentMedia(sessionId, promptText, drafts)
        },
    )

    private val composerInput = ComposerInputCoordinator(
        store = store,
        drafts = composerDrafts,
        send = { text, steer, onResult -> prompts.send(text, steer, onResult) },
    )

    private val dictation = ComposerDictation(
        context = getApplication(),
        onPhase = composerInput::setDictationPhase,
        onEdit = ::onDictationEdit,
        onNotice = composerInput::showNotice,
    )

    /**
     * Apply a recognized utterance, and submit it when the operator asked for
     * dictation auto-send. The running test matches the session screen so a running
     * turn follows the same steer/queue rule as a typed message.
     */
    private fun onDictationEdit(edit: ComposerEdit) {
        val applied = applyComposerEdit(edit)
        if (!applied || !appPreferences.value.dictationAutoSend) return
        submitComposer(composerRunning())
    }

    private fun composerRunning(): Boolean {
        val current = _state.value
        val sessionRunning = current.sessions
            .firstOrNull { it.sessionId == current.selectedSessionId }
            ?.running == true
        val lastTurn = current.turns.lastOrNull()
        val newestAt = current.conversation.lastOrNull()?.atMillis
        val recent = me.shirazu.dshmizar.ui.conversation.isRecent(newestAt, System.currentTimeMillis())
        val inFlight = lastTurn != null &&
            (lastTurn.isRunning || lastTurn.isPending) &&
            (sessionRunning || recent)
        return sessionRunning || inFlight
    }

    private val localEnhancementModel: ComposerLocalModel = MlKitComposerLocalModel()

    fun cancelTurn() = prompts.cancelTurn()

    /** Cancel one session's turn, from the screen or from the live update's stop button. */
    fun cancelSession(sessionId: String) = prompts.cancel(sessionId)

    // ── the running turn's activity ─────────────────────────────────────────
    //
    // The panel lives in ActivityCoordinator: it owns the poll and its lifetime, so
    // switching sessions stops it from one place instead of from three hundred
    // lines away.

    private val activityPanel = ActivityCoordinator(
        store = store,
        scope = viewModelScope,
        pollDispatcher = Dispatchers.Default,
        describe = { error -> messageOf(error, addressOf()) },
        link = { ownership.current?.let { socket -> SocketActivityLink(socket) } },
    )

    /**
     * Open or close the running turn's detail.
     *
     * The detail is a paid feature on iOS; this client accepts the same two keys:
     * a paying account, or any account on the LAN. On a relay socket with a free
     * account the control is not drawn and the host is never asked.
     */
    fun toggleActivity() = activityPanel.toggle()

    /** Fetch the page before the oldest activity line on screen. */
    fun loadOlderActivity() = activityPanel.loadOlder()

    // ── interactions ────────────────────────────────────────────────────────

    /**
     * Re-read the open conversation from the host, on demand.
     *
     * The screen already follows pushed events, but "I typed something on the computer
     * and the phone has not caught up" is a real state -- a dropped socket, a frozen
     * process, a host that restarted -- and the only cure the operator has is a button.
     * It refreshes the transcript, the figures and the pending cards together, because
     * those are the three things the screen draws.
     */
    fun refreshConversation() {
        if (_state.value.selectedSessionId == null) return
        // Claimed before the launch so two taps -- or a tap racing the automatic refresh
        // after a reconnect -- cannot start two round trips.
        if (_state.value.refreshing) return
        _state.update { it.copy(refreshing = true) }
        viewModelScope.launch {
            try {
                // A tail, not a page: the merge keeps the history, so a refresh only has
                // to fetch what happened since. 200 messages over a tunnel is the reason
                // refreshing felt slow.
                val bundle = loadBundle(REFRESH_PAGE, _state.value.newestSeq)
                if (!bundle) {
                    // An older host: three calls, as before.
                    reload(tail = REFRESH_PAGE, afterSeq = _state.value.newestSeq)
                    refreshInteractionsNow()
                }
                refreshBackgroundTasks()
                gitDetail.refreshLoaded()
                lastRefreshAt = System.currentTimeMillis()
            } finally {
                _state.update { it.copy(refreshing = false) }
            }
        }
    }

    /**
     * Bring the open conversation back after the socket was away.
     *
     * A delta refresh is right when the screen already held a transcript: the merge
     * keeps it and only the missing tail arrives. It is the wrong call when the last
     * read failed while the socket was half-alive -- the screen is showing an error,
     * not a transcript, and a delta has nothing to merge into. That case asks for a
     * full page again, which is what clears the error instead of leaving it up until
     * the next manual pull.
     */
    private fun refreshAfterReconnect() {
        val current = _state.value
        // The state channel restarts from an empty interval after a reconnect; the
        // journal replay is what puts the running turn back on screen.
        openLiveStream(current.selectedSessionId)
        refreshBackgroundTasks()
        gitDetail.refreshLoaded()
        if (current.selectedSessionId == null) {
            refreshConversation()
            return
        }
        val selected = current.selectedSessionId
        viewModelScope.launch { alignNarrative(selected) }
        val needsFullPage = current.conversation.isEmpty() ||
            current.conversationError != null ||
            current.statsError != null
        if (!needsFullPage) {
            refreshConversation()
            return
        }
        // A refresh from before the drop may still be holding the latch; it can never
        // finish on a socket that is gone, so clear it for this recovery read.
        if (current.refreshing) _state.update { it.copy(refreshing = false) }
        viewModelScope.launch {
            note("reconnected: full page for ${current.selectedSessionId}")
            reload(FULL_PAGE, afterSeq = null)
            if (_state.value.conversationError != null && ownership.current != null) {
                // A socket that just came back can lose the first race with the old
                // one's teardown; one quiet retry is enough to make recovery invisible.
                delay(900)
                note("reconnected: retrying the recovery read")
                reload(FULL_PAGE, afterSeq = null)
            }
            refreshInteractionsNow()
            lastRefreshAt = System.currentTimeMillis()
        }
    }
    fun refreshInteractions() = interactions.refresh()

    /**
     * Re-read the open conversation after something made it stale, without the pull
     * spinner.
     *
     * A turn that has ended leaves the last row saying it is still running, and the
     * status line under the title derives "running" from that row -- so without this
     * the screen sat on "深度求索中~" until the operator sent something else, which is
     * exactly what made the completion look like it never happened. The read is a
     * tail, not a page: the merge keeps the history and only what arrived is fetched.
     */
    private fun refreshConversationQuietly() {
        if (quietRefreshJob?.isActive == true) return
        quietRefreshJob = viewModelScope.launch {
            val sessionId = _state.value.selectedSessionId ?: return@launch
            runCatching {
                if (!loadBundle(REFRESH_PAGE, _state.value.newestSeq)) {
                    reload(tail = REFRESH_PAGE, afterSeq = _state.value.newestSeq)
                }
                refreshSessionsNow()
                if (_state.value.selectedSessionId == sessionId) {
                    refreshBackgroundTasks()
                    gitDetail.refreshLoaded()
                }
            }.onFailure { note("quiet refresh failed: ${it.message}") }
            if (_state.value.selectedSessionId == sessionId) lastRefreshAt = System.currentTimeMillis()
        }
    }

    /**
     * A settled turn makes the transcript stale even when the operator is looking at
     * it: there is nothing to announce, but the last row still reads "running".
     */
    private fun afterTurnSettled(sessionId: String) {
        val current = _state.value
        if (current.selectedSessionId == sessionId) {
            hostTools.refreshGoalPlan()
            hostTools.refreshWorkspaceGit()
            refreshBackgroundTasks()
            gitDetail.refreshLoaded()
            refreshConversationQuietly()
            viewModelScope.launch { alignNarrative(sessionId) }
        } else {
            // Not on screen: the list is what shows it, and the badge is about to stop.
            viewModelScope.launch { runCatching { refreshSessionsNow() } }
        }
    }

    // ── interactions ────────────────────────────────────────────────────────
    //
    // The cards and their poll live in InteractionsCoordinator. What stays here is
    // the wiring: the live socket, and the notifier that decides whether a batch
    // nobody is looking at is worth a buzz.

    private val interactions = InteractionsCoordinator(
        store = store,
        scope = viewModelScope,
        describe = { error -> messageOf(error, addressOf()) },
        announcePending = notifier::announcePending,
        link = { ownership.current?.let { socket -> SocketInteractionsLink(socket) } },
    )

    /**
     * Read the pending interactions, and say whether the host answered at all.
     *
     * @returns whether the host answered, or `true` when there is no connection to
     *   judge (a reconnect already owns that case).
     */
    private suspend fun refreshInteractionsNow(): Boolean = interactions.refreshNow()

    fun answerApproval(requestId: String, outcome: ApprovalOutcome) {
        if (selectedSessionIsReadOnly()) return
        interactions.answerApproval(requestId, outcome)
    }

    fun answerQuestions(callId: String, answers: List<QuestionAnswer>) {
        if (selectedSessionIsReadOnly()) return
        interactions.answerQuestions(callId, answers)
    }

    // ── host tools ──────────────────────────────────────────────────────────
    //
    // Goal, plan, Git, skills and host-model rewrites share one coordinator. It
    // stamps every request with the host, session and connection generation so a
    // late answer cannot cross a session switch or a replaced socket.

    private val hostTools = HostToolsCoordinator(
        store = store,
        scope = viewModelScope,
        epoch = { ownership.currentEpoch },
        link = { ownership.current?.let { socket -> SocketHostToolsLink(socket) } },
        skillStore = skillCache,
    )

    /** Detailed working-tree list and per-file diff; gated before any request. */
    private val gitDetail = SessionGitCoordinator(
        store = store,
        scope = viewModelScope,
        epoch = { ownership.currentEpoch },
        link = { ownership.current?.let { socket -> SocketSessionGitLink(socket) } },
        unlocked = { _state.value.gitDetailUnlocked },
        describe = { error -> messageOf(error, addressOf()) },
    )

    /** Load the detailed working-tree list for the open session. */
    fun loadWorkspaceGitDetail(force: Boolean = false) = gitDetail.loadDetail(force)

    /** Load one changed file's unified diff. */
    fun loadWorkspaceGitDiff(path: String) = gitDetail.loadDiff(path)

    /** Open the full-screen diff reader for one path (from preview or files page). */
    fun openPreviewDiff(path: String) = gitDetail.openPreviewDiff(path)

    /** Close only the diff reader; any open preview sheet stays where it was. */
    fun closePreviewDiff() = gitDetail.closePreviewDiff()

    /** Retry the currently selected diff path. */
    fun retryWorkspaceGitDiff() = gitDetail.retryDiff()

    // ── background tasks ────────────────────────────────────────────────────
    //
    // One optional read per session open / refresh / settled turn. The host's old
    // answer (null) hides the card; merged frames never walk a settled task back
    // to running, and each session keeps its own cached list.

    /** Re-read `session.backgroundTasks` for the open session. */
    fun refreshBackgroundTasks() {
        val current = _state.value
        val sessionId = current.selectedSessionId ?: return
        val socket = ownership.current ?: return
        val hostKey = current.host?.storageKey
        val requestEpoch = ownership.currentEpoch
        backgroundTasksJob?.cancel()
        backgroundTasksJob = viewModelScope.launch {
            val frame = try {
                socket.backgroundTasks(sessionId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                // A transient failure keeps the last known list; only an explicit
                // null from an older host hides the card.
                return@launch
            }
            if (_state.value.selectedSessionId != sessionId ||
                _state.value.host?.storageKey != hostKey ||
                ownership.currentEpoch != requestEpoch ||
                !ownership.owns(socket)
            ) {
                return@launch
            }
            val merged = backgroundTaskCache.apply(sessionId, frame)
            _state.update {
                if (it.selectedSessionId != sessionId) it else it.copy(backgroundTasks = merged)
            }
        }
    }

    /** Drop the open session's background-task list and its per-session cache. */
    private fun clearBackgroundTasks(clearCache: Boolean = true) {
        backgroundTasksJob?.cancel()
        backgroundTasksJob = null
        if (clearCache) backgroundTaskCache.clear()
        _state.update { if (it.backgroundTasks.isEmpty()) it else it.copy(backgroundTasks = emptyList()) }
    }

    /** Probe the actual AICore feature state without treating an unknown as support. */
    fun probeComposerEnhancement() {
        val scope = composerScope() ?: return
        if (_state.value.composer.scope != scope) return
        val revision = ++localEnhancementProbeRevision
        localEnhancementProbeJob?.cancel()
        _state.update {
            it.copy(
                composer = it.composer.copy(
                    localEnhancementAvailability = LocalEnhancementAvailability.CHECKING,
                ),
            )
        }
        localEnhancementProbeJob = viewModelScope.launch {
            val status = localEnhancementModel.status()
            if (revision == localEnhancementProbeRevision) {
                composerInput.localEnhancementStatus(scope, status)
            }
        }
    }

    /** Download the model only after the operator asks. */
    fun downloadComposerEnhancement() {
        val scope = composerScope() ?: return
        if (_state.value.composer.localEnhancementAvailability !=
            LocalEnhancementAvailability.DOWNLOADABLE
        ) {
            return
        }
        composerInput.localEnhancementStatus(scope, LocalEnhancementAvailability.DOWNLOADING)
        viewModelScope.launch {
            val completed = localEnhancementModel.download()
            val status = if (completed) localEnhancementModel.status()
            else LocalEnhancementAvailability.DOWNLOADABLE
            composerInput.localEnhancementStatus(scope, status)
        }
    }

    /** Run one rewrite through the source the operator chose. */
    fun enhancePrompt(
        draft: String,
        intent: HostPromptEnhanceIntent,
        source: ComposerEnhancementSource,
    ) {
        if (selectedSessionIsReadOnly()) return
        if (source == ComposerEnhancementSource.HOST) {
            hostTools.enhancePrompt(draft, intent)
            return
        }
        enhanceOnDevice(draft, intent)
    }

    private fun enhanceOnDevice(draft: String, intent: HostPromptEnhanceIntent) {
        val current = _state.value
        val scope = current.composer.scope ?: return
        if (draft.isBlank() ||
            current.composer.localEnhancementAvailability != LocalEnhancementAvailability.AVAILABLE
        ) {
            composerInput.showNotice(ComposerNotice.ENHANCEMENT_UNAVAILABLE)
            return
        }
        val revision = ++localEnhancementRevision
        localEnhancementJob?.cancel()
        _state.update {
            if (it.composer.scope != scope || it.composer.draft != draft) return@update it
            it.copy(
                composer = it.composer.copy(
                    enhancementPhase = ComposerEnhancementPhase.RUNNING,
                    enhancementSource = ComposerEnhancementSource.ON_DEVICE,
                    notice = null,
                ),
            )
        }
        localEnhancementJob = viewModelScope.launch {
            try {
                val answer = localEnhancementModel.rewrite(draft, intent)
                val validation = HostPromptEnhancement.validate(draft, answer)
                val stillCurrent = checkLocalEnhancement(scope, revision, draft)
                if (!stillCurrent) return@launch
                when (validation) {
                    HostPromptEnhancement.Validation.OK -> {
                        composerInput.apply(
                            ComposerEdit(0, draft.length, answer.trim()),
                            focus = true,
                        )
                    }

                    HostPromptEnhancement.Validation.UNCHANGED -> Unit
                    else -> composerInput.showNotice(ComposerNotice.ENHANCEMENT_FAILED_KEPT)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                if (checkLocalEnhancement(scope, revision, draft)) {
                    composerInput.showNotice(ComposerNotice.ENHANCEMENT_FAILED_KEPT)
                }
            } finally {
                _state.update {
                    if (it.composer.scope != scope ||
                        it.composer.enhancementSource != ComposerEnhancementSource.ON_DEVICE
                    ) {
                        return@update it
                    }
                    it.copy(
                        composer = it.composer.copy(
                            enhancementPhase = ComposerEnhancementPhase.IDLE,
                            enhancementSource = null,
                        ),
                    )
                }
            }
        }
    }

    private fun checkLocalEnhancement(
        scope: ComposerScope,
        revision: Long,
        draft: String,
    ): Boolean {
        val current = _state.value.composer
        return revision == localEnhancementRevision &&
            current.scope == scope &&
            current.draft == draft
    }

    private fun cancelLocalEnhancement() {
        ++localEnhancementRevision
        localEnhancementJob?.cancel()
        localEnhancementJob = null
        _state.update {
            if (it.composer.enhancementSource != ComposerEnhancementSource.ON_DEVICE) return@update it
            it.copy(
                composer = it.composer.copy(
                    enhancementPhase = ComposerEnhancementPhase.IDLE,
                    enhancementSource = null,
                ),
            )
        }
    }

    /**
     * Persist the field and cancel an answer computed for its previous text.
     *
     * Selection is explicit so dictation can replace the caret range and the field
     * can restore the cursor after a conversation switch.
     */
    fun onComposerDraftChanged(
        draft: String,
        selectionStart: Int = draft.length,
        selectionEnd: Int = selectionStart,
    ) {
        val previous = _state.value.composer.draft
        composerInput.setDraft(draft, selectionStart, selectionEnd)
        if (previous != draft) cancelLocalEnhancement()
        hostTools.onDraftChanged(draft)
    }

    /** Edit a message back into the field, place the caret at the end and focus it. */
    fun replaceComposerDraft(draft: String) {
        cancelLocalEnhancement()
        composerInput.replace(draft)
        hostTools.onDraftChanged(draft)
    }

    /** Apply one range edit from dictation or a validated local rewrite. */
    fun applyComposerEdit(edit: ComposerEdit, focus: Boolean = true): Boolean {
        cancelLocalEnhancement()
        val applied = composerInput.apply(edit, focus)
        if (applied) hostTools.onDraftChanged(_state.value.composer.draft)
        return applied
    }

    /** Stop either rewrite route without touching the field. */
    fun cancelComposerEnhancement() {
        cancelLocalEnhancement()
        hostTools.cancelEnhancement()
    }

    /** Clear a suggestion after the field has accepted it. */
    fun consumeHostPromptSuggestion() = hostTools.consumeSuggestion()

    // ── catalogs, model, permissions ────────────────────────────────────────
    //
    // The domain lives in SettingsCoordinator. What stays here is the wiring: the
    // live socket as a link, the connection epoch, and the diagnostics sentence a
    // failure shows.

    private val settings = SettingsCoordinator(
        store = store,
        scope = viewModelScope,
        note = ::note,
        describe = { error -> messageOf(error, addressOf()) },
        epoch = { ownership.currentEpoch },
        link = { ownership.current?.let { socket -> SocketSettingsLink(socket) } },
    )

    private var modelCatalogJob: Job? = null
    private var permissionCatalogJob: Job? = null

    /**
     * Read the catalogs, once unless asked again.
     *
     * The host's list of models changes when it is reconfigured, and a phone that
     * cached the old one for the life of the process would offer a model that no
     * longer exists. `force` is what the reconnect path passes.
     *
     * A failed model read is recorded beside the catalogue instead of being
     * swallowed: the picker must stop pretending to load and name the failure, and
     * only an explicit retry (or a reconnect/host switch) asks again.
     */
    fun loadCatalogs(force: Boolean = false) {
        val socket = ownership.current ?: return
        val requestEpoch = ownership.currentEpoch
        val current = _state.value
        val loadModel = force ||
            (current.modelCatalog == null && current.modelCatalogError == null)
        if (loadModel && (force || modelCatalogJob?.isActive != true)) {
            modelCatalogJob?.cancel()
            if (force && current.modelCatalogError != null) {
                _state.update { it.copy(modelCatalogError = null) }
            }
            modelCatalogJob = viewModelScope.launch {
                val result = runCatching { socket.call<ModelCatalog>("model.catalog") }
                if (ownership.currentEpoch != requestEpoch) return@launch
                result.onSuccess { catalog ->
                    _state.update { it.copy(modelCatalog = catalog, modelCatalogError = null) }
                }.onFailure { error ->
                    if (error is CancellationException) throw error
                    val fallback = getApplication<Application>().getString(R.string.model_catalog_load_failed)
                    val detail = runCatching { messageOf(error, addressOf()) }.getOrNull()
                    val message = modelCatalogErrorText(detail, fallback)
                    _state.update { latest ->
                        if (latest.modelCatalog != null) latest
                        else latest.copy(modelCatalogError = message)
                    }
                }
            }
        }
        val loadPermission = force || current.permissionCatalog == null
        if (loadPermission && (force || permissionCatalogJob?.isActive != true)) {
            permissionCatalogJob?.cancel()
            permissionCatalogJob = viewModelScope.launch {
                val result = runCatching { socket.call<PermissionCatalog>("permissions.catalog") }
                if (ownership.currentEpoch != requestEpoch) return@launch
                result.onSuccess { catalog ->
                    _state.update { it.copy(permissionCatalog = catalog) }
                }
            }
        }
    }

    /** Forget the failed model read and ask the connected host again. */
    fun retryModelCatalog() {
        if (ownership.current == null) return
        modelCatalogJob?.cancel()
        modelCatalogJob = null
        if (_state.value.modelCatalogError != null) {
            _state.update { it.copy(modelCatalogError = null) }
        }
        loadCatalogs(force = true)
    }

    /**
     * Fold a stats frame into what is on screen.
     *
     * The conversation's own loads carry a frame too; what a frame *means* belongs
     * to the settings the screen shows, so the merge lives with them.
     */
    private fun applyStats(fresh: SessionStatsFrame?) = settings.applyStats(fresh)

    /** Choose the model for the session on screen. */
    fun setModel(selection: ModelSelection) {
        if (selectedSessionIsReadOnly()) return
        settings.setModel(selection)
    }

    fun setHomeModel(selection: ModelSelection) = settings.setHomeModel(selection)

    /** Apply the model chosen on the home screen to the session that just started. */
    private suspend fun applyNewSessionModel(socket: MizarConnection, sessionId: String) =
        settings.applyToNewSession(SocketSettingsLink(socket), sessionId)

    /** Change the session's permission preset. */
    fun setPermission(preset: String) {
        if (selectedSessionIsReadOnly()) return
        settings.setPermission(preset)
    }

    // ── push ────────────────────────────────────────────────────────────────

    /** Tell the host this device's push token, and that it is on screen. */
    fun registerPush(candidate: MizarConnection? = ownership.current) {
        viewModelScope.launch {
            val socket = candidate ?: return@launch
            val context = getApplication<Application>()
            // The stored copy first (written by the token callback), and a fresh
            // request only when there is none: a build with no Firebase project
            // answers `null` and nothing else changes.
            val token = runCatching {
                PushTokens.current(context) ?: PushTokens.refresh(context)
            }.getOrNull()
            if (token != null) {
                val activeEngine = pushRegistrationEngine(
                    _state.value.agentCatalog,
                    _state.value.welcome?.engine,
                )
                runCatching {
                    socket.call<JsonObject>(
                        "push.register",
                        PushRegistrationPayload.build(
                            token = token,
                            locale = java.util.Locale.getDefault().toLanguageTag(),
                            mutedKinds = preferences.effectiveMutedKinds(activeEngine),
                        ),
                    )
                }
            }
            runCatching {
                socket.call<AcceptanceResult>("push.presence", buildJsonObject { put("foreground", foreground) })
            }
        }
    }

    /**
     * Locate an app-rendered notification using its complete paired identity.
     *
     * The selected host is changed only after the local pairing record matches the
     * server/host/device triple. A notification naming an old or foreign pairing
     * cannot move the current screen to another computer.
     */
    fun openPushSession(
        identity: PushPairIdentity,
        sessionId: String?,
        onAccepted: suspend () -> Boolean = { true },
    ) {
        // A notification tap is an external route: the automatic tour waits for
        // the next ordinary launch instead of covering the requested session.
        interfaceTour.suppressForExternalRoute()
        reconnect.cancel()
        viewModelScope.launch {
            val host = loadScopedHosts().singleOrNull { it.pushIdentity() == identity } ?: return@launch
            if (!onAccepted()) return@launch
            val alreadyLive = _state.value.host?.storageKey == host.storageKey &&
                ownership.current != null &&
                _state.value.welcome?.deviceId == identity.deviceId
            if (!alreadyLive) {
                _state.update {
                    it.copy(
                        host = host,
                        phase = Phase.CONNECTING,
                        selectedSessionId = null,
                        selectedSessionArchived = false,
                        sessions = emptyList(),
                        groups = emptyList(),
                        titles = emptyMap(),
                        conversation = emptyList(),
                        turns = emptyList(),
                        stats = null,
                        modelCatalog = null,
                        modelCatalogError = null,
                        permissionCatalog = null,
                        problem = null,
                        pendingNameHostId = null,
                    )
                }
                connect(host)
            }
            val welcome = _state.value.welcome
            if (_state.value.host?.storageKey != host.storageKey || welcome?.deviceId != identity.deviceId) {
                return@launch
            }
            if (sessionId != null) selectSession(sessionId)
            interactions.refresh()
        }
    }

    // ── preferences ─────────────────────────────────────────────────────────
    //
    // One line each: the switch is stored and shown together, and both halves live
    // in PreferencesCoordinator. The view model stays the name the screens call.

    /** Remember the theme across launches. */
    fun setTheme(mode: ThemeMode) = preferences.setTheme(mode)

    /** Remember the quiet-hours switch; the announcer reads the store directly. */
    fun setQuietHours(on: Boolean) = preferences.setQuietHours(on)

    fun setNotifyCompleted(on: Boolean) {
        preferences.setNotifyCompleted(on)
        refreshPushRegistration()
    }

    fun setNotifyInterrupted(on: Boolean) {
        preferences.setNotifyInterrupted(on)
        refreshPushRegistration()
    }

    fun setNotifyQuestions(on: Boolean) {
        preferences.setNotifyQuestions(on)
        refreshPushRegistration()
    }

    fun setNotifyApprovals(on: Boolean) {
        preferences.setNotifyApprovals(on)
        refreshPushRegistration()
    }

    fun setHapticsEnabled(on: Boolean) = preferences.setHapticsEnabled(on)

    fun setSlowTypewriter(on: Boolean) = preferences.setSlowTypewriter(on)

    /** Whether a message typed mid-turn should steer instead of waiting for the end. */
    fun setSteerByDefault(on: Boolean) = preferences.setSteerByDefault(on)

    // ── reading, composer and notification fine-tuning ─────────────────────

    fun setReadingScale(scale: ReadingScale) = preferences.setReadingScale(scale)

    fun setWrapCodeBlocks(on: Boolean) = preferences.setWrapCodeBlocks(on)

    fun setTypewriterStreaming(on: Boolean) = preferences.setTypewriterStreaming(on)

    fun setExpandThinkingByDefault(on: Boolean) = preferences.setExpandThinkingByDefault(on)

    fun setAccentTint(tint: AccentTint) = preferences.setAccentTint(tint)

    fun setHoldToDictateEnabled(on: Boolean) = preferences.setHoldToDictateEnabled(on)

    fun setDictationAutoSend(on: Boolean) = preferences.setDictationAutoSend(on)

    fun setScrollDismissesKeyboard(on: Boolean) = preferences.setScrollDismissesKeyboard(on)

    fun setAutoFocusComposerOnOpen(on: Boolean) = preferences.setAutoFocusComposerOnOpen(on)

    fun setSwipeToOpenDrawers(on: Boolean) = preferences.setSwipeToOpenDrawers(on)

    fun setEngineNotificationsEnabled(engine: String, enabled: Boolean) {
        preferences.setEngineNotificationsEnabled(engine, enabled)
        refreshPushRegistration()
    }

    fun setEngineMuted(engine: String, muted: Boolean) {
        preferences.setEngineMuted(engine, muted)
        refreshPushRegistration()
    }

    fun setMutedEngines(engines: Set<String>) {
        preferences.setMutedEngines(engines)
        refreshPushRegistration()
    }

    fun setNotificationFilterMode(mode: NotificationContentFilterMode) {
        preferences.setNotificationFilterMode(mode)
        refreshPushRegistration()
    }

    fun setMutedKeywords(keywords: List<String>) {
        preferences.setMutedKeywords(keywords)
        refreshPushRegistration()
    }

    fun addMutedKeyword(keyword: String) {
        preferences.addMutedKeyword(keyword)
        refreshPushRegistration()
    }

    fun removeMutedKeyword(keyword: String) {
        preferences.removeMutedKeyword(keyword)
        refreshPushRegistration()
    }

    /**
     * Re-send `push.register` after a notification preference changed. The write is
     * already committed; a missing socket or a failed call stays best-effort and
     * must never roll the preference back.
     */
    private fun refreshPushRegistration() {
        if (ownership.current == null) return
        runCatching { registerPush() }
    }

    /**
     * Prefer the local network over the relay, like iOS 0.9.4's transfer setting.
     *
     * Off by default. Turning it on while on a relay socket starts a scan at once,
     * because the operator's intent is the current session, not the next one.
     */
    fun setLocalNetworkFirst(on: Boolean) {
        activity.setLocalNetworkFirst(on)
        _state.update { it.copy(localNetworkFirst = on) }
        if (!on) return
        val host = _state.value.host ?: return
        val socket = ownership.current ?: return
        val welcome = _state.value.welcome ?: return
        maybeSwitchToLan(host, socket, welcome)
    }

    /**
     * Ask the host where it is reachable, and move to a direct socket if one answers.
     *
     * The relay cannot tell a phone its LAN address, so `host.info` is asked over the
     * relay socket that is already up. Each candidate is confirmed with the same
     * unauthenticated `hello` the pairing screen uses: the id must equal the host the
     * phone is already talking to, or a stranger on the network would be adopted.
     */
    // ── relay tier ───────────────────────────────────────────────────────────

    /**
     * Ask the host to put its tunnel on the relay this account's tier pays for.
     *
     * The host has no account identity, so it cannot know whether the phone's plan
     * is paid; the phone asks (`relay.set`) and the host decides — it owns the
     * two-relay allowlist, remembers the choice, and redials its tunnel. The token
     * does not change, so the room does not change: moving relays is a redial, not
     * a re-pairing.
     *
     * Everything here is best effort. A host from before relay tiers answers
     * `NOT_IMPLEMENTED` and is left alone; anything else is a connection failure
     * the next request will surface, and must not take the screen down.
     */
    private suspend fun syncRelayTier(socket: MizarConnection) {
        if (isSelfHosted) return
        val info = runCatching { socket.call<HostInfo>("host.info") }.getOrNull() ?: return
        val relay = info.relay ?: return
        val desired = RelayTier.baseUrl(_state.value.account.isPaid)
        if (RelayTier.canonicalOrigin(relay.url) == desired) {
            // The host is already where it belongs. The phone's stored base URL can
            // still be stale — a fallback may have landed on the alternate relay —
            // so repair that from the host's own answer.
            note("relay: host already on $desired")
            relay.baseUrl?.let { rememberRelayBaseUrl(it) }
            return
        }
        val result = try {
            socket.call<RelaySetResult>("relay.set", payload("url" to jsonString(desired)))
        } catch (error: Throwable) {
            val known = (error as? me.shirazu.mizar.kit.MizarError)?.known
            if (known == me.shirazu.mizar.kit.MizarErrorCode.NOT_IMPLEMENTED) {
                note("relay: host does not implement relay.set")
            } else {
                note("relay: could not move the host to $desired — ${error.message}")
            }
            return
        }
        val baseUrl = result.baseUrl
            ?: _state.value.host?.baseUrl?.let { RelayTier.rebased(it, result.url) }
        note("relay: host moved to ${result.url}")
        baseUrl?.let { rememberRelayBaseUrl(it) }
        scheduleRelayReconnect(baseUrl)
    }

    /** Persist the relay base URL the host reported or promised. */
    private suspend fun rememberRelayBaseUrl(baseUrl: String) {
        val current = _state.value.host ?: return
        if (current.baseUrl == baseUrl) return
        val moved = current.copy(baseUrl = baseUrl)
        runCatching { credentials.save(moved) }
        _state.update { state ->
            state.copy(
                host = moved,
                hosts = state.hosts.map { if (it.hostId == moved.hostId) moved else it },
            )
        }
    }

    /**
     * Redial once the host has had time to move its tunnel.
     *
     * The answer travelled over the tunnel the host is about to replace, and the
     * host waits a beat before moving — dialling too early would reconnect to the
     * relay it is leaving. Only a relayed socket redials: on the LAN the tunnel's
     * relay is irrelevant to this phone.
     */
    private fun scheduleRelayReconnect(baseUrl: String?) {
        if (baseUrl.isNullOrBlank() || _state.value.isLocalNetwork) return
        relaySwitchJob?.cancel()
        relaySwitchJob = viewModelScope.launch {
            delay(RELAY_SWITCH_DELAY_MILLIS)
            // One dial at a time. The host cutting its tunnel usually starts the
            // patient reconnect loop, and two loops racing for the socket would
            // leave whichever finished last as the live one.
            reconnect.cancel()
            val host = _state.value.host ?: return@launch
            note("relay: redialling $baseUrl")
            connect(host, preferred = PairingRoute.Relay(baseUrl))
        }
    }

    /** A `relay.changed` event: another device moved the tunnel this phone stores. */
    private fun applyRelayChanged(data: kotlinx.serialization.json.JsonElement) {
        val changed = runCatching {
            me.shirazu.mizar.kit.WIRE_JSON.decodeFromJsonElement(HostRelay.serializer(), data)
        }.getOrNull() ?: return
        note("relay: another device moved the host to ${changed.url}")
        viewModelScope.launch {
            val baseUrl = changed.baseUrl
                ?: _state.value.host?.baseUrl?.let { RelayTier.rebased(it, changed.url) }
            baseUrl?.let { rememberRelayBaseUrl(it) }
            scheduleRelayReconnect(baseUrl)
        }
    }

    private fun maybeSwitchToLan(
        host: PairedHost,
        socket: MizarConnection,
        welcome: me.shirazu.mizar.kit.ServerFrame.Welcome,
    ) {
        if (!_state.value.localNetworkFirst || _state.value.isLocalNetwork) return
        if (lanSwitchJob?.isActive == true) return
        lanSwitchJob = viewModelScope.launch {
            _state.update { it.copy(lanScanning = true) }
            try {
                val info = runCatching {
                    socket.call<HostInfo>("host.info", timeoutMillis = LAN_PROBE_TIMEOUT_MILLIS)
                }.getOrNull() ?: return@launch
                val addresses = info.addresses ?: return@launch
                for (address in addresses.distinct()) {
                    if (address.isBlank()) continue
                    if (address.startsWith("127.") || address.startsWith("localhost") || address.startsWith("[::1]")) continue
                    if (address == host.authority) continue
                    val probed = probeHostId(address, LAN_PROBE_TIMEOUT_MILLIS)
                    if (probed != welcome.hostId) continue
                    val updated = host.copy(authority = address)
                    val candidateWelcome = runCatching {
                        val candidate = MizarConnection(
                            updated.configurationFor(
                                MizarConnection.Endpoint.Direct(address),
                                appVersion,
                                deviceModel,
                                locale = me.shirazu.mizar.kit.MizarClientLocale.wireCode(
                                    java.util.Locale.getDefault().toLanguageTag(),
                                ),
                            ),
                        )
                        val hello = candidate.connect()
                        if (hello.hostId != welcome.hostId) {
                            runCatching { candidate.disconnect() }
                            null
                        } else {
                            candidate
                        }
                    }.getOrNull() ?: continue
                    // Replace the connection before closing the old socket: a failed
                    // state on a socket that is no longer `connection` must not start a
                    // reconnect loop for the relay we just left.
                    stopWatchers()
                    monitor.stopConnectionWatch()
                    ownership.adopt(candidateWelcome)
                    runCatching { socket.disconnect() }
                    credentials.save(updated)
                    _state.update { current ->
                        current.copy(
                            host = updated,
                            hosts = current.hosts.map { if (it.hostId == updated.hostId) updated else it },
                            welcome = candidateWelcome.welcome,
                            phase = Phase.READY,
                            isLocalNetwork = true,
                            problem = null,
                            connectedAtMillis = System.currentTimeMillis(),
                        )
                    }
                    publishLinkNotice(linkConnectedText(updated, _state.value.latencyMillis))
                    startWatchers(candidateWelcome)
                    watchConnection(candidateWelcome, updated)
                    refreshSessions()
                    if (!isSelfHosted) registerPush(candidateWelcome)
                    // The host forgets which client is on screen when a socket goes
                    // away; the new socket has to say it again.
                    setPresence(foreground)
                    note("switched to LAN at $address")
                    return@launch
                }
                note("LAN scan found no address for ${welcome.hostId}")
            } finally {
                _state.update { it.copy(lanScanning = false) }
            }
        }
    }

    fun setPresence(foreground: Boolean) {
        // Remembered, because a reconnect has to re-assert it: the host forgets which
        // client is on screen the moment the socket drops, and a phone that looks
        // backgrounded gets notifications instead of the inline cards.
        this.foreground = foreground
        // Coming back to the screen is the most common reason the transcript is stale:
        // the process may have been frozen, or the socket paused in the background. One
        // quiet refresh, throttled so a quick app switch does not cost a round trip.
        if (foreground && System.currentTimeMillis() - lastRefreshAt > STALE_MILLIS) {
            refreshConversation()
        }
        if (foreground) {
            val host = _state.value.host
            if (host != null) viewModelScope.launch { pullStash(host) }
            val socket = ownership.current
            val welcome = _state.value.welcome
            if (host != null && socket != null && welcome != null) maybeSwitchToLan(host, socket, welcome)
        }
        viewModelScope.launch {
            val socket = ownership.current ?: return@launch
            runCatching {
                socket.call<AcceptanceResult>("push.presence", buildJsonObject { put("foreground", foreground) })
            }
        }
    }

    // ── internals ───────────────────────────────────────────────────────────

    // ── the monitor ─────────────────────────────────────────────────────────
    //
    // The rules live in ConnectionMonitor: the poll is the heartbeat, two silent polls
    // mean the socket is dead, and only the socket on screen may start a reconnect.
    // What stays here is what each of those facts does to the rest of the app.

    private val monitor = ConnectionMonitor(
        store = store,
        scope = viewModelScope,
        note = ::note,
        dispatcher = Dispatchers.Default,
        pollInteractions = ::refreshInteractionsNow,
        recordLatency = ::recordLatency,
        pollSessions = { refreshSessionsNow() },
        onEvent = { frame ->
            if (frame.name in INTERACTION_EVENTS) refreshInteractionsNow()
            // Narrative pushes are the current host's live process/answer channel;
            // the decoder is in the kit and applies to the event's own session.
            if (frame.name == "narrative.update" || frame.name == "narrative.answer") {
                onNarrativeEvent(frame)
            }
            // The host knows when a turn ends; a connected client should be told, not
            // left to infer it from a list refresh.
            if (frame.name == "turn.settled") onTurnSettled(frame.data)
            // The catalog changed on the computer (a session was created, renamed,
            // archived or settled elsewhere). iOS merges bursts with a 200 ms debounce
            // and a 2 s silence window; doing the same here keeps a busy computer from
            // turning into one `session.list` per event.
            if (frame.name == "session.changed") scheduleCatalogRefresh()
            // Another device asked the host to move its tunnel; the base URL this phone
            // stores has to follow, or the next reconnect dials a relay the host left.
            if (frame.name == "relay.changed") applyRelayChanged(frame.data)
        },
        onSilent = { reason ->
            val host = _state.value.host
            // The host is no longer renewing the interval: keep the state on screen
            // (a failure already happened) but stop pretending it is current.
            stream.markDisconnected()
            publishLiveTurn()
            if (host != null) beginReconnect(host, reason) else ownership.current?.disconnect()
        },
        anythingRunning = {
            notifier.anyRunning() ||
                _state.value.host?.storageKey?.let { activity.hasRunningSessions(it) } == true
        },
        isForeground = { foreground },
    )

    private fun startWatchers(socket: MizarConnection) {
        monitor.start(SocketMonitor(socket), isLive = { ownership.owns(socket) })
    }

    private fun stopWatchers() {
        monitor.stop()
        // A different socket may speak a different host: forget what this one said about
        // session.sync, and the throttle that belonged to it.
        prefetchJob?.cancel()
        syncUnsupported = false
        prefetchedAtMillis = 0L
    }

    /**
     * One line on the device log, under a tag an operator can filter on.
     *
     * The notification path is invisible by construction -- it fires while the app is
     * off screen, so nothing on the display can say whether it ran -- and `logcat -s
     * mizar-notify` is the only way to tell "the host never sent it" from "the app
     * decided not to". Cheap enough to keep, and the alternative is guessing.
     */
    private fun note(message: String) {
        android.util.Log.i("mizar-notify", message)
        val line = "${SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date())}  $message"
        recentNotes.addLast(line)
        while (recentNotes.size > 800) recentNotes.removeFirst()
    }

    /**
     * Write the diagnostics zip and hand it to the caller on the main thread.
     *
     * Built off the UI thread: it reads the whole session list and writes a zip, and
     * a settings button that freezes the screen for that looks broken.
     */
    fun exportLogs(onReady: (File?) -> Unit) {
        val snapshot = _state.value
        val notes = recentNotes.toList()
        val requests = traffic.jsonLines()
        viewModelScope.launch(Dispatchers.IO) {
            val file = runCatching { LogArchive.build(getApplication(), snapshot, notes, requests) }.getOrNull()
            withContext(Dispatchers.Main) { onReady(file) }
        }
    }


    /**
     * Archive a session on the computer, and take it off this phone's list.
     *
     * The host archives without stopping work, so a running session is refused; the
     * refusal is shown in the problem line rather than silently removed. On success
     * the row leaves immediately and the list is re-read, so the workspace counts,
     * the pending set and the stored index agree with the host.
     */
    fun archiveSession(sessionId: String) {
        viewModelScope.launch {
            val socket = ownership.current ?: return@launch
            runCatching {
                socket.call<ArchiveSessionResult>(
                    "session.archive",
                    sessionPayload(sessionId),
                )
            }.onSuccess {
                if (_state.value.selectedSessionId == sessionId) selectSession(null)
                _state.update { current ->
                    current.copy(
                        sessions = current.sessions.filterNot { it.sessionId == sessionId },
                        titles = current.titles - sessionId,
                        modelChoice = current.modelChoice - sessionId,
                    )
                }
                index.regroup()
                index.persist()
                refreshSessionsNow()
            }.onFailure { error ->
                _state.update { it.copy(problem = messageOf(error, addressOf())) }
            }
        }
    }

    /**
     * A turn ended, pushed by the host.
     *
     * This is the signal the polling version was approximating. The host knows exactly
     * when a turn ends, so a connected client is told instead of left to notice a
     * transition on a list refresh -- which is how a completion that happened during a
     * dropped socket was lost. The polling path stays as a fallback for a client that was
     * away when the event fired; both record when they post, so a turn is announced once.
     */
    private suspend fun onTurnSettled(data: kotlinx.serialization.json.JsonElement) {
        val sessionId = (data["sessionId"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
            ?: run { note("settled: no sessionId in the frame"); return }
        // The turn this card reports on is over: take it down before anything else,
        // so a slow refresh below cannot leave it up on the lock screen.
        liveTurn.forget(sessionId)
        // Before any decision about the notice: the transcript is stale the moment the
        // turn ends, in the foreground as much as in the background. A refresh that
        // only happened off screen is what left the row saying "running" while the
        // operator watched it finish.
        afterTurnSettled(sessionId)
        notifier.announceSettled(sessionId)
    }

    private fun addressOf(): String? = _state.value.host?.let { it.authority ?: it.baseUrl }

    private fun messageOf(error: Throwable, address: String?, throughRelay: Boolean = false): String {
        // A refused credential gets the phrasing that names the action (pair again),
        // not the host's terse "unknown or revoked token", which reads like a bug.
        if (error.isRepairNeeded()) {
            return diagnosisText(Diagnoses.of(error, address, throughRelay = throughRelay))
        }
        val mizar = error as? me.shirazu.mizar.kit.MizarError
        if (mizar != null) return mizar.message
        return diagnosisText(Diagnoses.of(error, address, throughRelay = throughRelay))
    }

    /** The address an endpoint dials, for a diagnosis that names it. */
    private fun addressOf(endpoint: MizarConnection.Endpoint): String = when (endpoint) {
        is MizarConnection.Endpoint.Direct -> endpoint.authority
        is MizarConnection.Endpoint.Relay -> endpoint.baseUrl
    }

    /**
     * The diagnosis in the operator's language.
     *
     * The kit phrases an English one for callers that have no resources. This app does,
     * and the single message shown when nothing works is the worst place in the app for
     * a second language -- it was the one screen still reading English on a Chinese
     * phone. Kept here rather than in `mizarkit` because the kit has no resources and
     * is shared with a platform that phrases its own.
     */
    private fun diagnosisText(diagnosis: Diagnosis): String {
        val context = getApplication<Application>()
        return when (diagnosis) {
            is Diagnosis.OutsideTailnet ->
                context.getString(R.string.diagnosis_outside_tailnet, diagnosis.authority)

            is Diagnosis.TailnetPeerSilent ->
                context.getString(R.string.diagnosis_tailnet_silent, diagnosis.authority)

            is Diagnosis.RelayRoomEmpty ->
                context.getString(R.string.diagnosis_relay_room_empty)

            is Diagnosis.Silent ->
                context.getString(R.string.diagnosis_silent, diagnosis.authority)

            Diagnosis.Offline -> context.getString(R.string.diagnosis_offline)

            is Diagnosis.RequiresRepairing ->
                if (diagnosis.authority.isEmpty()) {
                    context.getString(R.string.diagnosis_repair_no_address)
                } else {
                    context.getString(R.string.diagnosis_repair, diagnosis.authority)
                }

            is Diagnosis.UnknownHost ->
                context.getString(R.string.diagnosis_unknown_host, diagnosis.authority)

            is Diagnosis.Other -> diagnosis.detail
        }
    }

    /** The host answered and refused this phone: retrying cannot fix that. */
    private fun Throwable.isRepairNeeded(): Boolean =
        this is me.shirazu.mizar.kit.MizarError && requiresRepairing

    private fun payload(vararg members: Pair<String, kotlinx.serialization.json.JsonElement>): JsonObject =
        buildJsonObject { for ((key, value) in members) put(key, value) }

    /** The `{"sessionId": ...}` payload shared by session-only requests. */
    private fun sessionPayload(sessionId: String): JsonObject =
        parseCoreObject(withCore { core -> core.sessionIdJson(sessionId) })
            ?: payload("sessionId" to jsonString(sessionId))

    /**
     * The address every page read starts with.
     *
     * A delegated child is not addressable as a session: the host answers
     * `session/agent-busy` before it touches the log, so the parent has to travel
     * with the request (plugin 0.8.9 rebuilds the subagent address from it). A fork
     * carries a parent and is not a child -- see [me.shirazu.mizar.kit.SessionLineage].
     */
    private fun pageAddress(sessionId: String): Array<Pair<String, kotlinx.serialization.json.JsonElement>> =
        buildList {
            add("sessionId" to jsonString(sessionId))
            me.shirazu.mizar.kit.SessionLineage.parentOf(_state.value.sessions, sessionId)
                ?.let { add("parentSessionId" to jsonString(it)) }
        }.toTypedArray()

    fun dismissProblem() {
        _state.update { it.copy(problem = null) }
    }

    // ── announcements and surveys ───────────────────────────────────────────
    //
    // Both are account features served by the relay, not by the computer: the
    // announcement socket is its own WebSocket and the survey list is HTTP. They are
    // built last in the class so every field they read already exists.

    private val announcementClient = AnnouncementClient(
        accountBaseUrl = BuildConfig.ACCOUNT_BASE_URL,
        pollFallback = accountClient::announcements,
    )

    private val announcements = AnnouncementCoordinator(
        seen = AnnouncementPreferenceStore(getApplication<Application>()),
        scope = viewModelScope,
        feed = AnnouncementFeed { token -> announcementClient.events(token) },
        poll = { token -> announcementClient.poll(token) },
    )

    /** The banner on screen and what waits behind it. */
    val announcementBanner: StateFlow<AnnouncementBannerState> = announcements.state

    private var foregroundForAnnouncements = false

    /**
     * MainActivity tells the announcements whether a person is looking.
     *
     * A socket held while the app is in the background is a socket the system will
     * kill anyway; stopping it here is what makes the reconnect-on-resume path the
     * one that catches a banner created while the phone was away.
     */
    fun announcementsForeground(active: Boolean) {
        foregroundForAnnouncements = active
        announcements.update(_state.value.account.session?.token, active)
    }

    fun dismissAnnouncement() = announcements.dismiss()

    /** A banner's button, routed to the screen it names. */
    fun handleAnnouncementAction(action: AnnouncementAction) {
        when (action) {
            is AnnouncementAction.Settings ->
                openSettingsTopic(runCatching { SettingsTopic.valueOf(action.shelf.name) }.getOrNull())
            AnnouncementAction.Account -> openAccountScreen()
            is AnnouncementAction.External -> openBrowser(action.url)
        }
    }

    // The settings window lives in the sidebar's own state; a banner needs a way to
    // ask it to open on one page. A one-shot flow keeps the side effect out of the
    // banner and leaves the sidebar the owner of what is on screen.
    private val _settingsTopic = MutableStateFlow<SettingsTopic?>(null)
    val settingsTopic: StateFlow<SettingsTopic?> = _settingsTopic.asStateFlow()

    fun openSettingsTopic(topic: SettingsTopic?) {
        _settingsTopic.value = topic
    }

    fun consumeSettingsTopic() {
        _settingsTopic.value = null
    }

    private val surveys = SurveyCoordinator(
        api = accountClient,
        scope = viewModelScope,
        text = strings,
        token = { _state.value.account.session?.token },
        // Paid days change the plan: the profile on screen is re-read, never patched.
        onPlanChanged = { refreshAccount() },
    )

    /** The surveys sheet's own state. */
    val surveyState: StateFlow<SurveysUiState> = surveys.state

    fun openSurveys() = surveys.open()
    fun closeSurveys() = surveys.close()

    /** The sheet body needs the coordinator itself (list, detail, submit). */
    internal val surveysCoordinator: SurveyCoordinator get() = surveys

    init {
        // Pages owned by root-level state suspend the tour; local Compose popovers
        // report their own blockers through LocalInterfaceTourCoordinator.
        viewModelScope.launch {
            combine(store.state, surveys.state) { state, survey -> state to survey }
                .collect { (state, survey) ->
                    interfaceTour.setBlocker(InterfaceTourBlocker.ONBOARDING, state.onboardingOpen)
                    interfaceTour.setBlocker(
                        InterfaceTourBlocker.PREVIEW,
                        state.filePreview.open || state.previewDiffOpen,
                    )
                    interfaceTour.setBlocker(
                        InterfaceTourBlocker.PENDING_DIALOG,
                        state.pendingNameHostId != null ||
                            state.account.screenOpen ||
                            state.account.redeemOpen ||
                            survey.open,
                    )
                    interfaceTour.setBlocker(
                        InterfaceTourBlocker.AGENT_SWITCH_LOADING,
                        state.agentSwitch != null,
                    )
                }
        }
        // Keep the session files page folded whenever the open session's turns,
        // narrative, workspace Git paths, host or preview state change. Cache
        // mutations also call refreshSessionFiles directly.
        viewModelScope.launch {
            store.state
                .map { state ->
                    SessionFilesFoldKey(
                        sessionId = state.selectedSessionId,
                        hostId = state.host?.hostId,
                        turns = state.turns,
                        narrative = state.narrative,
                        sessionCwd = state.sessions
                            .firstOrNull { it.sessionId == state.selectedSessionId }
                            ?.cwd,
                        hostHome = state.welcome?.home,
                        gitEntries = state.workspaceGitDetail?.entries,
                        previewOpen = state.filePreview.open,
                        previewSessionId = state.filePreview.sessionId,
                        previewHostId = state.filePreview.hostId,
                        previewPath = state.filePreview.path,
                        previewLoading = state.filePreview.loading,
                        previewFailure = state.filePreview.failure,
                    )
                }
                .distinctUntilChanged()
                .collect { refreshSessionFiles() }
        }
    }

    private companion object {
        /** The synthetic host id the on-device agent reports as. */
        const val LOCAL_HOST_ID = "local-agent"

        /** The five names that all mean "the pending set changed": refresh it. */
        val INTERACTION_EVENTS = setOf(
            "interactions.changed",
            "approval.request",
            "approval.resolved",
            "question.request",
            "question.resolved",
        )

        /** How long one LAN probe gets before the next address is tried. */
        const val LAN_PROBE_TIMEOUT_MILLIS = 4_000L

        /** Events in a burst become one catalog read after this much quiet. */
        const val CATALOG_MERGE_MILLIS = 250L

        /** ...and no more than one catalog read per this window, however long the burst. */
        const val CATALOG_SILENCE_MILLIS = 2_000L

        /**
         * How long the host gets to move its tunnel before this phone redials.
         *
         * The `relay.set` answer travels over the tunnel being replaced, and the
         * host waits 250 ms before cutting it; a little more than that, and the new
         * relay is already listening for this room.
         */
        const val RELAY_SWITCH_DELAY_MILLIS = 700L

        /** How long a fresh socket gets to answer the scope-confirming `host.info`. */
        const val SCOPE_INFO_TIMEOUT_MILLIS = 15_000L

        /** The transcript page an open session starts with. */
        const val FULL_PAGE = CONVERSATION_FULL_PAGE

        /**
         * What a refresh asks for.
         *
         * A refresh is a delta, not a reload: the merge keeps everything already held, so
         * asking for the last few dozen messages is enough -- and over a tunnel it is the
         * difference between a refresh that feels immediate and one that feels broken.
         */
        const val REFRESH_PAGE = CONVERSATION_REFRESH_PAGE

        /** How stale the screen may get before returning to it triggers a refresh. */
        const val STALE_MILLIS = 15_000L

        /** How many messages one prefetched page carries. */
        const val PREFETCH_MESSAGES = 24

        /** Byte ceiling for the whole prefetch batch; the host clamps it to 16 KiB..800 KiB. */
        const val PREFETCH_MAX_BYTES = 512 * 1024

        /** At most one prefetch batch per this interval, whichever refresh triggered it. */
        const val PREFETCH_INTERVAL_MILLIS = 60_000L

        /** How much the round trip has to move before the notice is worth rewriting. */
        const val LATENCY_NOTICE_STEP_MILLIS = 20L

    }
}

/**
 * SharedPreferences adapter for the pure [InterfaceTourKeyValue] seam.
 * Malformed stored types read as absent rather than crashing launch.
 */
private class SharedPreferencesInterfaceTourKeyValue(application: Application) : InterfaceTourKeyValue {
    private val prefs = application.getSharedPreferences("mizar-interface-tour", android.content.Context.MODE_PRIVATE)

    override fun getBoolean(key: String, default: Boolean): Boolean =
        runCatching { prefs.getBoolean(key, default) }.getOrDefault(default)

    override fun getString(key: String): String? =
        runCatching { prefs.getString(key, null) }.getOrNull()

    override fun putBoolean(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
    }

    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }
}
