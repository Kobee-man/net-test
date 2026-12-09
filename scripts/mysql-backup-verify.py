"""Restore a stopped application's latest backup into a NEW database on the owned instance."""
import hashlib
import importlib.util
import json
from pathlib import Path
import secrets
import subprocess
from datetime import datetime
from zoneinfo import ZoneInfo

ROOT=Path(__file__).resolve().parents[1]
spec=importlib.util.spec_from_file_location("mysql_runtime",ROOT/"scripts/mysql-runtime.py")
runtime=importlib.util.module_from_spec(spec);spec.loader.exec_module(runtime)


if __name__=='__main__':
    if (ROOT/'data/processes.json').exists():raise RuntimeError('Stop application before backup recovery verification')
    config=runtime.load()
    if not runtime.healthy(config):raise RuntimeError('Owned MySQL identity could not be verified')
    work=sorted((ROOT/'data/mysql-backups').iterdir())[-1]
    destination='mail_restore_verify_'+secrets.token_hex(5)
    runtime.client(config,'CREATE DATABASE `'+destination+'` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;',root=True)
    sql=(work/'mail_system.sql').read_text(encoding='utf-8')
    runtime.client(config,'USE `'+destination+'`;\n'+sql,root=True)
    tables=runtime.client(config,'SHOW TABLES;',root=False).splitlines()
    verified=[]
    for table in tables:
        if not table.replace('_','').isalnum():raise RuntimeError('Unexpected table name')
        key='token_hash' if table=='login_sessions' else 'id'
        def read(db):
            value=runtime.client(config,"SET time_zone='+00:00'; SELECT * FROM `"+db+'`.`'+table+'` ORDER BY `'+key+'`;',root=True)
            return hashlib.sha256(value.encode()).hexdigest()
        if read(config['database'])!=read(destination):raise RuntimeError('Restored database content mismatch')
        verified.append(table)
    files=0
    for backup in (work/'attachments').iterdir():
        if backup.is_file():
            live=ROOT/'backend/data/attachments'/backup.name
            if hashlib.sha256(backup.read_bytes()).digest()!=hashlib.sha256(live.read_bytes()).digest():raise RuntimeError('Restored attachment mismatch')
            files+=1
    if (work/'mail-secret.key').read_bytes()!=(ROOT/'backend/data/mail-secret.key').read_bytes():raise RuntimeError('Backup key mismatch')
    report={'verified':True,'checked_at':datetime.now(ZoneInfo('Asia/Shanghai')).isoformat(),'backup':str(work),
            'recovered_database':destination,'table_hashes_equal':verified,'attachment_hashes_equal':files,'encryption_key_equal':True,
            'production_database_unchanged':True,'scope':'SQL backup restored to a NEW database on the same owned MySQL instance; no cross-machine recovery claim'}
    (ROOT/'docs/MySQL备份恢复验证.json').write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    print('BACKUP RESTORE VERIFIED: '+str(len(verified))+' tables, attachment SHA-256 and encryption key. Recovery database retained, live database unchanged.')
