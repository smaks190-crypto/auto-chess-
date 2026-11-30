#!/usr/bin/env python3
"""Local-admin-only candidate for a narrowly authorized N.O.X. Dev update tool."""
import argparse
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import selectors
import subprocess
import time
import tempfile
import zipfile

REPO = 'smaks190-crypto/auto-chess-'
BRANCH = 'chatgpt/nox-agent-core'
PACKAGE = 'dev.nox.local.dev'
ARTIFACT = 'nox-dev-for-local-signing'
WORKFLOW = '.github/workflows/android.yml'
LIMIT = 256 * 1024 * 1024

def require(ok, message):
    if not ok:
        raise RuntimeError(message)

def run(*argv, timeout=60):
    # Never echo command output/errors containing local account details.
    p = subprocess.run(argv, capture_output=True, timeout=timeout, check=False)
    require(p.returncode == 0, f'{Path(argv[0]).name} failed ({p.returncode})')
    return p.stdout.decode('utf-8', errors='replace')

def api(path):
    return json.loads(run('gh', 'api', path))

def validate_run(run_id, sha, pr, workflow):
    require(re.fullmatch(r'[0-9a-f]{40}', sha), 'Invalid commit SHA')
    require(pr['number'] == 5 and pr['state'] == 'open', 'PR not open')
    require(pr['head']['ref'] == BRANCH and pr['head']['sha'] == sha and
            pr['head']['repo']['full_name'] == REPO, 'PR head mismatch')
    require(workflow['id'] == run_id and workflow['head_sha'] == sha and
            workflow['head_branch'] == BRANCH and workflow['path'] == WORKFLOW and
            workflow['event'] == 'pull_request' and workflow['status'] == 'completed' and
            workflow['conclusion'] == 'success' and
            workflow['head_repository']['full_name'] == REPO, 'Untrusted or unsuccessful CI run')

def choose_artifact(items):
    matches = [a for a in items if a['name'] == ARTIFACT and not a['expired']]
    require(len(matches) == 1, 'Expected one live Dev artifact')
    a = matches[0]
    require(re.fullmatch(r'sha256:[0-9a-f]{64}', a.get('digest') or ''), 'Artifact digest absent')
    require(0 < a['size_in_bytes'] <= LIMIT, 'Artifact too large')
    return a

def digest(path):
    with path.open('rb') as f:
        return hashlib.file_digest(f, 'sha256').hexdigest()

def extract_apk(archive, target, expected):
    require(archive.stat().st_size <= LIMIT and digest(archive) == expected, 'Artifact digest mismatch')
    with zipfile.ZipFile(archive) as z:
        entries = [i for i in z.infolist() if not i.is_dir()]
        require(len(entries) == 1 and entries[0].filename == 'app-dev.apk', 'Unexpected archive contents')
        require(0 < entries[0].file_size <= LIMIT, 'APK too large')
        with z.open(entries[0]) as src, target.open('xb') as dst:
            remaining = LIMIT
            while chunk := src.read(1024 * 1024):
                remaining -= len(chunk)
                require(remaining >= 0, 'APK size limit exceeded')
                dst.write(chunk)

def apk_info(path):
    s = run('aapt', 'dump', 'badging', str(path))
    m = re.search(r"^package: name='([^']+)' versionCode='([0-9]+)'", s, re.M)
    require(m is not None, 'Missing APK metadata')
    return m.group(1), int(m.group(2))

def cert(path):
    s = run('apksigner', 'verify', '--verbose', '--print-certs', str(path))
    matches = re.findall(r'^Signer #[0-9]+ certificate SHA-256 digest: ([0-9a-fA-F]{64})$', s, re.M)
    require(len(matches) == 1, 'Expected one verified signer')
    return matches[0].lower()

def check_update(installed, candidate, installed_cert, candidate_cert):
    require(installed[0] == candidate[0] == PACKAGE, 'Wrong application package')
    require(candidate[1] >= installed[1], 'Version downgrade refused')
    require(installed_cert == candidate_cert, 'Signing certificate mismatch')

def adb_device():
    entries = [line.split() for line in run('adb', 'devices').splitlines()[1:] if line.strip()]
    require(len(entries) == 1 and len(entries[0]) >= 2 and entries[0][1] == 'device', 'Expected one authorized ADB device')
    return ('adb', '-s', entries[0][0])

def pull_installed(adb, path):
    paths = run(*adb, 'shell', 'pm', 'path', PACKAGE).strip().splitlines()
    require(len(paths) == 1 and paths[0].startswith('package:/') and paths[0].endswith('/base.apk'),
            'Expected an existing single-APK Dev installation')
    run(*adb, 'pull', paths[0][len('package:'):], str(path), timeout=120)

def download(artifact_id, target):
    require(isinstance(artifact_id, int) and artifact_id > 0, 'Invalid artifact ID')
    # gh handles its own authenticated GitHub redirect; no URL/token from caller.
    with target.open('xb') as f:
        p = subprocess.Popen(['gh', 'api', f'repos/{REPO}/actions/artifacts/{artifact_id}/zip'],
                             stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
        try:
            size = 0
            deadline = time.monotonic() + 180
            with selectors.DefaultSelector() as selector:
                selector.register(p.stdout, selectors.EVENT_READ)
                while True:
                    remaining = deadline - time.monotonic()
                    require(remaining > 0 and selector.select(remaining), 'Artifact download timed out')
                    chunk = os.read(p.stdout.fileno(), 1024 * 1024)
                    if not chunk:
                        break
                    size += len(chunk)
                    require(size <= LIMIT, 'Download size limit exceeded')
                    f.write(chunk)
            require(p.wait(timeout=max(0.1, deadline - time.monotonic())) == 0, 'Artifact download failed')
        finally:
            if p.poll() is None:
                p.kill()
                p.wait()

def update(run_id, sha, apply=False, pending_path=None):
    # Only a locally reviewed copy of this script and the existing signer may be deployed.
    signer = Path(__file__).resolve().with_name('sign-nox-dev.sh')
    require(signer.is_file(), 'Trusted local signing script missing')
    prefix = f'repos/{REPO}'
    def verify_head():
        validate_run(run_id, sha, api(prefix + '/pulls/5'), api(prefix + f'/actions/runs/{run_id}'))
    verify_head()
    artifact = choose_artifact(api(prefix + f'/actions/runs/{run_id}/artifacts')['artifacts'])
    with tempfile.TemporaryDirectory(prefix='nox-dev-update-') as tmp:
        root = Path(tmp)
        archive, unsigned, signed = (root / x for x in ('artifact.zip', 'app-dev.apk', 'signed.apk'))
        download(artifact['id'], archive)
        extract_apk(archive, unsigned, artifact['digest'].split(':', 1)[1])
        unsigned_info = apk_info(unsigned)
        require(unsigned_info[0] == PACKAGE, 'Wrong unsigned package')
        adb = adb_device()
        before = root / 'installed.apk'
        pull_installed(adb, before)
        run('bash', str(signer), str(unsigned), str(signed), timeout=180)
        old, new = apk_info(before), apk_info(signed)
        require(new == unsigned_info, 'Signing changed APK identity')
        check_update(old, new, cert(before), cert(signed))
        expected = digest(signed)
        report = {'commit': sha, 'run': run_id, 'package': PACKAGE, 'oldVersion': old[1],
                  'newVersion': new[1], 'signedSha256': expected, 'status': 'PREPARED'}
        if not apply:
            return report  # No installation, no persistent staging.
        verify_head()  # Abort if branch changed during download/signing.
        installed_hash = digest(before)
        if pending_path is not None and pending_path.exists():
            previous = json.loads(pending_path.read_text())
            require(installed_hash == previous.get('signedSha256'),
                    'Previous install unresolved: local inspection required; no retry')
            pending_path.unlink()
        if installed_hash == expected:
            return dict(report, status='ALREADY_INSTALLED')
        if pending_path is not None:
            with pending_path.open('x') as pending:
                json.dump(report, pending)
                pending.flush()
                os.fsync(pending.fileno())
        # No downgrade, uninstall, clear-data, permission grants or retry.
        install_error = False
        try:
            run(*adb, 'install', '-r', str(signed), timeout=180)
        except (RuntimeError, subprocess.TimeoutExpired):
            install_error = True
        try:
            after = root / 'after.apk'
            pull_installed(adb, after)
            verified = digest(after) == expected and apk_info(after) == new and cert(after) == cert(signed)
        except Exception:
            verified = False
        if verified and pending_path is not None:
            pending_path.unlink()
        return dict(report, status='INSTALLED_VERIFIED' if verified else 'UNKNOWN_NO_RETRY',
                    installReportedError=install_error)

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('run_id', type=int)
    p.add_argument('sha')
    p.add_argument('--apply', action='store_true', help='Local operator authorizes an in-place install')
    args = p.parse_args()
    os.umask(0o077)
    lock_dir = Path.home() / '.nox-dev-update'
    lock_dir.mkdir(mode=0o700, exist_ok=True)
    with (lock_dir / 'lock').open('a') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        result = update(args.run_id, args.sha, args.apply, lock_dir / 'pending.json')
        print(json.dumps(result))
        return 2 if result['status'] == 'UNKNOWN_NO_RETRY' else 0

if __name__ == '__main__':
    raise SystemExit(main())
