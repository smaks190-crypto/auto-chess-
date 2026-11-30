# Android architecture — navigation index

Actual project: Kotlin, Android SDK 36 build, JDK 17 / Gradle 8.13 in CI. Package dev.nox.local; local Dev variant dev.nox.local.dev. Target physical phone Samsung S24 SM-S921B. Paths below under app/src/main/java/dev/nox/local/ unless specified.

| Area | Start here |
|---|---|
| Main chat, WebView/native bridge and foreground routing | MainActivity.kt, ObsidianHost.kt, ObsidianCommand.kt; app/src/main/assets/obsidian/index.html |
| System assistant and compact voice panel | NoxSystemAssistant.kt, AssistantVoiceCommand.kt, AssistantLaunchGate.kt |
| Service, request lifecycle, model and voice | NoxService.kt, RequestRouter.kt, LocalModel.kt, PlannerSession.kt |
| Local Vosk ASR, voice amplitude and wake | SilentRecognizer.kt, VoiceMeter.kt, WakeWordPolicy.kt, VoiceLoopPolicy.kt |
| Agent planning and tool protocol | AgentCore.kt, AgentProtocol.kt, GoalState.kt, SearchNavigation.kt, TelegramDraft.kt |
| Android accessibility and execution | AndroidAgentTools.kt, NoxNavigationService (locate declaration), UiSafety.kt, EffectCheck.kt, AgentPermissionPolicy.kt, AgentActionGate.kt |
| Device telemetry and model storage | DeviceTelemetry.kt, ModelStorage.kt, ModelDownload.kt, ResidentModel.kt |
| Visual observation | PerceptionService.kt, PerceptionBuffer.kt, UiChangeRelay.kt |
| F1 observation stability and diagnostics | ScreenDiagnostics.kt, ArithmeticStability.kt, ObservationVersions.kt, AgentTrace.kt, AgentTraceJournal.kt; docs/f1-acceptance-ru.md |
| Tests / CI | app/src/test/java/dev/nox/local/, .github/workflows/android.yml (read-only for agents) |

Model-based ordinary requests are distinct from narrow deterministic, independently verified operations. AndroidAgentTools owns fresh screen snapshots and actual actions; the model does not authorize them. The compact panel does not open N.O.X. chat automatically. Explicit unlocked device-control commands hand off to the guarded agent after the panel has been hidden; only requested app navigation is allowed. Ordinary chat answers remain in the panel. Exact supported current-chat Telegram drafting uses observe → type → independent verification, no model call. See source for lifecycle and exact predicates.

Older README.md and docs/agent-core.md describe earlier implementations; consult code and PROJECT_STATE before relying on them. Existing docs/adb-runner.md, docs/s24-check-ru.md, docs/obsidian-preview.md contain specialized workflows.

## Chat architecture, first migration

Reference patterns: public OpenAI Responses conversation state/function outputs/streaming; Gemini Interactions streaming and history; Open WebUI persistent messages and branching. Proprietary product internals are not assumed. N.O.X. keeps LiteRT/Gemma on-device. The new ChatArchive SQLite layer separates durable conversation storage from execution; each chat and message has a stable identity and each write/migration is transactional. The service routes current input to existing native/public tools, guarded agent, or local model. No private history enters keyguard or network requests. ConversationContext uses a conservative character budget compatible with the existing 4000-char prompt guard, preserving recent full turns as space permits; failed/stopped responses are excluded. UI streams partial text, preserves older dialogs and loads earlier messages on demand. Future stages: typed run/message events with request IDs, model adapter interface, tool result/source metadata, token-aware summarization, editing/branching/regenerate (chat-only; never replay mutations). No cloud service added in this stage.

### Independent chat branches (schema v2)
An explicit edit or regeneration creates a new chat containing the prefix before the selected user request and a copy of that request (or edited text). The original chat is untouched. Migration marks all historical replies as unknown/other. Only actual completed text-only model replies are marked chat, permitting regeneration. Branch generation calls the local model directly, with no native commands, network calls, screen capture, attachments or agent tools. A later normal send in the new branch uses the ordinary guarded router. UI message identifiers are strict positive decimal strings. Parent chat/message metadata is informational, not a cascading dependency.


## ChatGPT Plan and task recovery

N.O.X. uses the system browser for the documented Sign in with ChatGPT flow. A loopback callback belongs to one authorization attempt. The app checks PKCE, callback state, token permissions and signed identity before saving credentials in an Android Keystore-encrypted record. Agent mode can opt into the selected account model. The cloud planner gets the current request and a capability projection assembled from current observations. Chat history, raw screen text and images stay on the handset. Deterministic tools, dispatch authorization and postcondition checks run locally.

The composer button beside the microphone opens one model list and the reasoning controls for the pending selection. Cloud reasoning levels are advertised by the provider. Auto omits the reasoning override. The confirmed choice drives ordinary chat and model-based planning, with separate consent for cloud planning of device actions. Ordinary GPT chat can send bounded, complete recent text pairs belonging to the same signed-in registration and current chat. Local messages, incomplete replies, tool outcomes and messages from another registration are excluded. The registration marker stays in local storage. Device commands with independently supported verification still use the local executor. Settings provide sign-in, cloud action consent, connectivity diagnostics, and local runtime and file controls.

The separate task journal records the current chat, the request and provider, and writes mutation intent before dispatch. A pending intent survives a process restart as an uncertain outcome. N.O.X. never replays a pending mutation. A previously observed launch can be independently verified against a fresh foreground observation. Tasks interrupted before any mutation may resume from the Actions screen after the user opens N.O.X. and it rechecks the task scope and permissions. For exact calculator work, a positively observed expression prefix containing its binary operator can also be checkpointed. On explicit resume the user has 15 seconds to bring the already authorized Calculator to the foreground. A fresh exact prefix match is required before running only the remaining verified keys. Locking pauses durable work, while an explicit stop closes it. Losing the connection can briefly pause cloud planning. Verified local actions retain the existing foreground service and stop affordance.
