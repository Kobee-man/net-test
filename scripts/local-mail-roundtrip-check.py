"""Exercise current MySQL-backed HTTP app and self-written SMTP; no external mail."""
import hashlib
import json
from pathlib import Path
import secrets
import smtplib
import urllib.error
import urllib.request
from email.message import EmailMessage
from datetime import datetime
from zoneinfo import ZoneInfo

ROOT=Path(__file__).resolve().parents[1]
import sys
sys.path.insert(0, str(ROOT / 'scripts'))
from captcha import auth_body
BASE='http://127.0.0.1:8080/api'


def call(path, token=None, body=None, method=None):
    headers={'Content-Type':'application/json'}
    if token: headers['Authorization']='Bearer '+token
    request=urllib.request.Request(BASE+path,headers=headers,method=method,
        data=None if body is None else json.dumps(body).encode())
    with urllib.request.urlopen(request,timeout=30) as response: return json.load(response)


def main():
    domain=call('/health')['domain']
    suffix=secrets.token_hex(5);password=secrets.token_urlsafe(20);sessions=[]
    try:
        for name in ['round-a-','round-b-']:
            sessions.append(call('/auth/register',body=auth_body(call, {'email':name+suffix,'displayName':'站内互发验收','password':password})))
        a,b=sessions
        assert call('/mailbox-bindings',a['token'])==[] and call('/mailbox-bindings',b['token'])==[]
        # Standard client authenticates to the actual custom SMTP server.
        content=b'local roundtrip attachment\x00\xff';message=EmailMessage()
        message['From']=a['user']['email'];message['To']=b['user']['email'];message['Subject']='站内SMTP双向验收 '+suffix
        message.set_content('甲发给乙：中文正文\n.点开头行\n互发无需QQ绑定',charset='utf-8')
        message.add_attachment(content,maintype='application',subtype='octet-stream',filename='roundtrip.bin')
        with smtplib.SMTP('127.0.0.1',2525,timeout=30) as smtp:
            smtp.login(a['user']['email'],password);smtp.send_message(message)
        inbox=call('/mail',b['token']);assert inbox['total']==1
        detail=call('/mail/'+str(inbox['items'][0]['id']),b['token'])
        assert '甲发给乙' in detail['body'] and '.点开头行' in detail['body'] and detail['sender']==a['user']['email']
        attachment=detail['attachments'][0]
        req=urllib.request.Request(BASE+'/attachments/'+attachment['id'],headers={'Authorization':'Bearer '+b['token']})
        with urllib.request.urlopen(req,timeout=30) as response: assert hashlib.sha256(response.read()).digest()==hashlib.sha256(content).digest()
        response=call('/mail/send',b['token'],{'recipients':a['user']['email'],'subject':'Re: 站内互发 '+suffix,
            'body':'乙已收到并回复甲','attachmentIds':[],'inReplyTo':detail['rfcMessageId'],'requestId':secrets.token_hex(16)})
        assert response['status']=='DELIVERED' and response['sender']==b['user']['email']
        incoming=call('/mail',a['token']);assert incoming['total']==1
        reply=call('/mail/'+str(incoming['items'][0]['id']),a['token'])
        assert reply['sender']==b['user']['email'] and '乙已收到并回复甲' in reply['body']
        # Deny cross-account read; preserve per-user read/star/trash state.
        try: call('/mail/'+str(incoming['items'][0]['id']),b['token'])
        except urllib.error.HTTPError as error: assert error.code==404
        else: raise AssertionError('Cross-account message access allowed')
        call('/mail/'+str(incoming['items'][0]['id']),a['token'],{'read':False,'starred':True},'PATCH')
        assert call('/mail',b['token'])['items'][0]['starred'] is False
        result={'verified':True,'checked_at':datetime.now(ZoneInfo('Asia/Shanghai')).isoformat(),'database':'current persistent MySQL runtime',
            'test_accounts':[a['user']['email'],b['user']['email']],
            'checks':['A -> B through real SMTP2525 with password authentication','Chinese body and dot line','attachment SHA256',
                'B -> A HTTP reply persisted as DELIVERED','both inboxes and senders','cross-account access denied','per-user flags isolated','neither account has external binding'],
            'external_email_sent':False,'evidence':'automated protocol and HTTP checks, not user-performed acceptance',
            'session_cleanup':'revoked in finally; fictional test accounts and test messages retained'}
        (ROOT/'docs/站内双向收发验证.json').write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
        print('LOCAL ROUNDTRIP VERIFIED: SMTP A->B, HTTP B->A, Chinese/dot-lines, attachment SHA256, private state and access control.')
    finally:
        for session in sessions: call('/auth/logout',session['token'],method='POST')


if __name__=='__main__': main()
