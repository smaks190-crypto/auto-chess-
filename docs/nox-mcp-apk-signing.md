# N.O.X. Phone MCP 1.8.2 — штатная подпись Dev APK

Status: staged on S24, local interactive approval required. No deployed source changed; no APK signing or installation performed by this candidate yet.

## Interface
- MCP tool apk_sign(run_id: integer, commit_sha: full lowercase SHA).
- MCP tool apk_sign_status().
- Compatible shell aliases: ["nox","apk","sign","CI_RUN_ID","COMMIT_SHA"], ["nox","apk","status"]. Neither needs NOX_FULL_SHELL.
- One active job; duplicate requests return recorded status; pending CI returns WAITING_FOR_CI and requires a new explicit request. Interrupted/unknown job is not automatically repeated. SIGNED means the output digest and existing signer have been checked, not installed. No install or arbitrary file/path/URL/shell option.

The operation is fixed to smaks190-crypto/auto-chess-, open PR #5, chatgpt/nox-agent-core current head and successful pull_request workflow .github/workflows/android.yml. Only nox-dev-for-local-signing artifact, SHA-256 verified, archive contains exactly app-dev.apk. Checks APK package, version (no downgrade), single existing signer, pinned reviewed local signing helper and matching local signing identity before signing; verifies signed APK and PR head again. Uses existing authenticated gh in Debian through proot, existing Termux apksigner and sign-nox-dev.sh. The signed artifact stays in service-state/apk-signing/signed.apk outside MCP workspace; only job metadata is returned. Signing keys remain local. The new interface does not need or expand unrestricted shell access; if full shell is separately enabled, it is not a security boundary against arbitrary shell access.

## Deployment
Patch against the actual deployed 1.8.1 server: scripts/nox-mcp-apk-signing.patch. SHA256 d41bc65fc8c8ad6c93f1336646dc3e388795161c7a2cb0c8b6562d03c032052a. Review patch before applying. Stage only through existing stage_update; never execute remotely writable code as an administrator or bypass local approval. Three staged modules:
- maintenance.py: 7966f7ae636b4777e6cb165f76f2ab570330a938efa1eda83a8cafa97bc192bb
- server.py: 4604bc75a58a3cb015b78b72b35057f16baaa8570eeb00fafc332766c5f47f07
- test_maintenance.py: ba7dea82918162b08a02ba5de6ac7cd44992832434f53aa8c0ab75c3e114faf0

Local Termux: python ~/nox-phone-mcp/approve_update.py ; review listed hashes, type APPLY locally. Existing approval performs rollback if tests fail and requests supervised restart. Then verify server_info version 1.8.2, tools list and status. Reconnect connector only if tool discovery is cached; shell alias works with existing schema.

## Tests
9 standalone mocked signing tests and 16 integrated maintenance tests passed in actual Termux Python 3.13.13 (includes existing six maintenance tests and ten new signing/dispatch tests). Staged server, maintenance and tests compiled. Read-only real APK inspection: dev.nox.local.dev versionCode 52, SHA256 5a24ede67e5771409cd574f6ff3d478bda355a79221a65614cfe11d0518ebdf3; installed signer matches existing local signing certificate. Real GitHub CLI access verified in Debian, no aapt available, strict bounded binary manifest parser validated against actual installed APK. Real download/signing end-to-end remains pending approval. Signing-only; installation requires its own separate authorized operation.

Current Android F3b e3074f1 / CI 46579081737 success. Keep Android branch HEAD unchanged so that signed artifact remains valid. This tooling is tracked separately on chatgpt/nox-mcp-apk-signing.

## Local failed-job reconciliation
`reconcile_failed_apk.py` is a standalone local-only helper, placed beside deployed `maintenance.py`. Run `python ~/nox-phone-mcp/reconcile_failed_apk.py` in the phone terminal. It requires a real TTY and explicit `RETRY`, takes the existing job lock, accepts only FAILED_NO_INSTALL, revalidates the current successful PR/CI artifact, pinned signer, installed package, certificate and equality of previous signed APK to installed APK, and atomically archives the failed status without deleting it. It does not sign, install, alter grants or keys, or handle interrupted/uncertain jobs. After explicit local reconciliation, use the normal MCP signing request again. No change to active MCP server code.
