"""With the app stopped, verify all rows survive restart of the owned MySQL instance."""
import hashlib
import importlib.util
import json
from pathlib import Path
from datetime import datetime
from zoneinfo import ZoneInfo

ROOT=Path(__file__).resolve().parents[1]
spec=importlib.util.spec_from_file_location("mysql_runtime",ROOT/"scripts/mysql-runtime.py")
runtime=importlib.util.module_from_spec(spec);spec.loader.exec_module(runtime)


def snapshot(config):
    tables=runtime.client(config,"SHOW TABLES;").splitlines()
    result={}
    for table in tables:
        if not table.replace('_','').isalnum():raise RuntimeError('Unexpected table identifier')
        key='token_hash' if table=='login_sessions' else 'id'
        rows=runtime.client(config,'SET time_zone=\'+00:00\'; SELECT * FROM `'+table+'` ORDER BY `'+key+'`;')
        count=int(runtime.client(config,'SELECT COUNT(*) FROM `'+table+'`;'))
        result[table]={'rows':count,'sha256':hashlib.sha256(rows.encode()).hexdigest()}
    return result


if __name__=='__main__':
    import time
    if (ROOT/'data/processes.json').exists():raise RuntimeError('Stop application before database restart check')
    config=runtime.load();before=snapshot(config)
    runtime.client(config,'SHUTDOWN;',root=True)
    import socket
    for _ in range(60):
        with socket.socket() as probe:
            if probe.connect_ex(('127.0.0.1',config['port']))!=0:break
        time.sleep(.25)
    runtime.start(config);after=snapshot(config)
    if before!=after:raise RuntimeError('Database contents changed across server restart')
    report={'verified':True,'database':'MySQL 8.0 persistent project instance','checked_at':datetime.now(ZoneInfo('Asia/Shanghai')).isoformat(),
            'all_tables_equal_after_database_restart':True,'tables':after,'scope':'owned database shutdown/restart, complete row output hashes; app stopped'}
    (ROOT/'docs/MySQL重启验证.json').write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    print('MYSQL RESTART VERIFIED: all '+str(len(after))+' tables unchanged.')
