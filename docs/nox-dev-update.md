# N.O.X. Dev update candidate

Local administrator tool, NOT installed or registered in production MCP. The deployed server 1.8.1 rejects new modules outside its update allowlist. Do not execute code from a remotely writable workspace or bypass local approval via UI/ADB. Keep reviewed installer and existing sign-nox-dev.sh in a locally approved directory that remote tools cannot modify. Never provision a replacement signing key for an installed application.

Requires Python 3.11+, authenticated local gh, adb, aapt, apksigner, bash, existing single-APK Dev installation and existing Dev signing identity. No credentials in the repository or reports. Verify these prerequisites locally. Run without --apply for a read-only preparation check; --apply is local administrator authorization. Planned separately authorized MCP operation accepts only run ID and current PR head SHA, no arbitrary paths, URLs or shell commands. Existing server update approval stays unchanged.

The candidate verifies the fixed repo/branch/PR, successful workflow, expected artifact, archive digest, package, signer and nondecreasing versionCode; installs with -r and checks actual installed APK. Unknown install outcome latches until locally reconciled; no automatic retry, data clearing or uninstall. Successful CI is not a substitute for source review; authorizing branch updates trusts its writers. Actual GitHub CLI format, environment, signing and device behavior remain unverified.

Tests: cd scripts && python -m unittest -v test_nox_dev_update. External commands mocked. Not part of existing Android workflow. Original candidate 13 tests passed in isolated Python environment. No live install performed.

F0 baseline eb5d7e5 / CI 46459389527 passed; physical acceptance pending. Local worktree is dirty and must be preserved.
