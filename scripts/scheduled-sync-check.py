"""Verify real scheduler + current MySQL using invalid-secret local-only fixtures."""
import importlib.util
import json
from pathlib import Path
import secrets
import time
import urllib.error
from datetime import datetime
from zoneinfo import ZoneInfo

ROOT=Path(__file__).resolve().parents[1]


def module(name,path):
    spec=importlib.util.spec_from_file_location(name,path)
    value=importlib.util.module_from_spec(spec);spec.loader.exec_module(value);return value


def main():
    http=module('local_mail',ROOT/'scripts/local-mail-roundtrip-check.py')
    runtime=module('mysql_runtime',ROOT/'scripts/mysql-runtime.py');config=runtime.load()
    if not runtime.healthy(config): raise RuntimeError('Owned MySQL identity not verified')
    suffix=secrets.token_hex(6);sessions=[];owners=[]
    try:
        for prefix in ['schedule-check-','schedule-inactive-']:
            session=http.call('/auth/register',body=http.auth_body(http.call, {'email':prefix+suffix,'displayName':'定时同步MySQL夹具','password':secrets.token_urlsafe(20)}))
            sessions.append(session);owners.append(int(session['user']['id']))
        a,b=sessions;uid=owners[0]
        # Deliberately invalid ciphertext: SecretBox rejects it before Store.connect can open a socket.
        # Hosts point only at loopback; these do not represent verified mailbox bindings.
        for owner,tag,enabled in [(uid,'due',1),(uid,'paused',0),(owners[1],'inactive',1)]:
            runtime.client(config,"INSERT INTO mailbox_bindings (account_id,active,email,provider,encrypted_secret,smtp_host,smtp_port,smtp_implicit_tls,imap_host,imap_port,last_uid,auto_sync_enabled,sync_failures) VALUES "
                f"({owner},b'0','fixture-{tag}-{suffix}@example.invalid','test','non-network-invalid-secret','127.0.0.1',1,b'1','127.0.0.1',1,123,b'{enabled}',0);")
        runtime.client(config,f'UPDATE mail_accounts SET active=0 WHERE id={owners[1]};')
        initial=http.call('/mailbox-bindings',a['token']);due=next(x for x in initial if 'fixture-due-' in x['email']);paused=next(x for x in initial if 'fixture-paused-' in x['email'])
        assert due['autoSyncAvailable'] is True and due['syncIntervalSeconds']==60
        try: http.call(f"/mailbox-bindings/{due['id']}/auto-sync",b['token'],{'enabled':False},'PATCH')
        except urllib.error.HTTPError as error: assert error.code in (401,404)
        else: raise AssertionError('Cross-owner automatic sync change allowed')
        for _ in range(30):
            rows=http.call('/mailbox-bindings',a['token']);current=next(x for x in rows if x['id']==due['id'])
            if current['syncFailures']==1: break
            time.sleep(1)
        else: raise RuntimeError('Actual scheduler did not persist the due attempt')
        assert current['lastSyncAttemptAt'] and current['nextSyncAt'] and current['lastUid']==123
        assert next(x for x in rows if x['id']==paused['id'])['lastSyncAttemptAt']==''
        assert runtime.client(config,f'SELECT sync_failures FROM mailbox_bindings WHERE account_id={owners[1]};')=='0'
        stopped=http.call(f"/mailbox-bindings/{due['id']}/auto-sync",a['token'],{'enabled':False},'PATCH')
        assert stopped['autoSyncEnabled'] is False and stopped['nextSyncAt']==''
        resumed=http.call(f"/mailbox-bindings/{due['id']}/auto-sync",a['token'],{'enabled':True},'PATCH')
        assert resumed['autoSyncEnabled'] is True and resumed['nextSyncAt'] and resumed['syncFailures']==0
        report={'verified':True,'checked_at':datetime.now(ZoneInfo('Asia/Shanghai')).isoformat(),'database':'current persistent MySQL8/JPA validate',
            'checks':['actual scheduled tick dispatches due binding without HTTP sync','failure attempt/time/deadline persisted','UID cursor retained on failure',
                'paused binding not attempted','inactive account not attempted','pause/resume API persists and resets deadline'],
            'fixture_scope':'invalid ciphertext rejected locally before socket connect; no actual provider login or email sent by fixture',
            'cleanup':'synthetic bindings deleted, test sessions revoked; fictional accounts retained',
            'external_real_mailbox':'existing real bindings participate normally in enabled production scheduler; no email contents or credentials inspected by this check'}
        (ROOT/'docs/定时同步MySQL验证.json').write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
        print('SCHEDULED SYNC VERIFIED: real scheduler, persisted attempt/backoff, pause/resume, paused and inactive exclusion. Synthetic bindings cleaned.')
    finally:
        for owner in owners: runtime.client(config,f'DELETE FROM mailbox_bindings WHERE account_id={owner};')
        for session in sessions:
            try: http.call('/auth/logout',session['token'],method='POST')
            except urllib.error.HTTPError as error:
                if error.code!=401: raise
        # Deactivated users cannot call logout; explicitly revoke only their synthetic sessions.
        for owner in owners: runtime.client(config,f'DELETE FROM login_sessions WHERE account_id={owner};')


if __name__=='__main__': main()
