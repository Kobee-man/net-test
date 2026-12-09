"""Offline local MySQL upgrade for per-user AI keys (increment 008).

Verifies the instance identity, requires the application to be stopped, backs up first, then adds the
settings table and a provider column. The 10 original tables must keep identical row counts and hashes;
the AI cache only gains a nullable column and a normalized engine label.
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

UNCHANGED_TABLES = {
    'admin_audits', 'delivery_jobs', 'login_sessions', 'mail_accounts', 'mail_attachments',
    'mail_contacts', 'mail_drafts', 'mail_messages', 'mailbox_bindings', 'mailbox_entries',
}
EXPECTED_BEFORE = UNCHANGED_TABLES | {'mail_ai_analyses'}
EXPECTED_AFTER = EXPECTED_BEFORE | {'mail_ai_settings'}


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
        if tables != EXPECTED_BEFORE:
            raise RuntimeError('Expected the current 11-table schema; upgrade already applied or inconsistent')
        columns = {table: [line.split('\t')[0] for line in runtime.client(config, 'SHOW COLUMNS FROM `' + table + '`;').splitlines()]
                   for table in tables}
        if 'provider' in columns['mail_ai_analyses']:
            raise RuntimeError('provider column already exists; upgrade already applied')
        analysis_rows = int(runtime.client(config, 'SELECT COUNT(*) FROM mail_ai_analyses;'))
        runtime.backup(config)
        before = snapshot(config, {table: columns[table] for table in UNCHANGED_TABLES})
        runtime.client(config, 'USE mail_system;\n' + (ROOT / 'docs/migrations/008-mysql-ai-settings.sql').read_text(encoding='utf-8'), root=True)
        after = snapshot(config, {table: columns[table] for table in UNCHANGED_TABLES})
        if before != after:
            raise RuntimeError('Historical data mismatch; keep application stopped and inspect backup')
        upgraded = set(runtime.client(config, 'SHOW TABLES;').splitlines())
        if upgraded != EXPECTED_AFTER:
            raise RuntimeError('Unexpected table set after upgrade')
        settings_columns = [line.split('\t')[0] for line in runtime.client(config, 'SHOW COLUMNS FROM `mail_ai_settings`;').splitlines()]
        required = {'account_id', 'provider', 'model', 'encrypted_key', 'key_hint', 'created_at', 'updated_at', 'verified_at'}
        if set(settings_columns) != required:
            raise RuntimeError('AI settings table columns do not match the entity')
        analysis_columns = [line.split('\t')[0] for line in runtime.client(config, 'SHOW COLUMNS FROM `mail_ai_analyses`;').splitlines()]
        if 'provider' not in analysis_columns:
            raise RuntimeError('provider column was not added to the analysis cache')
        if int(runtime.client(config, 'SELECT COUNT(*) FROM mail_ai_analyses;')) != analysis_rows:
            raise RuntimeError('Analysis cache row count changed unexpectedly')
        if runtime.client(config, "SELECT COUNT(*) FROM mail_ai_analyses WHERE engine='DEEPSEEK';") != '0':
            raise RuntimeError('Legacy engine label was not normalized')
        report = {'checked_at': datetime.now(ZoneInfo('Asia/Shanghai')).isoformat(), 'passed': True,
                  'original_tables_and_columns_unchanged': True, 'backup_before_upgrade': True,
                  'tables_before': len(EXPECTED_BEFORE), 'tables_after': len(upgraded),
                  'new_table': 'mail_ai_settings', 'new_table_columns': settings_columns,
                  'analysis_rows_preserved': analysis_rows, 'analysis_engine_normalized': True,
                  'historical_hashes': after, 'database_was_running': was_running,
                  'application_remained_stopped': True}
        (ROOT / 'docs/AI密钥设置数据库升级验收.json').write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        print('AI SETTINGS SCHEMA UPGRADED: 11 tables verified; 12 tables now.')
    finally:
        if not was_running and runtime.healthy(config):
            runtime.client(config, 'SHUTDOWN;', root=True)


if __name__ == '__main__':
    main()
