import os, unittest, secrets
from datetime import timedelta
from unittest.mock import patch
os.environ['DATABASE_URL']='sqlite://'

from fastapi.testclient import TestClient
from sqlalchemy import select, delete
from database import initialize, session, now, Room
import database as database_module
database_module._engine = None
from main import app
from admin.models import Account, OTP, AdminSession, CycleArchive, RateBucket, Audit
from admin import security as sec
from admin.lifecycle import expire, ensure

class AdminTests(unittest.TestCase):
 def setUp(self):
  os.environ['DATABASE_URL']='sqlite://'
  previous=database_module._engine
  database_module._engine=None
  if previous is not None:
   previous.dispose()
  self.env=patch.dict(os.environ,{'ADMIN_ENABLED':'1','ADMIN_SECRET':'local-test-secret-at-least-thirty-two-characters','ADMIN_ORIGIN':'https://testserver'});self.env.start()
  initialize()
  with session() as db,db.begin():
   db.execute(delete(RateBucket))
   self.email='test-'+secrets.token_hex(5)+'@example.test'
   a=Account(
    nickname="관리자테스트",
    login_email=self.email,
    password_hash=sec.PASSWORDS.hash('test-password-long'),
    account_type='ADMIN',
    account_status='ACTIVE',
    admin_role='SUPER_ADMIN',
    approved=True,
   );db.add(a);db.flush();self.account_id=a.id
  self.client=TestClient(app,base_url='https://testserver')
  self.sent=[]
  self.mail=patch('admin.security.send_otp',side_effect=lambda email,code:self.sent.append((email,code)));self.mail.start()
  self.csrf=self.client.get('/admin-api/auth/csrf').json()['csrf']
  self.headers={'Origin':'https://testserver','X-CSRF-Token':self.csrf}
 def tearDown(self):
  self.mail.stop();self.env.stop();self.client.close()
  previous=database_module._engine
  database_module._engine=None
  if previous is not None:
   previous.dispose()
  os.environ['ADMIN_ENABLED']='0'
 def login(self): return self.client.post('/admin-api/auth/login',json={'email':self.email,'password':'test-password-long'},headers=self.headers)
 def verify(self,challenge,code): return self.client.post('/admin-api/auth/verify',json={'challenge':challenge,'code':code},headers=self.headers)
 def auth(self):
  v=self.login();self.assertEqual(v.status_code,200,v.text)
  result=self.verify(v.json()['challenge'],self.sent[-1][1]);self.assertEqual(result.status_code,200,result.text)
  self.admin_headers={'Origin':'https://testserver','X-CSRF-Token':result.json()['csrf']};return result
 def room(self,days=5):
  from workflow import new_meeting
  from workflow_models import CreateMeeting
  config={'title':'관리 검증 '+secrets.token_hex(3),'name':'방장','dates':[(now()+timedelta(days=days)).date().isoformat()],'roles':['진행'],'duration':60,'windowStart':540,'windowEnd':720}
  with session() as db, db.begin():
   return new_meeting(db, CreateMeeting.model_validate(config))
 def test_each_login_otp_and_cookie_logout(self):
  self.assertEqual(self.client.get('/admin-api/rooms').status_code,401)
  login=self.login();self.assertEqual(login.status_code,200)
  self.assertNotIn('token',login.json());self.assertEqual(self.client.get('/admin-api/auth/me').status_code,401)
  reply=self.verify(login.json()['challenge'],self.sent[-1][1]);self.assertEqual(reply.status_code,200)
  cookie=reply.headers['set-cookie'];self.assertIn('HttpOnly',cookie);self.assertIn('Secure',cookie);self.assertNotIn('Max-Age',cookie.split(', __Host-conditional-preauth')[0]);self.assertNotIn('expires=',cookie.split(', __Host-conditional-preauth')[0].lower())
  self.assertEqual(self.client.get('/admin-api/auth/me').status_code,200)
  headers={'Origin':'https://testserver','X-CSRF-Token':reply.json()['csrf']}
  self.assertEqual(self.client.post('/admin-api/auth/logout',json={},headers=headers).status_code,200)
  self.assertEqual(self.client.get('/admin-api/auth/me').status_code,401)
  self.csrf=self.client.get('/admin-api/auth/csrf').json()['csrf'];self.headers['X-CSRF-Token']=self.csrf
  with session() as db,db.begin(): db.get(OTP,self.account_id).sent=now()-timedelta(minutes=2)
  self.assertEqual(self.login().status_code,200);self.assertEqual(len(self.sent),2);self.assertEqual(self.client.get('/admin-api/auth/me').status_code,401)
 def test_otp_expiry_reuse_resend_and_csrf(self):
  self.assertEqual(self.client.post('/admin-api/auth/login',json={'email':self.email,'password':'test-password-long'}).status_code,403)
  first=self.login().json();self.assertEqual(self.client.post('/admin-api/auth/resend',json={'challenge':first['challenge']},headers=self.headers).status_code,429)
  with session() as db,db.begin(): db.get(OTP,self.account_id).expires=now()-timedelta(seconds=1)
  self.assertEqual(self.verify(first['challenge'],self.sent[-1][1]).status_code,401)
  with session() as db,db.begin(): db.get(OTP,self.account_id).sent=now()-timedelta(minutes=2)
  second=self.login().json();code=self.sent[-1][1];self.assertEqual(self.verify(second['challenge'],code).status_code,200)
  # Obtain a new preauth CSRF without creating a session; used OTP still cannot log in again.
  self.headers['X-CSRF-Token']=self.client.get('/admin-api/auth/csrf').json()['csrf']
  self.assertEqual(self.verify(second['challenge'],code).status_code,401)
 def test_combined_five_failures_freeze_and_manual_unlock(self):
  for _ in range(3): self.assertEqual(self.client.post('/admin-api/auth/login',json={'email':self.email,'password':'wrong'},headers=self.headers).status_code,401)
  challenge=self.login().json()['challenge']
  with session() as db: self.assertEqual(db.get(Account,self.account_id).failures,3)
  bad='000000' if self.sent[-1][1]!='000000' else '000001'
  for _ in range(2): self.verify(challenge,bad)
  with session() as db:
   account=db.get(Account,self.account_id);self.assertTrue(account.frozen);self.assertEqual(account.failures,5)
  self.assertEqual(self.login().status_code,403)
  # Operator manually unlocks; password alone must not reset count.
  with session() as db,db.begin(): db.get(Account,self.account_id).frozen=False;db.get(OTP,self.account_id).sent=now()-timedelta(minutes=2)
  self.auth()
  with session() as db: self.assertEqual(db.get(Account,self.account_id).failures,0)
 def test_session_max_age_and_rbac(self):
  self.auth()
  with session() as db,db.begin():
   row=db.scalar(select(AdminSession).where(AdminSession.account_id==self.account_id))
   row.created_at=now()-timedelta(hours=9)
   row.expires=now()-timedelta(seconds=1)
  self.assertEqual(self.client.get('/admin-api/auth/me').status_code,401)
 def test_rooms_filters_transfer_disable_and_viewer(self):
  self.auth();host=self.room();rid=host['meeting']['id'];host_headers={'Authorization':'Bearer '+host['token']}
  from workflow import join_meeting
  from workflow_models import JoinMeeting
  with session() as db, db.begin():
   guest=join_meeting(JoinMeeting(code=host['meeting']['code'], name='새방장'), db)
  listing=self.client.get('/admin-api/rooms',params={'q':host['meeting']['code']});self.assertEqual(listing.status_code,200,listing.text);self.assertEqual(listing.json()['total'],1)
  detail=self.client.get('/admin-api/rooms/'+rid).json();self.assertEqual(len(detail['meeting']['participants']),2)
  def action(name,**extra):
   revision=self.client.get('/admin-api/rooms/'+rid).json()['revision']
   return self.client.post('/admin-api/rooms/'+rid+'/actions',headers=self.admin_headers,json={'action':name,'expectedRevision':revision,'reason':'검증용 관리자 작업',**extra})
  self.assertEqual(action('transfer',memberId=guest['actorId']).status_code,200)
  revision=self.client.get('/v1/meetings/'+rid,headers=host_headers).json()['revision']
  self.assertEqual(self.client.request('DELETE','/v1/meetings/'+rid,headers=host_headers,json={'expectedRevision':revision}).status_code,403)
  self.assertEqual(action('disable').status_code,200)
  self.assertEqual(self.client.get('/v1/meetings/'+rid,headers=host_headers).status_code,403)
  self.assertEqual(action('enable').status_code,200)
  self.assertEqual(self.client.get('/v1/meetings/'+rid,headers=host_headers).status_code,200)
  with session() as db,db.begin(): db.get(Account,self.account_id).role='VIEWER'
  self.assertEqual(action('disable').status_code,403)
  self.assertEqual(self.client.get('/admin-api/accounts').status_code,403)
 def test_expiry_extension_history_and_idempotency(self):
  self.auth();host=self.room();rid=host['meeting']['id'];headers={'Authorization':'Bearer '+host['token']}
  with session() as db,db.begin():
   room=db.get(Room,rid);life=ensure(db,room);room.config=dict(room.config,dates=[(now()-timedelta(days=2)).date().isoformat()]);expire(db,room)
   self.assertEqual(life.state,'EXPIRED');revision=room.revision
  body={'action':'extend','expectedRevision':revision,'reason':'새 일정으로 재개 승인','dates':[(now()+timedelta(days=6)).date().isoformat()]}
  key=secrets.token_hex(20);h=self.admin_headers|{'Idempotency-Key':key}
  response=self.client.post('/admin-api/rooms/'+rid+'/actions',json=body,headers=h);self.assertEqual(response.status_code,200,response.text)
  repeat=self.client.post('/admin-api/rooms/'+rid+'/actions',json=body,headers=h);self.assertEqual(repeat.status_code,200,repeat.text);self.assertTrue(repeat.json()['replayed'])
  current=self.client.get('/v1/meetings/'+rid,headers=headers).json();self.assertEqual(current['code'],host['meeting']['code']);self.assertFalse(current['participants'][0]['submitted']);self.assertEqual(current['participants'][0]['consent'],'pending');self.assertEqual(current['plan']['assignments'],[])
  with session() as db: self.assertEqual(len(list(db.scalars(select(CycleArchive).where(CycleArchive.scope==f'extend:{rid}')))),1)
  body['dates']=[(now()+timedelta(days=7)).date().isoformat()]
  self.assertEqual(self.client.post('/admin-api/rooms/'+rid+'/actions',json=body,headers=h).status_code,409)
 def test_confirmed_expiry_cancelled_and_late_actual_end(self):
  host=self.room();rid=host['meeting']['id']
  with session() as db,db.begin():
   room=db.get(Room,rid);room.config=dict(room.config,dates=[(now()-timedelta(days=2)).date().isoformat()]);room.status='finalized'
   life=ensure(db,room);life.actual_end=now()+timedelta(hours=2)
   expire(db,room);self.assertEqual(life.state,'ACTIVE')
   expire(db,room,now()+timedelta(hours=3));self.assertEqual(life.state,'CLOSED_CONFIRMED')
   rev=room.revision;expire(db,room,now()+timedelta(days=3));self.assertEqual(room.revision,rev)
  cancelled=self.room()
  with session() as db,db.begin():
   room=db.get(Room,cancelled['meeting']['id']);room.status='cancelled';self.assertEqual(expire(db,room).state,'CANCELLED')
 def test_admin_unlock_csrf_self_protection_and_session_revocation(self):
  self.auth()
  with session() as db,db.begin():
   other=Account(
    login_email='locked-'+secrets.token_hex(5)+'@example.test',
    password_hash=sec.PASSWORDS.hash('long-test-password'),
    nickname='잠긴관리자',
    account_type='ADMIN',
    account_status='FROZEN',
    admin_role='OPERATOR',
    failures=5,
    approved=True,
   );db.add(other);db.flush();oid=other.id
   raw_token='revoked-test-token-'+secrets.token_hex(8)
   db.add(AdminSession(digest=sec.digest(raw_token),account_id=oid,csrf='unused',expires=now()+timedelta(hours=1)))
  path='/admin-api/accounts/'+oid+'/actions';body={'action':'unfreeze','expectedRevision':1,'reason':'운영자 확인 후 수동 해제'}
  self.assertEqual(self.client.post(path,json=body).status_code,403)
  self.assertEqual(self.client.post(path,json=body,headers=self.admin_headers).status_code,200)
  with session() as db:
   self.assertFalse(db.get(Account,oid).frozen);self.assertEqual(db.get(Account,oid).failures,5)
   row=db.scalar(select(AdminSession).where(AdminSession.token_hash==sec.digest(raw_token)));self.assertTrue(row.revoked)
  self.assertEqual(self.client.post('/admin-api/accounts/'+self.account_id+'/actions',json=body,headers=self.admin_headers).status_code,403)
 def test_v21_initialize_preserves_existing_rooms(self):
  host=self.room()
  initialize()
  with session() as db:self.assertEqual(db.get(Room,host['meeting']['id']).code,host['meeting']['code'])
 def test_account_rate_limit(self):
  self.login()
  with session() as db,db.begin():db.get(RateBucket,sec.digest('account:'+self.email)).count=20
  self.assertEqual(self.login().status_code,429)
 def test_statutory_audit_keeps_signature_retention_and_other_rows(self):
  self.auth()
  self.assertEqual(self.client.get('/admin-api/accounts',headers=self.admin_headers).status_code,200)
  listed=self.client.get('/admin-api/audit',headers=self.admin_headers)
  self.assertEqual(listed.status_code,200,listed.text)
  items=listed.json()['items']
  access=[item for item in items if item['reason']=='개인정보 조회: 관리자 계정 목록']
  self.assertEqual(len(access),1)
  self.assertEqual(access[0]['integrity'],'ok')
  self.assertEqual(access[0]['sourceIp'],'testclient')
  self.assertNotIn('[[audit-v1]]',access[0]['reason'])
  login_rows=[item for item in items if item['action']=='login.success']
  self.assertEqual(login_rows[0]['integrity'],'ok')
  self.assertEqual(login_rows[0]['sourceIp'],'testclient')
  with session() as db,db.begin():
   row=db.get(Audit,access[0]['id'])
   row.reason=row.reason.replace('관리자 계정 목록','바뀐 목록')
   old_access=sec.log(db,self.account_id,'privacy.access','old','개인정보 조회: 모임 목록',source_ip='198.51.100.2',target_type='room')
   old_access.occurred_at=now()-timedelta(days=367)
   young_access=sec.log(db,self.account_id,'privacy.access','young','개인정보 조회: 모임 목록',source_ip='198.51.100.3',target_type='room')
   old_permission=sec.log(db,'server-operator','account.create',self.account_id,'운영자 계정 부여')
   old_permission.occurred_at=now()-timedelta(days=1100)
   young_permission=sec.log(db,self.account_id,'account.role',self.account_id,'역할 변경',source_ip='198.51.100.4')
   old_other=sec.log(db,self.account_id,'room.disable','room-kept','모임 중지')
   old_other.occurred_at=now()-timedelta(days=2000)
   kept={young_access.id,young_permission.id,old_other.id,login_rows[0]['id']}
   dropped={old_access.id,old_permission.id}
  result=sec.purge_expired_statutory_audit_logs()
  self.assertGreaterEqual(result['access'],1)
  self.assertGreaterEqual(result['permission'],1)
  with session() as db:
   for item_id in dropped: self.assertIsNone(db.get(Audit,item_id))
   for item_id in kept: self.assertIsNotNone(db.get(Audit,item_id))
  again=self.client.get('/admin-api/audit',headers=self.admin_headers)
  tampered=[item for item in again.json()['items'] if item['id']==access[0]['id']]
  self.assertEqual(tampered[0]['integrity'],'mismatch')
  self.assertEqual(tampered[0]['reason'],'개인정보 조회: 바뀐 목록')
 def test_missing_signature_is_distinct_from_legacy(self):
  self.assertEqual(sec.ACCESS_KEEP.days,366)
  self.assertEqual(sec.PERMISSION_KEEP.days,366*3)
  self.auth()
  with session() as db,db.begin():
   first=sec.log(db,self.account_id,'privacy.access','first','개인정보 조회: 모임 목록',source_ip='198.51.100.8',target_type='room')
   second=sec.log(db,self.account_id,'privacy.access','second','개인정보 조회: 모임 목록',source_ip='198.51.100.9',target_type='room')
   first.reason='개인정보 조회: 모임 목록'
   early=Audit(admin_account_id=self.account_id,action_type='room.note',target_type='room',target_id='early',reason='서명 이전 기록',occurred_at=now()-timedelta(days=3))
   db.add(early);db.flush()
   ids=(first.id,second.id,early.id)
  listed=self.client.get('/admin-api/audit',headers=self.admin_headers)
  self.assertEqual(listed.status_code,200,listed.text)
  found={item['id']:item for item in listed.json()['items']}
  self.assertEqual(found[ids[0]]['integrity'],'missing')
  self.assertEqual(found[ids[1]]['integrity'],'ok')
  self.assertEqual(found[ids[2]]['integrity'],'legacy')
 def test_cli_create_records_execution_channel(self):
  from admin.cli import main
  email='cli-'+secrets.token_hex(4)+'@example.test'
  with patch('sys.argv',['admin-cli','create',email,'--role','VIEWER','--reason','심사 계정 준비']),patch('admin.cli.getpass.getpass',side_effect=['long-test-password','long-test-password']):
   main()
  self.auth()
  listed=self.client.get('/admin-api/audit',headers=self.admin_headers)
  self.assertEqual(listed.status_code,200,listed.text)
  rows=[item for item in listed.json()['items'] if item['action']=='account.create' and item['reason'].endswith('실행=CLI')]
  self.assertEqual(len(rows),1,listed.text)
  self.assertEqual(rows[0]['sourceIp'],'cli')
  self.assertEqual(rows[0]['integrity'],'ok')
  self.assertNotIn('long-test-password',listed.text)
 def test_smtp_failure_never_returns_otp_or_session(self):
  with patch('admin.security.send_otp',side_effect=RuntimeError('secret SMTP password')):
   response=self.login();self.assertEqual(response.status_code,503);self.assertNotIn('secret',response.text)
  self.assertEqual(self.client.get('/admin-api/auth/me').status_code,401)

if __name__=='__main__': unittest.main()
