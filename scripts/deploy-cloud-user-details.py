"""Publish only reviewed app artifacts; never bootstrap/reset a production identity."""
import hashlib
import importlib.util
import json
from pathlib import Path
import subprocess
import tarfile
from datetime import datetime
from zoneinfo import ZoneInfo

ROOT = Path(__file__).resolve().parents[1]
SSH = ['ssh', '-o', 'BatchMode=yes', '-o', 'StrictHostKeyChecking=yes', '-o', 'ConnectTimeout=10']
TARGET = 'ubuntu@1.15.57.131'


def main():
    spec = importlib.util.spec_from_file_location('mysql_runtime', ROOT / 'scripts/mysql-runtime.py')
    runtime = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(runtime)
    release = datetime.now(ZoneInfo('Asia/Shanghai')).strftime('%Y%m%d-%H%M%S')
    work = ROOT / 'data' / ('user-details-cloud-' + release)
    runtime.private_directory(work)
    stage = work / 'stage'
    stage.mkdir()
    files = {'backend.jar': ROOT / 'backend/target/mail-system-backend-0.1.0-SNAPSHOT.jar',
             'activate-user-details.py': ROOT / 'scripts/cloud/activate-user-details.py'}
    for file in (ROOT / 'frontend/dist').rglob('*'):
        if file.is_file():
            files['web/' + file.relative_to(ROOT / 'frontend/dist').as_posix()] = file
    manifest = {}
    for name, source in files.items():
        data = source.read_bytes()
        destination = stage / name
        destination.parent.mkdir(parents=True, exist_ok=True)
        destination.write_bytes(data)
        manifest[name] = hashlib.sha256(data).hexdigest()
    (stage / 'manifest.json').write_text(json.dumps(manifest, indent=2))
    archive = work / 'code.tar.gz'
    with tarfile.open(archive, 'w:gz') as output:
        for file in stage.rglob('*'):
            if file.is_file():
                output.add(file, arcname=file.relative_to(stage).as_posix())

    def execute(args, **kwargs):
        result = subprocess.run(args, capture_output=True, creationflags=runtime.HIDDEN, **kwargs)
        if result.returncode:
            (work / 'private-operation-error.log').write_bytes(result.stdout + result.stderr)
            raise RuntimeError('Deployment failed; inspect private operation log')
        return result.stdout

    remote = '/home/ubuntu/jianxin-user-details-' + release
    execute(SSH + [TARGET, 'umask 077; mkdir ' + remote], timeout=20)
    execute(['scp', '-o', 'BatchMode=yes', '-o', 'StrictHostKeyChecking=yes', str(archive), TARGET + ':' + remote + '/code.tar.gz'], timeout=180)
    execute(SSH + [TARGET, 'tar -xzf ' + remote + '/code.tar.gz -C ' + remote], timeout=20)
    report = json.loads(execute(SSH + [TARGET, 'sudo -n python3 ' + remote + '/activate-user-details.py ' + release], timeout=180))
    report['artifacts_sha256'] = manifest
    (ROOT / 'docs/超管用户详情云端验收.json').write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print('USER DETAILS DEPLOYED: ' + release + '; accounts and binding configuration preserved; shared proxy untouched.')


if __name__ == '__main__':
    main()
