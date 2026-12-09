"""Publish the reviewed frontend only; preserve the cloud backend and all data."""
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import tarfile
from datetime import datetime
from zoneinfo import ZoneInfo

ROOT = Path(__file__).resolve().parents[1]
TARGET = 'ubuntu@1.15.57.131'
SSH_OPTIONS = ['-o', 'BatchMode=yes', '-o', 'StrictHostKeyChecking=yes', '-o', 'ConnectTimeout=10']
URL = 'https://1.15.57.131'


def main():
    spec = importlib.util.spec_from_file_location('mysql_runtime', ROOT / 'scripts/mysql-runtime.py')
    runtime = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(runtime)
    release = datetime.now(ZoneInfo('Asia/Shanghai')).strftime('%Y%m%d-%H%M%S')
    work = ROOT / 'data' / ('frontend-cloud-' + release)
    runtime.private_directory(work)

    def execute(args, **kwargs):
        result = subprocess.run(args, capture_output=True, creationflags=runtime.HIDDEN, **kwargs)
        if result.returncode:
            with (work / 'private-operation-error.log').open('ab') as log:
                log.write(result.stdout + result.stderr)
            raise RuntimeError('Frontend deployment check failed; inspect private log in ' + str(work))
        return result.stdout

    files = {'activate-frontend.py': ROOT / 'scripts/cloud/activate-frontend.py'}
    dist = ROOT / 'frontend/dist'
    if not (dist / 'index.html').is_file():
        raise RuntimeError('Build the frontend before deploying')
    for file in dist.rglob('*'):
        if file.is_file():
            if file.is_symlink():
                raise RuntimeError('Refusing symlink in frontend artifacts')
            files['web/' + file.relative_to(dist).as_posix()] = file
    stage = work / 'stage'
    stage.mkdir()
    manifest = {}
    for name, source in files.items():
        data = source.read_bytes()
        destination = stage / name
        destination.parent.mkdir(parents=True, exist_ok=True)
        destination.write_bytes(data)
        manifest[name] = hashlib.sha256(data).hexdigest()
    (stage / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n', encoding='utf-8')
    archive = work / 'frontend.tar.gz'
    with tarfile.open(archive, 'w:gz') as output:
        for file in sorted(stage.rglob('*')):
            if file.is_file():
                output.add(file, arcname=file.relative_to(stage).as_posix())
    remote = '/home/ubuntu/jianxin-frontend-' + release
    execute(['ssh', *SSH_OPTIONS, TARGET, 'umask 077; mkdir ' + remote], timeout=20)
    execute(['scp', *SSH_OPTIONS, str(archive), TARGET + ':' + remote + '/frontend.tar.gz'], timeout=120)
    remote_hash = execute(['ssh', *SSH_OPTIONS, TARGET, 'sha256sum ' + remote + '/frontend.tar.gz'], timeout=20).decode().split()[0]
    if remote_hash != hashlib.sha256(archive.read_bytes()).hexdigest():
        raise RuntimeError('Uploaded archive hash mismatch')
    execute(['ssh', *SSH_OPTIONS, TARGET, 'tar -xzf ' + remote + '/frontend.tar.gz -C ' + remote], timeout=20)
    activate = ['ssh', *SSH_OPTIONS, TARGET, 'sudo -n python3 ' + remote + '/activate-frontend.py ' + release]
    print('Frontend archive verified; backing up current web files and switching release.', flush=True)
    report = json.loads(execute(activate, timeout=120))
    report.update(url=URL, artifacts_sha256=manifest,
        checked_at=datetime.now(ZoneInfo('Asia/Shanghai')).isoformat(),
        archive_sha256=remote_hash)
    private_report = work / 'deployment.json'
    private_report.write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
    try:
        curl = 'curl.exe' if os.name == 'nt' else 'curl'
        def public_get(path):
            return execute([curl, '--silent', '--show-error', '--fail', '--connect-timeout', '10', '--max-time', '20',
                '--cacert', str(ROOT / 'docs/cloud-server.crt'), URL + path], timeout=25)
        for name, expected in manifest.items():
            if name.startswith('web/'):
                body = public_get('/' if name == 'web/index.html' else '/' + name[4:])
                if hashlib.sha256(body).hexdigest() != expected:
                    raise RuntimeError('Public asset hash mismatch')
        if json.loads(public_get('/api/health')).get('status') != 'ok':
            raise RuntimeError('Public API health failed')
        report['public_https_static_hashes_verified'] = True
        report['public_https_health_status'] = 200
        private_report.write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
        execute(['node', str(ROOT / 'scripts/cloud/frontend-check.cjs'), str(private_report)], timeout=90)
        report = json.loads(private_report.read_text(encoding='utf-8'))
    except Exception:
        rollback_report = json.loads(execute(activate[:-1] + [activate[-1] + ' --rollback'], timeout=60))
        (work / 'rollback.json').write_text(json.dumps(rollback_report, indent=2) + '\n')
        raise
    (ROOT / 'docs/前端云端发布验收.json').write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print('FRONTEND DEPLOYED: ' + release + '; public assets, CAPTCHA and desktop/mobile pages verified.', flush=True)
    print('Backup: ' + report['backup'])


if __name__ == '__main__':
    main()
