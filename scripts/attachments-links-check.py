"""Actual current-MySQL attachment/link roundtrip; fictional local accounts only."""
from pathlib import Path
import hashlib
import importlib.util
import json
import secrets
import smtplib
import urllib.error
import urllib.request
from email.message import EmailMessage
from datetime import datetime
from zoneinfo import ZoneInfo

ROOT=Path(__file__).resolve().parents[1]
spec=importlib.util.spec_from_file_location('local_http',ROOT/'scripts/local-mail-roundtrip-check.py')
http=importlib.util.module_from_spec(spec);spec.loader.exec_module(http)


def upload(token,name,data):
    boundary='mail'+secrets.token_hex(16)
    payload=(f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="{name}"\r\n'
             'Content-Type: text/plain\r\n\r\n').encode()+data+f'\r\n--{boundary}--\r\n'.encode()
    req=urllib.request.Request(http.BASE+'/attachments',headers={'Authorization':'Bearer '+token,'Content-Type':'multipart/form-data; boundary='+boundary},data=payload)
    with urllib.request.urlopen(req,timeout=30) as r:return json.load(r)


def main():
    sessions=[];suffix=secrets.token_hex(6);password=secrets.token_urlsafe(20)
    try:
        for prefix in ['filelink-a-','filelink-b-','filelink-outsider-']:
            sessions.append(http.call('/auth/register',body=http.auth_body(http.call, {'email':prefix+suffix,'displayName':'附件超链接验收','password':password})))
        a,b,c=sessions;content='中文附件\n<svg onload="alert(1)">保持文本</svg>'.encode()
        file=upload(a['token'],'proof.txt',content);removed=upload(a['token'],'remove.txt',b'remove')
        body='[项目文档](https://example.org/doc?a=1&b=2)\nhttps://example.net/plain\n[危险](javascript:alert(1))'
        data={'recipients':b['user']['email'],'subject':'MySQL附件链接验收','body':body,'attachmentIds':[file['id'],removed['id']]}
        draft=http.call('/drafts',a['token'],data);http.call('/attachments/'+removed['id'],a['token'],method='DELETE')
        try:http.call('/attachments/'+removed['id'],a['token'])
        except urllib.error.HTTPError as e:assert e.code==404
        else:raise AssertionError('Removed pending attachment still accessible')
        data.update(attachmentIds=[file['id']],draftId=draft['id'],requestId=secrets.token_hex(16))
        task=http.call('/mail/send',a['token'],data);assert task['status']=='DELIVERED'
        assert http.call('/mail/send',a['token'],data)['id']==task['id']
        item=http.call('/mail',b['token'])['items'][0];detail=http.call('/mail/'+str(item['id']),b['token']);assert body in detail['body'].replace('\r\n','\n')
        received=detail['attachments'][0]
        req=urllib.request.Request(http.BASE+'/attachments/'+received['id'],headers={'Authorization':'Bearer '+b['token']})
        with urllib.request.urlopen(req,timeout=30) as response:
            assert 'attachment;' in response.headers['Content-Disposition'];assert hashlib.sha256(response.read()).digest()==hashlib.sha256(content).digest()
        try:http.call('/attachments/'+received['id'],c['token'])
        except urllib.error.HTTPError as e:assert e.code==404
        else:raise AssertionError('Cross-account attachment disclosure')
        assert http.call('/drafts',a['token'])==[]
        # Submit HTML-only MIME through the real custom SMTP to the same MySQL runtime.
        incoming=EmailMessage();incoming['From']=a['user']['email'];incoming['To']=b['user']['email'];incoming['Subject']='HTML-only链接 '+suffix
        incoming.set_content('<p>中文 <a href="https://example.org/html?a=1&amp;b=2">保留链接</a></p>'
            '<script>unsafe-script()</script><img src="https://tracking.invalid/image"><a href="javascript:alert(1)">危险文本</a>',subtype='html',charset='utf-8')
        incoming.add_attachment(content,maintype='application',subtype='octet-stream',filename='html-proof.txt')
        with smtplib.SMTP('127.0.0.1',2525,timeout=30) as smtp:smtp.login(a['user']['email'],password);smtp.send_message(incoming)
        inbox=http.call('/mail',b['token']);html_item=next(x for x in inbox['items'] if x['subject'].startswith('HTML-only'))
        html=http.call('/mail/'+str(html_item['id']),b['token']);assert '[保留链接](https://example.org/html?a=1&b=2)' in html['body']
        assert all(x not in html['body'] for x in ['javascript:','unsafe-script','tracking.invalid','<script>']);assert len(html['attachments'])==1
        result={'verified':True,'checked_at':datetime.now(ZoneInfo('Asia/Shanghai')).isoformat(),'database':'current persistent MySQL8/JPA validate',
            'checks':['real multipart upload','draft association','pending removal gives404','local send/replay returns same job',
                'body named links preserved','attachment SHA256 and Content-Disposition','cross-account attachment404','draft finished after enqueue',
                'HTML-only MIME via actual SMTP2525 preserves anchor URL and attachment','active HTML and tracking images omitted'],
            'attachment_sha256':hashlib.sha256(content).hexdigest(),'external_test_emails_sent':False,'cleanup':'fictional test data retained; sessions revoked'}
        (ROOT/'docs/附件超链接MySQL验证.json').write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
        print('ATTACHMENTS/LINKS VERIFIED: current MySQL, upload/draft/removal, MIME/links, SHA256/download/ownership, HTML-only SMTP import and replay.')
    finally:
        for session in sessions:http.call('/auth/logout',session['token'],method='POST')


if __name__=='__main__':main()
