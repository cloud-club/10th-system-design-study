#!/usr/bin/env python3
"""Provision PROCESS-only exporter accounts using a temporary MySQL startup SQL file.
Restarts each DB twice, sequentially. Run outside load tests; existing data and root credentials are untouched.
Credentials stay in Kubernetes Secrets. No --skip-grant-tables is used.
"""
import subprocess,json,secrets,copy,argparse
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--kubeconfig',required=True)
parser.add_argument('--teams',default='abc')
args=parser.parse_args()
assert args.teams and set(args.teams)<=set('abc')
K=['kubectl','--kubeconfig',args.kubeconfig]
def run(args,data=None):
 p=subprocess.run(K+args,input=data,text=True,stdout=subprocess.PIPE,stderr=subprocess.PIPE)
 if p.returncode: raise RuntimeError('kubectl '+ ' '.join(args[:5])+': '+p.stderr)
 return p.stdout
def apply(m): return run(['apply','-f','-'],json.dumps(m))
for t in args.teams:
 ns='team-'+t
 dep=json.loads(run(['-n',ns,'get','deploy','db','-o','json']))
 original=copy.deepcopy(dep['spec']['template']['spec'])
 assert all(not a.startswith('--init-file') for a in original['containers'][0].get('args',[]))
 password=secrets.token_hex(24)
 sql="CREATE USER IF NOT EXISTS 'metrics_exporter'@'%' IDENTIFIED BY '"+password+"' WITH MAX_USER_CONNECTIONS 3;\nALTER USER 'metrics_exporter'@'%' IDENTIFIED BY '"+password+"' WITH MAX_USER_CONNECTIONS 3;\nGRANT PROCESS ON *.* TO 'metrics_exporter'@'%';\n"
 apply({'apiVersion':'v1','kind':'Secret','metadata':{'name':'monitoring-grant-bootstrap','namespace':ns},'stringData':{'grant.sql':sql}})
 spec=copy.deepcopy(original)
 spec.setdefault('volumes',[]).append({'name':'monitoring-grant','secret':{'secretName':'monitoring-grant-bootstrap'}})
 c=spec['containers'][0];c.setdefault('args',[]).append('--init-file=/run/monitoring-grant/grant.sql');c.setdefault('volumeMounts',[]).append({'name':'monitoring-grant','mountPath':'/run/monitoring-grant','readOnly':True})
 patch=[{'op':'replace','path':'/spec/template/spec','value':spec}]
 try:
  run(['-n',ns,'patch','deploy','db','--type=json','--patch-file=/dev/stdin'],json.dumps(patch))
  print(ns+': granting monitoring permission',flush=True)
  run(['-n',ns,'rollout','status','deploy/db','--timeout=180s'])
  config='[client]\nhost=db.'+ns+'\nport=3306\nuser=metrics_exporter\npassword='+password+'\n'
  # Validate credentials and PROCESS permission before replacing exporter credentials.
  script='cat > /tmp/monitor-verify.cnf; chmod 600 /tmp/monitor-verify.cnf; mysql --defaults-extra-file=/tmp/monitor-verify.cnf -N -e "SELECT COUNT(*) FROM information_schema.innodb_trx; SHOW GRANTS"; result=$?; rm -f /tmp/monitor-verify.cnf; exit $result'
  out=run(['-n',ns,'exec','-i','deploy/db','--','sh','-c',script],config.replace('host=db.'+ns,'host=127.0.0.1'))
  assert 'PROCESS' in out
  apply({'apiVersion':'v1','kind':'Secret','metadata':{'name':'mysql-exporter-'+t,'namespace':'ops'},'stringData':{'my.cnf':config}})
  print(ns+': PROCESS verified; exporter secret updated',flush=True)
 finally:
  run(['-n',ns,'patch','deploy','db','--type=json','--patch-file=/dev/stdin'],json.dumps([{'op':'replace','path':'/spec/template/spec','value':original}]))
  run(['-n',ns,'rollout','status','deploy/db','--timeout=180s'])
  run(['-n',ns,'delete','secret','monitoring-grant-bootstrap'])
  print(ns+': normal startup restored, temporary SQL removed',flush=True)
