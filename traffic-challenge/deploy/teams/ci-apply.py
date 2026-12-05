"""Validate and apply only the selected team's declarative resources."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import yaml

ALLOWED = {
    ('apps/v1', 'Deployment'), ('apps/v1', 'StatefulSet'),
    ('v1', 'Service'), ('v1', 'ConfigMap'), ('v1', 'PersistentVolumeClaim'),
    ('autoscaling/v2', 'HorizontalPodAutoscaler'),
    ('policy/v1', 'PodDisruptionBudget'),
    ('batch/v1', 'Job'), ('batch/v1', 'CronJob'),
}

def validate(obj, team):
    assert isinstance(obj, dict), 'Each YAML document must be an object'
    assert (obj.get('apiVersion'), obj.get('kind')) in ALLOWED, 'Unsupported kind or API version'
    meta = obj.get('metadata', {})
    assert meta.get('namespace') == team, 'Explicit own-team namespace required'
    assert meta.get('name'), 'metadata.name required'
    spec = obj.get('spec', {})
    if obj['kind'] == 'Service':
        assert spec.get('type', 'ClusterIP') == 'ClusterIP', 'Only internal Services allowed'
        assert not spec.get('externalIPs'), 'externalIPs not allowed'
    if obj['kind'] == 'PersistentVolumeClaim':
        assert not spec.get('volumeName'), 'Binding arbitrary volumes is not allowed'
    template = None
    if obj['kind'] in ('Deployment', 'StatefulSet', 'Job'):
        template = spec.get('template', {})
    elif obj['kind'] == 'CronJob':
        template = spec.get('jobTemplate', {}).get('spec', {}).get('template', {})
    if template is not None:
        pod = template.get('spec', {})
        assert pod.get('nodeSelector', {}).get('challenge-worker') == team, 'Own-team worker selector required'
        assert not pod.get('nodeName'), 'nodeName not allowed'
        assert pod.get('automountServiceAccountToken') is False, 'Disable service account token mount'
        assert not pod.get('serviceAccountName') or pod['serviceAccountName'] == 'default', 'Custom service account not allowed'
        assert not any(pod.get(k) for k in ('hostNetwork', 'hostPID', 'hostIPC')), 'Host namespaces not allowed'
        assert not pod.get('priorityClassName'), 'Priority override not allowed'
        assert pod.get('schedulerName', 'default-scheduler') == 'default-scheduler', 'Custom scheduler not allowed'
        for t in pod.get('tolerations', []):
            assert t.get('key') == 'dedicated' and t.get('operator', 'Equal') == 'Equal' and t.get('value') == team and t.get('effect') == 'NoSchedule', 'Only own-team toleration allowed'
        for v in pod.get('volumes', []):
            assert not any(k in v for k in ('hostPath', 'csi', 'nfs', 'projected')), 'Unsupported volume source'
        for c in pod.get('containers', []) + pod.get('initContainers', []):
            sc = c.get('securityContext', {})
            assert not sc.get('privileged'), 'Privileged containers not allowed'
            assert not sc.get('capabilities', {}).get('add'), 'Added Linux capabilities not allowed'
            assert sc.get('procMount', 'Default') == 'Default', 'Unmasked proc not allowed'
            assert not any(p.get('hostPort') for p in c.get('ports', [])), 'Host ports not allowed'
    if obj['kind'] == 'Deployment' and meta['name'] == 'db':
        assert spec.get('replicas', 1) == 1, 'Existing single-instance DB must keep one replica'
        assert spec.get('strategy', {}).get('type') == 'Recreate', 'Existing DB must retain Recreate strategy'
    return obj

def load(folder, team):
    objects = []
    for f in sorted(folder.rglob('*')):
        if f.suffix not in ('.yaml', '.yml'): continue
        assert not f.is_symlink(), 'Symlink manifests not allowed'
        for obj in yaml.safe_load_all(f.read_text()):
            if obj is not None: objects.append(validate(obj, team))
    keys = [(o['kind'], o['metadata']['name']) for o in objects]
    assert len(keys) == len(set(keys)), 'Duplicate resource'
    for name in ('fe', 'be', 'db'):
        assert ('Deployment', name) in keys, 'Missing baseline Deployment: ' + name
        assert ('Service', name) in keys, 'Missing baseline Service: ' + name
    return objects

def main():
    p = argparse.ArgumentParser()
    p.add_argument('team', choices=['team-a','team-b','team-c'])
    p.add_argument('--validate-only', action='store_true')
    p.add_argument('--dry-run', action='store_true')
    args = p.parse_args()
    objects = load(Path(__file__).parent / args.team, args.team)
    if args.validate_only:
        print(f'{args.team}: validated {len(objects)} resources'); return
    for obj in objects:
        if obj['kind'] == 'Deployment' and obj['metadata']['name'] in ('fe', 'be'):
            app = obj['metadata']['name']; image = os.environ.get(app.upper() + '_IMAGE')
            if not image:
                image = subprocess.check_output(['kubectl','-n',args.team,'get','deployment',app,'-o',f"jsonpath={{.spec.template.spec.containers[?(@.name=='{app}')].image}}"], text=True).strip()
            assert image, 'Deployment image missing'
            containers = obj['spec']['template']['spec']['containers']
            target = next((c for c in containers if c['name'] == app), None)
            assert target is not None, 'Original application container name must be retained'
            target['image'] = image
    # Validate the complete batch before changing any resource. No pruning/deletion.
    payload = json.dumps({'apiVersion':'v1','kind':'List','items':objects})
    command = ['kubectl','-n',args.team,'apply','-f','-']
    subprocess.run(command + ['--dry-run=server'], input=payload, text=True, check=True)
    if args.dry_run: return
    subprocess.run(command, input=payload, text=True, check=True)
    for obj in objects:
        if obj['kind'] in ('Deployment','StatefulSet'):
            subprocess.run(['kubectl','-n',args.team,'rollout','status',obj['kind'].lower()+'/'+obj['metadata']['name'],'--timeout=5m'], check=True)

if __name__ == '__main__':
    try: main()
    except (AssertionError, yaml.YAMLError) as e:
        print('Manifest validation failed: ' + str(e), file=sys.stderr); sys.exit(1)
