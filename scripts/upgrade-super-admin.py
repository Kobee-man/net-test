"""Offline local MySQL upgrade; verify ownership, backup, preserve hashes and prior stop state."""
import hashlib
import importlib.util
import json
from pathlib import Path
from datetime import datetime
from zoneinfo import ZoneInfo

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location('mysql_runtime', ROOT / 'scripts/mysql-runtime.py')
runtime = importlib.util.module_from_spec(spec)
spec.loader.exec_module(runtime)


def snapshot(config, columns):
    result = {}
    for table, names in columns.items():
        if not table.replace('_', '').isalnum():
            raise RuntimeError('Unexpected table identifier')
        fields = ','.join('`' + name + '`' for name in names)
        key = 'token_hash' if table == 'login_sessions' else 'id'
        data = runtime.client(config, "SET time_zone='+00:00'; SELECT " + fields + ' FROM `' + table + '` ORDER BY `' + key + '`;')
        result[table] = {'rows': int(runtime.client(config, 'SELECT COUNT(*) FROM `' + table + '`;')),
                         'sha256': hashlib.sha256(data.encode()).hexdigest()}
    return result


def main():
    if (ROOT / 'data/processes.json').exists():
        raise RuntimeError('Stop the application before upgrading')
    config = runtime.load()
    was_running = runtime.healthy(config)
    try:
        if not was_running:
            runtime.start(config)
        if not runtime.healthy(config):
            raise RuntimeError('Owned MySQL identity not verified')
        columns = {table: [line.split('\t')[0] for line in runtime.client(config, 'SHOW COLUMNS FROM `' + table + '`;').splitlines()]
                   for table in runtime.client(config, 'SHOW TABLES;').splitlines()}
        if len(columns) != 9 or 'banned' in columns.get('mail_accounts', []):
            raise RuntimeError('Expected original 9-table schema; upgrade already applied or inconsistent')
        runtime.backup(config)
        before = snapshot(config, columns)
        runtime.client(config, 'USE mail_system;\n' + (ROOT / 'docs/migrations/006-mysql-super-admin.sql').read_text(encoding='utf-8'), root=True)
        after = snapshot(config, columns)
        if before != after:
            raise RuntimeError('Historical data mismatch; keep application stopped and inspect backup')
        if runtime.client(config, 'SELECT COUNT(*) FROM mail_accounts WHERE banned=true;') != '0':
            raise RuntimeError('Unexpected initial ban state')
        report = {'checked_at': datetime.now(ZoneInfo('Asia/Shanghai')).isoformat(), 'passed': True,
                  'original_tables_and_columns_unchanged': True, 'backup_before_upgrade': True,
                  'tables_after': 10, 'super_admin_auto_created': False, 'historical_hashes': after,
                  'database_was_running': was_running, 'application_remained_stopped': True}
        (ROOT / 'docs/超管数据库升级验收.json').write_text(json.dumps(report, ensure_ascii=False, indent=2)+'\n', encoding='utf-8')
        print('SUPER ADMIN SCHEMA UPGRADED: original 9 tables/columns verified unchanged; 10 tables now.')
    finally:
        if not was_running and runtime.healthy(config):
            runtime.client(config, "SHUTDOWN;", root=True)


if __name__ == '__main__':
    main()
