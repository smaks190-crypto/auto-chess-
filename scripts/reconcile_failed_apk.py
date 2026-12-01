#!/usr/bin/env python3
"""Local-only reconciliation of a FAILED_NO_INSTALL signing job.

Never runs the signer, clears a running/unknown job, or installs an APK.
Preserves the failed record; the normal MCP request may then be issued again.
Run next to the deployed maintenance.py, on the phone's local terminal.
"""
import fcntl
import json
import os
from pathlib import Path
import sys
import tempfile
import uuid


def require(condition, message):
    if not condition:
        raise ValueError(message)


def failed_job(path, package):
    require(path.is_file() and not path.is_symlink(), "Missing or unsafe status file")
    state = json.loads(path.read_text())
    require(state.get("status") == "FAILED_NO_INSTALL", "Only FAILED_NO_INSTALL may be reconciled")
    require(state.get("package") == package and state.get("installed", False) is False,
            "Unexpected package or installation status")
    return state


def archive_failed(path, expected, package):
    require(failed_job(path, package) == expected, "Job state changed")
    archive = path.with_name("failed-" + str(expected["run"]) + "-" + uuid.uuid4().hex + ".json")
    require(not archive.exists(), "Archive already exists")
    os.rename(path, archive)
    return archive


def reconcile(m):
    state = m.APK_SIGNER._root()
    lock_path = state / "lock"
    require(not lock_path.is_symlink(), "Unsafe lock")
    with lock_path.open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        status = state / "status.json"
        previous = failed_job(status, m.APK_PACKAGE)
        run, sha = previous["run"], previous["commit"]
        m.apk_validate_identity(run, sha)
        prefix = "repos/" + m.APK_REPO

        def verify_ci():
            m.apk_validate_run(run, sha, m.apk_api(prefix + "/pulls/5"),
                               m.apk_api(prefix + f"/actions/runs/{run}"))
            m.apk_choose_artifact(m.apk_api(prefix + f"/actions/runs/{run}/artifacts")["artifacts"])

        verify_ci()
        signer = m.HOME / "sign-nox-dev.sh"
        require(signer.is_file() and not signer.is_symlink() and
                m.apk_digest(signer) == m.APK_SIGNER_SCRIPT_SHA, "Signer integrity mismatch")
        with tempfile.TemporaryDirectory(prefix="reconcile-", dir=state) as directory:
            installed = Path(directory) / "installed.apk"
            m.apk_pull(m.apk_device(), installed)
            require(m.apk_info(installed)[0] == m.APK_PACKAGE, "Wrong installed package")
            cert = m.apk_cert(installed)
            require(cert == (m.HOME / ".nox-dev-signing/certificate.sha256").read_text().strip().lower(),
                    "Installed certificate mismatch")
            old = state / "signed.apk"
            require(old.is_file() and not old.is_symlink() and
                    m.apk_digest(old) == m.apk_digest(installed),
                    "Previous signed file does not match installed APK")
        print(f"Failed job {run}, commit {sha[:12]}. Previous installed APK verified.")
        print("Only archive the failure record; no signing or installation will be performed.")
        if input("Type RETRY to authorize a fresh standard signing request: ").strip() != "RETRY":
            print("Cancelled; nothing changed.")
            return 1
        verify_ci()
        archive = archive_failed(status, previous, m.APK_PACKAGE)
        print("Failure record preserved:", archive.name)
        print("Ready for the normal MCP signing request.")
        return 0


def main():
    if not sys.stdin.isatty() or not sys.stdout.isatty():
        print("Local interactive terminal required.")
        return 2
    try:
        import maintenance
        return reconcile(maintenance)
    except Exception as exc:
        # Never print command output, credentials, or key material.
        print("Reconciliation refused:", type(exc).__name__)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
