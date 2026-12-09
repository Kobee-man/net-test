"""Targeted code activation and one-time root-owned bootstrap; input secret arrives only on stdin."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time
import urllib.request
from datetime import datetime, timezone


def run(args):
    result=subprocess.run(args,capture_output=True,text=True)
    if result.returncode: raise RuntimeError('Activation operation failed: '+Path(args[0]).name+'; details withheld')
    return result.stdout.strip()


def sql(statement):
    result=subprocess.run(['mysql','--protocol=socket','--batch','--skip-column-names','--default-character-set=utf8mb4'],
                          input=statement,text=True,capture_output=True)
    if result.returncode: raise RuntimeError('Database verification failed; SQL details withheld')
    return result.stdout.strip()


def private_file(path, content):
    fd=os.open(path,os.O_CREAT|os.O_EXCL|os.O_WRONLY,0o600)
    with os.fdopen(fd,'w',encoding='utf-8') as output: output.write(content)


def ready():
    for _ in range(60):
        try:
            with urllib.request.urlopen('http://127.0.0.1:8080/api/health',timeout=2) as response:
                if json.load(response).get('status')=='ok': return
        except Exception: time.sleep(.5)
    raise RuntimeError('Application readiness timeout; inspect private service logs')


def main():
    os.umask(0o077)
    release=sys.argv[1]
    if os.geteuid()!=0 or not re.fullmatch(r'\d{8}-\d{6}',release): raise RuntimeError('Root and valid release required')
    if not Path('/opt/jianxin/.managed-by-mail-practice').is_file(): raise RuntimeError('Unmanaged host')
    stage=Path(__file__).resolve().parent
    if stage!=Path('/home/ubuntu')/('jianxin-superadmin-'+release): raise RuntimeError('Unexpected stage')
    credentials=json.load(sys.stdin)
    if credentials.get('email')!='sysroot@campus.test' or not re.fullmatch(r'[A-Za-z0-9_-]{24,60}',credentials.get('password','')):
        raise RuntimeError('Invalid dedicated bootstrap identity')
    email=credentials['email']; password=credentials['password']
    manifest=json.loads((stage/'manifest.json').read_text())
    for name,digest in manifest.items():
        path=stage/name
        if not path.resolve().is_relative_to(stage) or not path.is_file() or hashlib.sha256(path.read_bytes()).hexdigest()!=digest:
            raise RuntimeError('Artifact hash check failed')
    previous=Path('/opt/jianxin/current').resolve()
    if not previous.is_relative_to(Path('/opt/jianxin/releases')): raise RuntimeError('Unexpected current release')
    if sql("SELECT COUNT(*) FROM jianxin.mail_accounts WHERE email='sysroot@campus.test';")!='0':
        raise RuntimeError('Dedicated address already exists; refusing overwrite or promotion')
    if sql("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='jianxin';")!='9':
        raise RuntimeError('Expected original cloud schema')
    destination=Path('/opt/jianxin/releases')/release
    destination.mkdir(mode=0o755)
    run(['chmod','755',str(destination)])
    # Install only code. Keep existing proxy settings, service units, credentials, mail files and keys.
    run(['install','-m','644',str(stage/'backend.jar'),str(destination/'backend.jar')])
    (destination/'web').mkdir(mode=0o755)
    run(['cp','-r',str(stage/'web')+'/.',str(destination/'web')+'/'])
    run(['find',str(destination/'web'),'-type','d','-exec','chmod','755','{}','+'])
    run(['find',str(destination/'web'),'-type','f','-exec','chmod','644','{}','+'])
    run(['install','-m','644',str(stage/'schema.sql'),str(destination/'schema.sql')])
    bootstrap_env=Path('/run')/('jianxin-bootstrap-'+release+'.env')
    dropin_dir=Path('/run/systemd/system/jianxin.service.d')
    dropin=dropin_dir/'90-superadmin-bootstrap.conf'
    if dropin.exists() or bootstrap_env.exists(): raise RuntimeError('Bootstrap path already exists')
    activated=False
    created=False
    migrated=False
    try:
        run(['systemctl','stop','jianxin'])
        run(['python3',str(stage/'upgrade-super-admin.py')])
        migrated=True
        temporary=Path('/opt/jianxin')/('current-'+release)
        temporary.symlink_to(destination,target_is_directory=True)
        temporary.replace('/opt/jianxin/current')
        dropin_dir.mkdir(parents=True,exist_ok=True)
        private_file(bootstrap_env,'MAIL_SUPER_ADMIN_EMAIL='+email+'\nMAIL_SUPER_ADMIN_PASSWORD='+password+'\n')
        private_file(dropin,'[Service]\nEnvironmentFile='+str(bootstrap_env)+'\n')
        run(['systemctl','daemon-reload'])
        run(['systemctl','start','jianxin'])
        ready()
        # ApplicationRunner runs after web server startup; wait for the committed identity too.
        for _ in range(30):
            if sql("SELECT COUNT(*) FROM jianxin.mail_accounts WHERE email='sysroot@campus.test' AND role='SUPER_ADMIN' AND active=true AND banned=false AND password_hash LIKE '$2%';")=='1':
                created=True; break
            time.sleep(.5)
        if not created: raise RuntimeError('Dedicated superadmin was not created')
        dropin.unlink(); bootstrap_env.unlink()
        run(['systemctl','daemon-reload'])
        run(['systemctl','restart','jianxin'])
        ready()
        # Confirm the bootstrap password is absent from the final Java process environment.
        pid=int(run(['systemctl','show','jianxin','--property=MainPID','--value']))
        environment=Path('/proc')/str(pid)/'environ'
        if b'MAIL_SUPER_ADMIN_PASSWORD=' in environment.read_bytes(): raise RuntimeError('Bootstrap credential retained in process')
        activated=True
        report={'passed':True,'checked_at_utc':datetime.now(timezone.utc).isoformat(),'release':release,'previous_release':previous.name,
            'email':email,'role':'SUPER_ADMIN','password_storage':'BCrypt hash only','database_tables':10,
            'migration_backup_and_old_column_hashes_verified':True,'code_only_upload':True,
            'bootstrap_files_removed':True,'bootstrap_secret_absent_from_final_process':True,
            'nginx_configuration_and_service_untouched':True,'local_mail_data_uploaded':False,
            'services':{name:run(['systemctl','show',name,'--property=ActiveState','--value']) for name in ['jianxin','mysql','nginx','fail2ban']}}
        private_file(Path('/var/backups/jianxin')/('super-admin-activation-'+release+'.json'),json.dumps(report,indent=2)+'\n')
        print(json.dumps(report))
    finally:
        if dropin.exists(): dropin.unlink()
        if bootstrap_env.exists(): bootstrap_env.unlink()
        run(['systemctl','daemon-reload'])
        if not activated:
            run(['systemctl','stop','jianxin'])
            # Additive migration is compatible with the previous JAR; preserve all database data.
            if Path('/opt/jianxin/current').resolve()!=previous:
                rollback=Path('/opt/jianxin')/('rollback-'+release)
                rollback.symlink_to(previous,target_is_directory=True)
                rollback.replace('/opt/jianxin/current')
            run(['systemctl','start','jianxin'])
            print(json.dumps({'activated':False,'schema_upgraded':migrated,'account_created':created,'previous_code_restored':True}),file=sys.stderr)


if __name__=='__main__': main()
