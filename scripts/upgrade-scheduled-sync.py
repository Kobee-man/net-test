"""Offline, backed-up upgrade of the owned MySQL: add persistent per-binding synchronization schedule."""
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import subprocess
from datetime import datetime
from zoneinfo import ZoneInfo

ROOT=Path(__file__).resolve().parents[1]
spec=importlib.util.spec_from_file_location('mysql_runtime',ROOT/'scripts/mysql-runtime.py')
runtime=importlib.util.module_from_spec(spec);spec.loader.exec_module(runtime)


def main():
    if (ROOT/'data/processes.json').exists(): raise RuntimeError('Stop application before schema upgrade')
    config=runtime.load()
    if not runtime.healthy(config): raise RuntimeError('Owned MySQL identity not verified')
    cols=runtime.client(config,'SHOW COLUMNS FROM mailbox_bindings;').splitlines()
    names=[c.split('\t')[0] for c in cols]
    if 'id' not in names or any(n in names for n in ['auto_sync_enabled','next_sync_at','last_sync_attempt_at','sync_failures']): raise RuntimeError('Schema already upgraded or inconsistent; refusing to reapply')
    runtime.backup(config)
    tables=runtime.client(config,'SHOW TABLES;').splitlines()
    def snapshot():
        result={}
        for table in tables:
            if not table.replace('_','').isalnum(): raise RuntimeError('Unexpected table name')
            fields=','.join('`'+name+'`' for name in names) if table=='mailbox_bindings' else '*'
            key='token_hash' if table=='login_sessions' else 'id'
            rows=runtime.client(config,"SET time_zone='+00:00'; SELECT "+fields+' FROM `'+table+'` ORDER BY `'+key+'`;')
            result[table]={'rows':int(runtime.client(config,'SELECT COUNT(*) FROM `'+table+'`;')),'sha256':hashlib.sha256(rows.encode()).hexdigest()}
        return result
    before=snapshot()
    # Atomic ALTER adds schedule state without altering old columns.
    migration=(ROOT/'docs/migrations/005-mysql-scheduled-sync.sql').read_text(encoding='utf-8')
    runtime.client(config,'USE mail_system;\n'+migration,root=True)
    after=snapshot()
    if before!=after: raise RuntimeError('Historical row hash mismatch; keep application stopped and inspect backup')
    invalid=int(runtime.client(config,'SELECT COUNT(*) FROM (SELECT account_id FROM mailbox_bindings GROUP BY account_id HAVING SUM(active+0)<>1) x;'))
    if invalid: raise RuntimeError('Active binding invariant failed')
    env=os.environ.copy();env['MYSQL_PWD']=config['root_password']
    dump=subprocess.run([str(runtime.BIN/'mysqldump.exe'),'--no-defaults','--host=127.0.0.1','--port='+str(config['port']),
        '--user=root','--no-data','--skip-comments','--skip-add-drop-table','--set-gtid-purged=OFF','--no-tablespaces','mail_system'],
        capture_output=True,env=env,creationflags=runtime.HIDDEN,timeout=30)
    if dump.returncode: raise RuntimeError('Schema export failed')
    (ROOT/'docs/mysql-schema.sql').write_bytes(dump.stdout)
    report={'verified':True,'checked_at':datetime.now(ZoneInfo('Asia/Shanghai')).isoformat(),
        'all_original_columns_equal':True,'all_other_tables_unchanged':True,'binding_count':before['mailbox_bindings']['rows'],
        'one_active_binding_per_existing_owner':True,'historical_table_hashes':after,
        'scope':'owned MySQL offline schema upgrade, backup first, no credentials or email content in report'}
    (ROOT/'docs/定时同步表结构升级结果.json').write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    print('SCHEDULED SYNC SCHEMA UPGRADED: all original rows and binding columns unchanged.')


if __name__=='__main__': main()
