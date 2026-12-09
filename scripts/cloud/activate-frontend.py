"""Atomically publish static files while retaining the running cloud backend."""
import argparse
import fcntl
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import subprocess
import tarfile
from datetime import datetime, timezone

BASE = Path('/opt/jianxin')
SERVICES = ('jianxin', 'mysql', 'nginx', 'fail2ban')


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def command(args):
    result = subprocess.run(args, capture_output=True, timeout=30)
    if result.returncode:
        raise RuntimeError('Failed operation: ' + Path(args[0]).name)
    return result.stdout


def service_state():
    return {name: {
        'state': command(['systemctl', 'is-active', name]).decode().strip(),
        'pid': command(['systemctl', 'show', name, '--property=MainPID', '--value']).decode().strip(),
    } for name in SERVICES}


def https(path):
    return command(['curl', '--silent', '--show-error', '--fail', '--max-time', '15',
        '--cacert', '/etc/jianxin/tls/server.crt', '--resolve', '1.15.57.131:443:127.0.0.1',
        'https://1.15.57.131' + path])


def ready():
    if json.loads(https('/api/health')).get('status') != 'ok':
        raise RuntimeError('Cloud health check failed')


def switch(destination, release):
    temporary = BASE / ('frontend-switch-' + release)
    temporary.symlink_to(destination, target_is_directory=True)
    temporary.replace(BASE / 'current')


def validate_stage(stage):
    manifest = json.loads((stage / 'manifest.json').read_text())
    if 'web/index.html' not in manifest or 'activate-frontend.py' not in manifest:
        raise RuntimeError('Incomplete static release')
    for name, expected in manifest.items():
        parts = PurePosixPath(name).parts
        if (PurePosixPath(name).is_absolute() or '..' in parts or
                (name != 'activate-frontend.py' and not name.startswith('web/'))):
            raise RuntimeError('Artifact outside static allowlist')
        source = stage / name
        if source.is_symlink() or not source.resolve().is_relative_to(stage) or not source.is_file():
            raise RuntimeError('Invalid artifact path')
        if not re.fullmatch(r'[0-9a-f]{64}', expected) or digest(source) != expected:
            raise RuntimeError('Artifact hash mismatch')
    actual = {p.relative_to(stage / 'web').as_posix() for p in (stage / 'web').rglob('*') if p.is_file()}
    if actual != {name[4:] for name in manifest if name.startswith('web/')}:
        raise RuntimeError('Unlisted static artifact')
    return manifest


def rollback(release, backup):
    record = json.loads((backup / 'activation.json').read_text())
    current = (BASE / 'current').resolve(strict=True)
    expected = BASE / 'releases' / release
    previous = Path(record['previous_path'])
    if current != expected or previous.parent != BASE / 'releases':
        raise RuntimeError('Refusing rollback over another release')
    switch(previous, release)
    ready()
    if hashlib.sha256(https('/')).hexdigest() != record['previous_index_sha256']:
        raise RuntimeError('Rollback page verification failed')
    record.update(passed=False, rolled_back=True, rollback_checked_at_utc=datetime.now(timezone.utc).isoformat())
    (backup / 'activation.json').write_text(json.dumps(record, indent=2) + '\n')
    return record


def activate(release, stage, backup):
    manifest = validate_stage(stage)
    previous = (BASE / 'current').resolve(strict=True)
    if previous.parent != BASE / 'releases' or not (BASE / 'current').is_symlink():
        raise RuntimeError('Unexpected current release')
    for required in ('backend.jar', 'schema.sql', 'web/index.html'):
        if not (previous / required).is_file():
            raise RuntimeError('Previous release incomplete')
    before = service_state()
    if any(state['state'] != 'active' for state in before.values()):
        raise RuntimeError('Existing services must be active')
    ready()
    backend_hash = digest(previous / 'backend.jar')
    config_hash = digest(Path('/etc/nginx/sites-available/jianxin'))
    previous_web = {p.relative_to(previous / 'web').as_posix(): digest(p)
        for p in (previous / 'web').rglob('*') if p.is_file()}
    backup.mkdir(mode=0o700)
    with tarfile.open(backup / 'web.tar.gz', 'w:gz') as archive:
        archive.add(previous / 'web', arcname='web')
    (backup / 'previous-web-manifest.json').write_text(json.dumps(previous_web, indent=2) + '\n')
    destination = BASE / 'releases' / release
    destination.mkdir(mode=0o755)
    destination.chmod(0o755)
    # Copy the cloud backend, never a locally built JAR or local data.
    for name in ('backend.jar', 'schema.sql'):
        shutil.copyfile(previous / name, destination / name)
    shutil.copytree(previous / 'web', destination / 'web')
    for name, expected in manifest.items():
        if not name.startswith('web/'):
            continue
        target = destination / name
        if name != 'web/index.html' and target.is_file() and digest(target) != expected:
            raise RuntimeError('Conflicting cached asset name')
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(stage / name, target)
    for item in destination.rglob('*'):
        item.chmod(0o755 if item.is_dir() else 0o644)
    if digest(destination / 'backend.jar') != backend_hash:
        raise RuntimeError('Backend copy mismatch')
    report = {
        'passed': False, 'release': release, 'scope': 'frontend-only',
        'previous_release': previous.name, 'previous_path': str(previous),
        'previous_index_sha256': previous_web['index.html'], 'backup': str(backup),
        'backup_web_sha256': digest(backup / 'web.tar.gz'),
        'backend_sha256': backend_hash, 'services_before': before,
        'database_migrated': False, 'credentials_or_user_data_uploaded': False,
        'old_hashed_assets_retained': True,
    }
    (backup / 'activation.json').write_text(json.dumps(report, indent=2) + '\n')
    switched = False
    try:
        if (BASE / 'current').resolve() != previous:
            raise RuntimeError('Concurrent release detected')
        switch(destination, release)
        switched = True
        for name, expected in manifest.items():
            if name.startswith('web/'):
                actual = hashlib.sha256(https('/' if name == 'web/index.html' else '/' + name[4:])).hexdigest()
                if actual != expected:
                    raise RuntimeError('Served static artifact mismatch')
        for name, expected in previous_web.items():
            if name.startswith('assets/') and hashlib.sha256(https('/' + name)).hexdigest() != expected:
                raise RuntimeError('Previous client asset unavailable')
        ready()
        after = service_state()
        if after != before or digest(Path('/etc/nginx/sites-available/jianxin')) != config_hash:
            raise RuntimeError('Service or shared proxy changed during static publish')
        report.update(passed=True, rolled_back=False, services_after=after,
            services_restarted=False, shared_nginx_configuration_unchanged=True,
            all_new_static_hashes_verified=True, old_static_hashes_verified=True,
            checked_at_utc=datetime.now(timezone.utc).isoformat())
        (backup / 'activation.json').write_text(json.dumps(report, indent=2) + '\n')
        return report
    except Exception:
        if switched:
            rollback(release, backup)
        raise


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser()
    parser.add_argument('release')
    parser.add_argument('--rollback', action='store_true')
    args = parser.parse_args()
    if os.geteuid() != 0 or not re.fullmatch(r'\d{8}-\d{6}', args.release):
        raise RuntimeError('Root and valid release required')
    if not (BASE / '.managed-by-mail-practice').is_file():
        raise RuntimeError('Unmanaged host')
    stage = Path('/home/ubuntu') / ('jianxin-frontend-' + args.release)
    if Path(__file__).resolve().parent != stage:
        raise RuntimeError('Unexpected stage directory')
    backup = Path('/var/backups/jianxin') / ('frontend-' + args.release)
    with (BASE / '.frontend-publish.lock').open('a') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        report = rollback(args.release, backup) if args.rollback else activate(args.release, stage, backup)
        print(json.dumps(report))


if __name__ == '__main__':
    main()
