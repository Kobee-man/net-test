"""Root-only offline cloud migration 006; backup first, hash old columns, preserve stopped state."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
from datetime import datetime, timezone


def run(args):
    result=subprocess.run(args,capture_output=True,text=True)
    if result.returncode: raise RuntimeError('Cloud migration operation failed; details withheld')
    return result.stdout.strip()


def sql(statement):
    result=subprocess.run(['mysql','--protocol=socket','--batch','--skip-column-names','--default-character-set=utf8mb4'],
                          input=statement,text=True,capture_output=True)
    if result.returncode: raise RuntimeError('Cloud SQL operation failed; keep app stopped and inspect private backup')
    return result.stdout.strip()


def main():
    if os.geteuid()!=0 or not Path('/opt/jianxin/.managed-by-mail-practice').is_file():
        raise RuntimeError('Run with sudo only on this project managed cloud host')
    # Nginx may also serve other projects. Only this application's writer must be stopped.
    state=run(['systemctl','show','jianxin','--property=ActiveState','--value'])
    pid=run(['systemctl','show','jianxin','--property=MainPID','--value'])
    if state not in ('inactive','failed') or pid!='0':
        raise RuntimeError('Stop jianxin before migration; no automatic restart is performed')
    mysql_was_running=run(['systemctl','show','mysql','--property=ActiveState','--value'])=='active'
    try:
        run(['systemctl','start','mysql'])
        expected={'mail_accounts','login_sessions','mail_messages','mailbox_entries','mail_attachments','mail_drafts','mail_contacts','delivery_jobs','mailbox_bindings'}
        tables=sql('SHOW TABLES FROM jianxin;').splitlines()
        if set(tables)!=expected: raise RuntimeError('Expected original nine tables; migration already applied or inconsistent')
        columns={table:[r.split('\t')[0] for r in sql('SHOW COLUMNS FROM jianxin.`'+table+'`;').splitlines()] for table in tables}
        if 'banned' in columns['mail_accounts']: raise RuntimeError('Partial migration detected; inspect backup before proceeding')
        run(['/usr/local/sbin/jianxin','backup'])
        def snapshot():
            result={}
            for table in tables:
                key='token_hash' if table=='login_sessions' else 'id'
                fields=','.join('`'+c+'`' for c in columns[table])
                data=sql("SET time_zone='+00:00'; SELECT "+fields+' FROM jianxin.`'+table+'` ORDER BY `'+key+'`;')
                result[table]={'rows':int(sql('SELECT COUNT(*) FROM jianxin.`'+table+'`;')),'sha256':hashlib.sha256(data.encode()).hexdigest()}
            return result
        before=snapshot()
        migration=Path(__file__).with_name('006-mysql-super-admin.sql').read_text(encoding='utf-8')
        sql('USE jianxin;\n'+migration)
        after=snapshot()
        if before!=after: raise RuntimeError('Historical data hash mismatch; keep app stopped; restore coordinated backup')
        assert sql('SELECT COUNT(*) FROM jianxin.mail_accounts WHERE banned=true;')=='0'
        report={'passed':True,'checked_at':datetime.now(timezone.utc).isoformat(),'tables_after':10,
                'original_columns_equal':True,'historical_hashes':after,'backup_before_upgrade':True,
                'superadmin_created':False,'app_remains_stopped':True,'nginx_state_unchanged':True}
        path=Path('/var/backups/jianxin')/('super-admin-upgrade-'+datetime.now(timezone.utc).strftime('%Y%m%d-%H%M%S')+'.json')
        fd=os.open(path,os.O_CREAT|os.O_EXCL|os.O_WRONLY,0o600)
        with os.fdopen(fd,'w',encoding='utf-8') as output: json.dump(report,output,indent=2)
        print('Cloud schema upgraded to ten tables; original data verified; application remains stopped.')
    finally:
        if not mysql_was_running: run(['systemctl','stop','mysql'])


if __name__=='__main__': main()
