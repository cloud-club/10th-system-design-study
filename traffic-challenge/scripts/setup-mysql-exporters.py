#!/usr/bin/env python3
"""Copy each team's existing DB credential into an ops-only exporter config Secret.
No credentials are printed or written to disk. Re-run after DB password rotation.
Existing dedicated PROCESS-capable exporter credentials are preserved.
For a fresh database, run grant-mysql-monitoring.py before enabling innodb_trx.
"""
import argparse
import base64
import json
import subprocess

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--kubeconfig', required=True)
args = parser.parse_args()
k = ['kubectl', '--kubeconfig', args.kubeconfig]
for team in 'abc':
    existing = subprocess.run(k + ['-n', 'ops', 'get', 'secret', 'mysql-exporter-' + team, '-o', 'json'], capture_output=True, text=True)
    if existing.returncode == 0:
        current = base64.b64decode(json.loads(existing.stdout)['data']['my.cnf']).decode()
        if 'user=metrics_exporter' in current:
            print('mysql-exporter-' + team + ': preserving dedicated monitoring credential')
            continue
    secret = json.loads(subprocess.check_output(k + ['-n', 'team-' + team, 'get', 'secret', 'store-db', '-o', 'json']))
    password = base64.b64decode(secret['data']['password']).decode()
    config = '[client]\nhost=db.team-' + team + '\nport=3306\nuser=traffic\npassword=' + json.dumps(password) + '\n'
    manifest = {'apiVersion': 'v1', 'kind': 'Secret', 'metadata': {'name': 'mysql-exporter-' + team, 'namespace': 'ops'}, 'type': 'Opaque', 'data': {'my.cnf': base64.b64encode(config.encode()).decode()}}
    subprocess.run(k + ['apply', '-f', '-'], input=json.dumps(manifest), text=True, check=True)
