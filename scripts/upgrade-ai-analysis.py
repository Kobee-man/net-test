"""Offline local MySQL upgrade for the AI analysis table (increment 007).

Verifies the instance identity, requires the application to be stopped, backs up first, applies only
the new table, and proves the existing 10 tables keep identical row counts and hashes.
"""
import hashlib
import importlib.util
import json
from datetime import datetime
from pathlib import Path
from zoneinfo import ZoneInfo

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location('mysql_runtime', ROOT / 'scripts/mysql-runtime.py')
runtime = importlib.util.module_from_spec(spec)
spec.loader.exec_module(runtime)

EXPECTED_TABLES = {
    'admin_audits', 'delivery_jobs', 'login_sessions', 'mail_accounts', 'mail_attachments',
    'mail_contacts', 'mail_drafts', 'mail_messages', 'mailbox_bindings', 'mailbox_entries',
}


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
        tables = set(runtime.client(config, 'SHOW TABLES;').splitlines())
        if tables != EXPECTED_TABLES:
            raise RuntimeError('Expected the current 10-table schema; upgrade already applied or inconsistent')
        columns = {table: [line.split('\t')[0] for line in runtime.client(config, 'SHOW COLUMNS FROM `' + table + '`;').splitlines()]
                   for table in tables}
        runtime.backup(config)
        before = snapshot(config, columns)
        runtime.client(config, 'USE mail_system;\n' + (ROOT / 'docs/migrations/007-mysql-ai-analysis.sql').read_text(encoding='utf-8'), root=True)
        after = snapshot(config, columns)
        if before != after:
            raise RuntimeError('Historical data mismatch; keep application stopped and inspect backup')
        upgraded = set(runtime.client(config, 'SHOW TABLES;').splitlines())
        if upgraded != EXPECTED_TABLES | {'mail_ai_analyses'}:
            raise RuntimeError('Unexpected table set after upgrade')
        ai_columns = [line.split('\t')[0] for line in runtime.client(config, 'SHOW COLUMNS FROM `mail_ai_analyses`;').splitlines()]
        required = {'id', 'account_id', 'message_id', 'risk_level', 'risk_score', 'category', 'summary',
                    'reasons_json', 'keywords_json', 'engine', 'model', 'note', 'created_at', 'updated_at'}
        if set(ai_columns) != required:
            raise RuntimeError('AI analysis table columns do not match the entity')
        report = {'checked_at': datetime.now(ZoneInfo('Asia/Shanghai')).isoformat(), 'passed': True,
                  'original_tables_and_columns_unchanged': True, 'backup_before_upgrade': True,
                  'tables_before': len(EXPECTED_TABLES), 'tables_after': len(upgraded),
                  'new_table': 'mail_ai_analyses', 'new_table_columns': ai_columns,
                  'historical_hashes': after, 'database_was_running': was_running,
                  'application_remained_stopped': True}
        (ROOT / 'docs/AI研判数据库升级验收.json').write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        print('AI ANALYSIS SCHEMA UPGRADED: 10 existing tables verified unchanged; 11 tables now.')
    finally:
        if not was_running and runtime.healthy(config):
            runtime.client(config, 'SHUTDOWN;', root=True)


if __name__ == '__main__':
    main()
