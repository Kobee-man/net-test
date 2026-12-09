"""Check current MySQL/JPA multi-binding operations using fictional, non-network fixtures."""
import importlib.util
import json
from pathlib import Path
import secrets
from datetime import datetime
from zoneinfo import ZoneInfo

ROOT=Path(__file__).resolve().parents[1]


def module(name,path):
    spec=importlib.util.spec_from_file_location(name,path)
    value=importlib.util.module_from_spec(spec);spec.loader.exec_module(value);return value


def main():
    http=module('roundtrip',ROOT/'scripts/local-mail-roundtrip-check.py')
    runtime=module('mysql_runtime',ROOT/'scripts/mysql-runtime.py')
    config=runtime.load()
    if not runtime.healthy(config): raise RuntimeError('Owned MySQL identity not verified')
    suffix=secrets.token_hex(6);sessions=[]
    try:
        for name in ['multi-db-a-','multi-db-b-']:
            sessions.append(http.call('/auth/register',body=http.auth_body(http.call, {'email':name+suffix,'displayName':'多邮箱MySQL隔离夹具','password':secrets.token_urlsafe(20)})))
        a,b=sessions;uid=int(a['user']['id'])
        # These are deliberate database fixtures, not successful official-mailbox bindings.
        # No usable authorization code and no network login/send is attempted.
        runtime.client(config,"INSERT INTO mailbox_bindings (account_id,active,email,provider,encrypted_secret,smtp_host,smtp_port,smtp_implicit_tls,imap_host,imap_port,last_uid) VALUES "
            f"({uid},b'1','fixture-one-{suffix}@example.invalid','test','non-network-test-fixture','localhost',1,b'1','localhost',1,123),"
            f"({uid},b'0','fixture-two-{suffix}@example.invalid','test','non-network-test-fixture','localhost',1,b'1','localhost',1,456);")
        bindings=http.call('/mailbox-bindings',a['token']);assert len(bindings)==2
        assert 'encryptedSecret' not in json.dumps(bindings) and 'non-network-test-fixture' not in json.dumps(bindings)
        first,second=bindings
        http.call(f"/mailbox-bindings/{second['id']}/activate",a['token'],method='POST')
        after=http.call('/mailbox-bindings',a['token']);assert sum(x['active'] for x in after)==1
        assert http.call('/mailbox-binding',a['token'])['id']==second['id']
        assert [x['lastUid'] for x in after]==[123,456]
        for method,path in [('POST',f"/mailbox-bindings/{first['id']}/activate"),('DELETE',f"/mailbox-bindings/{first['id']}"),('POST',f"/mailbox-bindings/{first['id']}/sync")]:
            try: http.call(path,b['token'],method=method)
            except http.urllib.error.HTTPError as error: assert error.code==404
            else: raise AssertionError('Cross-owner binding operation allowed')
        # Duplicate is rejected before verifyBinding(), so it cannot contact a provider.
        duplicate={'provider':'qq','email':'duplicate-'+suffix+'@qq.com','secret':'non-network-test-fixture'}
        runtime.client(config,f"UPDATE mailbox_bindings SET email='{duplicate['email']}' WHERE id={int(first['id'])} AND account_id={uid};")
        try: http.call('/mailbox-bindings',a['token'],duplicate)
        except http.urllib.error.HTTPError as error: assert error.code==409
        else: raise AssertionError('Duplicate email allowed')
        # Local mail remains campus.test even while an external binding is current.
        task=http.call('/mail/send',a['token'],{'recipients':b['user']['email'],'subject':'站内路由不受外部切换影响','body':'仅站内发送','attachmentIds':[],'requestId':secrets.token_hex(16)})
        assert task['status']=='DELIVERED' and task['sender']==a['user']['email']
        http.call(f"/mailbox-bindings/{second['id']}",a['token'],method='DELETE')
        assert http.call('/mailbox-binding',a['token'])['id']==first['id']
        http.call(f"/mailbox-bindings/{first['id']}",a['token'],method='DELETE')
        assert http.call('/mailbox-bindings',a['token'])==[]
        report={'verified':True,'checked_at':datetime.now(ZoneInfo('Asia/Shanghai')).isoformat(),'database':'current persistent MySQL8/JPA validate',
            'checks':['two rows per account','safe list without ciphertext','activate persists exactly one current binding','independent cursors preserved',
                'cross-owner activate/delete/sync rejected','duplicate address returns409 before network validation','local route keeps campus sender with active binding',
                'delete active selects remaining binding','last binding deletion leaves empty list'],
            'fixture_scope':'non-network synthetic database fixtures only; not real mailbox login/send evidence','external_network_used':False,
            'fixture_cleanup':'bindings removed in finally, sessions revoked; fictional accounts retained'}
        (ROOT/'docs/MySQL多邮箱接口验证.json').write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
        print('MYSQL MULTI BINDINGS VERIFIED: switch, independent cursors, ownership, duplicates, local sender and deletion fallback. No external network.')
    finally:
        if sessions:
            runtime.client(config,f"DELETE FROM mailbox_bindings WHERE account_id={int(sessions[0]['user']['id'])};")
        for session in sessions: http.call('/auth/logout',session['token'],method='POST')


if __name__=='__main__': main()
