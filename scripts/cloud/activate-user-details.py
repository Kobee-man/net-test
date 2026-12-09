"""Code-only update on the managed mail host, preserving accounts and bound credentials."""
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time
import urllib.request
from datetime import datetime, timezone


def run(args, **kwargs):
    result = subprocess.run(args, capture_output=True, **kwargs)
    if result.returncode:
        raise RuntimeError('Operation failed: ' + Path(args[0]).name + '; inspect private host logs')
    return result.stdout


def sql(statement):
    return run(['mysql', '--protocol=socket', '--batch', '--skip-column-names'], input=statement.encode())


def identity_digest():
    # Compare internally; no hashes, addresses, passwords or encrypted secrets enter the report.
    statements = [
        'SELECT * FROM jianxin.mail_accounts ORDER BY id;',
        'SELECT id,account_id,email,provider,active,encrypted_secret,smtp_host,smtp_port,smtp_implicit_tls,imap_host,imap_port '
        'FROM jianxin.mailbox_bindings ORDER BY id;']
    return [hashlib.sha256(sql(s)).digest() for s in statements]


def ready():
    for _ in range(60):
        try:
            with urllib.request.urlopen('http://127.0.0.1:8080/api/health', timeout=2) as response:
                if json.load(response).get('status') == 'ok':
                    return
        except Exception:
            time.sleep(.5)
    raise RuntimeError('Backend readiness timeout')


def main():
    os.umask(0o077)
    release = sys.argv[1]
    if os.geteuid() != 0 or not re.fullmatch(r'\d{8}-\d{6}', release):
        raise RuntimeError('Root and valid release required')
    if not Path('/opt/jianxin/.managed-by-mail-practice').is_file():
        raise RuntimeError('Unmanaged host')
    stage = Path(__file__).resolve().parent
    if stage != Path('/home/ubuntu') / ('jianxin-user-details-' + release):
        raise RuntimeError('Unexpected staging directory')
    manifest = json.loads((stage / 'manifest.json').read_text())
    for name, digest in manifest.items():
        source = stage / name
        if name not in {'backend.jar', 'activate-user-details.py'} and not name.startswith('web/'):
            raise RuntimeError('Unexpected artifact')
        if not source.resolve().is_relative_to(stage) or not source.is_file() or hashlib.sha256(source.read_bytes()).hexdigest() != digest:
            raise RuntimeError('Artifact verification failed')
    previous = Path('/opt/jianxin/current').resolve()
    if not previous.is_relative_to(Path('/opt/jianxin/releases')):
        raise RuntimeError('Unexpected existing release')
    if sql("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='jianxin';").strip() != b'10':
        raise RuntimeError('Expected upgraded ten-table schema')
    if run(['systemctl', 'is-active', 'jianxin']).strip() != b'active':
        raise RuntimeError('Existing mail backend must be active')
    destination = Path('/opt/jianxin/releases') / release
    destination.mkdir(mode=0o755)
    destination.chmod(0o755)
    shutil.copyfile(stage / 'backend.jar', destination / 'backend.jar')
    shutil.copyfile(previous / 'schema.sql', destination / 'schema.sql')
    shutil.copytree(stage / 'web', destination / 'web')
    for item in destination.rglob('*'):
        item.chmod(0o755 if item.is_dir() else 0o644)
    backup = Path('/var/backups/jianxin') / ('user-details-' + release)
    backup.mkdir(mode=0o700)
    activated = False
    try:
        # Leave shared Nginx and other applications running.
        run(['systemctl', 'stop', 'jianxin'])
        with (backup / 'jianxin.sql').open('wb') as output:
            result = subprocess.run(['mysqldump', '--protocol=socket', '--single-transaction', '--hex-blob',
                '--set-gtid-purged=OFF', '--no-tablespaces', 'jianxin'], stdout=output, stderr=subprocess.PIPE)
            if result.returncode:
                raise RuntimeError('Private coordinated backup failed')
        shutil.copytree('/opt/jianxin/data', backup / 'data')
        shutil.copytree('/etc/jianxin', backup / 'config')
        before = identity_digest()
        temporary = Path('/opt/jianxin') / ('current-' + release)
        temporary.symlink_to(destination, target_is_directory=True)
        temporary.replace('/opt/jianxin/current')
        run(['systemctl', 'start', 'jianxin'])
        ready()
        if identity_digest() != before:
            raise RuntimeError('Account or binding configuration changed during activation')
        activated = True
        report = {'passed': True, 'release': release, 'previous_release': previous.name,
            'checked_at_utc': datetime.now(timezone.utc).isoformat(), 'backup': str(backup),
            'account_password_and_binding_configuration_preserved': True, 'schema_migration': False,
            'local_mail_or_credentials_uploaded': False, 'shared_nginx_untouched': True,
            'services': {name: run(['systemctl', 'is-active', name]).decode().strip()
                for name in ['jianxin', 'mysql', 'nginx', 'fail2ban']}}
        (backup / 'activation.json').write_text(json.dumps(report, indent=2) + '\n')
        print(json.dumps(report))
    finally:
        if not activated:
            run(['systemctl', 'stop', 'jianxin'])
            rollback = Path('/opt/jianxin') / ('rollback-' + release)
            rollback.symlink_to(previous, target_is_directory=True)
            rollback.replace('/opt/jianxin/current')
            run(['systemctl', 'start', 'jianxin'])


if __name__ == '__main__':
    main()
