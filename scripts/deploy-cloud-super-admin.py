"""Authorized targeted superadmin deployment; code allowlist and private local credential handoff."""
import hashlib
import importlib.util
import json
from pathlib import Path
import secrets
import subprocess
import tarfile
from datetime import datetime
from zoneinfo import ZoneInfo

ROOT=Path(__file__).resolve().parents[1]
SSH=['ssh','-o','BatchMode=yes','-o','StrictHostKeyChecking=yes','-o','ConnectTimeout=10']
TARGET='ubuntu@1.15.57.131'


def main():
    spec=importlib.util.spec_from_file_location('mysql_runtime',ROOT/'scripts/mysql-runtime.py')
    runtime=importlib.util.module_from_spec(spec); spec.loader.exec_module(runtime)
    release=datetime.now(ZoneInfo('Asia/Shanghai')).strftime('%Y%m%d-%H%M%S')
    work=ROOT/'data'/('super-admin-cloud-'+release)
    runtime.private_directory(work)
    credentials={'email':'sysroot@campus.test','password':'Jx_'+secrets.token_urlsafe(18)+'9a'}
    credential_file=work/'private-credentials.json'
    credential_file.write_text(json.dumps(credentials),encoding='utf-8')
    files={'backend.jar':ROOT/'backend/target/mail-system-backend-0.1.0-SNAPSHOT.jar',
           'schema.sql':ROOT/'docs/mysql-schema.sql','006-mysql-super-admin.sql':ROOT/'docs/migrations/006-mysql-super-admin.sql',
           'upgrade-super-admin.py':ROOT/'scripts/cloud/upgrade-super-admin.py','activate-super-admin.py':ROOT/'scripts/cloud/activate-super-admin.py'}
    for file in (ROOT/'frontend/dist').rglob('*'):
        if file.is_file(): files['web/'+file.relative_to(ROOT/'frontend/dist').as_posix()]=file
    manifest={name:hashlib.sha256(source.read_bytes()).hexdigest() for name,source in files.items()}
    stage=work/'stage';stage.mkdir()
    for name,source in files.items():
        dest=stage/name;dest.parent.mkdir(parents=True,exist_ok=True);dest.write_bytes(source.read_bytes())
    (stage/'manifest.json').write_text(json.dumps(manifest,indent=2),encoding='utf-8')
    archive=work/'code.tar.gz'
    with tarfile.open(archive,'w:gz') as output:
        for file in stage.rglob('*'):
            if file.is_file(): output.add(file,arcname=file.relative_to(stage).as_posix())
    remote='/home/ubuntu/jianxin-superadmin-'+release
    def execute(args,**kwargs):
        result=subprocess.run(args,capture_output=True,creationflags=runtime.HIDDEN,**kwargs)
        if result.returncode:
            (work/'private-operation-error.log').write_bytes(result.stdout+result.stderr)
            raise RuntimeError('Cloud operation failed; inspect private operation log; credential file retained privately')
        return result.stdout
    execute(SSH+[TARGET,'umask 077; mkdir '+remote],timeout=20)
    execute(['scp','-o','BatchMode=yes','-o','StrictHostKeyChecking=yes',str(archive),TARGET+':'+remote+'/code.tar.gz'],timeout=180)
    execute(SSH+[TARGET,'tar -xzf '+remote+'/code.tar.gz -C '+remote],timeout=20)
    print('Code-only artifacts uploaded; starting backed-up schema upgrade and dedicated account bootstrap.',flush=True)
    output=execute(SSH+[TARGET,'sudo -n python3 '+remote+'/activate-super-admin.py '+release],input=json.dumps(credentials).encode(),timeout=180)
    report=json.loads(output)
    report['checked_at']=datetime.now(ZoneInfo('Asia/Shanghai')).isoformat()
    report['artifacts_sha256']=manifest
    (ROOT/'docs/超管云端创建验收.json').write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    # Only this absolute private path is returned. Password never appears in build/operation reports.
    print('Cloud superadmin created. Login email: '+credentials['email'])
    print('Private handoff: '+str(credential_file))
    print('Release: '+release)


if __name__=='__main__':main()
