"""Isolated MySQL 8 check: canonical DDL + Hibernate validate + real aggregate/permission tests."""
import json
import os
from pathlib import Path
import secrets
import shutil
import subprocess
import tempfile
import time
import xml.etree.ElementTree as ET
from datetime import datetime
from zoneinfo import ZoneInfo
from importlib.util import spec_from_file_location, module_from_spec

ROOT=Path(__file__).resolve().parents[1]
spec=spec_from_file_location('mysql_check',ROOT/'scripts/mysql-check.py')
helper=module_from_spec(spec); spec.loader.exec_module(helper)


def main():
    work=Path(tempfile.mkdtemp(prefix='mail-superadmin-mysql-'))
    port=helper.free_port(); root_password=secrets.token_hex(24); app_password=secrets.token_hex(24)
    process=None
    with (work/'private-server.log').open('wb') as log:
        try:
            helper.run([helper.MYSQL_BIN/'mysqld.exe','--no-defaults','--initialize-insecure',
                        '--basedir='+str(helper.MYSQL_BIN.parent),'--datadir='+str(work/'db')],timeout=120)
            process=subprocess.Popen([str(helper.MYSQL_BIN/'mysqld.exe'),'--no-defaults','--console',
                '--basedir='+str(helper.MYSQL_BIN.parent),'--datadir='+str(work/'db'),'--bind-address=127.0.0.1',
                '--port='+str(port),'--mysqlx=OFF','--innodb-buffer-pool-size=64M','--performance-schema=OFF',
                '--default-time-zone=+00:00'],stdout=log,stderr=log,creationflags=helper.HIDDEN)
            client=[helper.MYSQL_BIN/'mysql.exe','--no-defaults','--host=127.0.0.1','--protocol=TCP','--port='+str(port),'--user=root','--default-character-set=utf8mb4']
            for _ in range(90):
                try: helper.run(client,input=b'SELECT 1;',timeout=3); break
                except Exception:
                    if process.poll() is not None: raise RuntimeError('Disposable MySQL exited')
                    time.sleep(.5)
            else: raise RuntimeError('Disposable MySQL readiness timeout')
            helper.run(client,input=("ALTER USER 'root'@'localhost' IDENTIFIED BY '"+root_password+"';"
                "CREATE DATABASE super_admin_check CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin;"
                "CREATE USER 'super_admin_check'@'127.0.0.1' IDENTIFIED BY '"+app_password+"';"
                "GRANT SELECT,INSERT,UPDATE,DELETE ON super_admin_check.* TO 'super_admin_check'@'127.0.0.1';").encode(),timeout=15)
            env=os.environ.copy(); env['MYSQL_PWD']=root_password
            helper.run(client,input=('USE super_admin_check;\n'+(ROOT/'docs/mysql-schema.sql').read_text(encoding='utf-8')).encode(),env=env,timeout=30)
            env.pop('MYSQL_PWD')
            # Fixed role is configured only through this disposable fixture, never public request data.
            env.update(SUPER_ADMIN_TEST_DB_URL=f'jdbc:mysql://127.0.0.1:{port}/super_admin_check?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&allowPublicKeyRetrieval=true&useSSL=false',
                       SUPER_ADMIN_TEST_DB_PASSWORD=app_password,MAIL_SUPER_ADMIN_EMAIL='bootstrap-check',MAIL_SUPER_ADMIN_PASSWORD=secrets.token_urlsafe(24),
                       MAIL_ADMIN_EMAIL='',MAIL_ADMIN_PASSWORD='')
            with (ROOT/'data/super-admin-mysql-test.log').open('wb') as testlog:
                result=subprocess.run([shutil.which('mvn.cmd'),'-B','-ntp','-Dtest=MySqlSuperAdminTest','test'],cwd=ROOT/'backend',
                    env=env,stdout=testlog,stderr=testlog,creationflags=helper.HIDDEN,timeout=180)
            if result.returncode: raise RuntimeError('MySQL tests failed; see data/super-admin-mysql-test.log')
            suite=ET.parse(ROOT/'backend/target/surefire-reports/TEST-edu.mailpractice.MySqlSuperAdminTest.xml').getroot()
            assert int(suite.attrib['tests'])==9 and suite.attrib['failures']=='0' and suite.attrib['errors']=='0'
            report={'passed':True,'checked_at':datetime.now(ZoneInfo('Asia/Shanghai')).isoformat(),'tests':9,
                    'canonical_schema_imported':True,'hibernate_ddl_mode':'validate','application_user':'DML only',
                    'checks':['real MySQL aggregation/paging/metadata projections','ban/unban/session/SMTP/sync gating',
                              'ordinary and legacy admin forbidden','restore isolation/idempotence/audit',
                              'SQL injection and literal wildcard search','explicit superadmin bootstrap/password hashing',
                              'user detail with multiple external SMTP/IMAP bindings and credential exclusion'],
                    'real_user_data_used':False,'existing_databases_touched':False,'fixture_directory':str(work)}
            (ROOT/'docs/超管MySQL专项验收.json').write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
            print('SUPER ADMIN MYSQL CHECK OK: 9 tests, canonical schema validates; DML-only account; no real mail.')
        finally:
            if process and process.poll() is None:
                process.terminate()
                try: process.wait(timeout=15)
                except subprocess.TimeoutExpired: process.kill(); process.wait(timeout=10)


if __name__=='__main__': main()
