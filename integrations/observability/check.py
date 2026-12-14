"""Run against an isolated local Linux x64 H2 release and cached Docker images."""
import hashlib
import os
from pathlib import Path
import secrets
import subprocess
import sys
import tempfile
import time
import zipfile

import requests


def wait(check):
    for _ in range(90):
        try:
            if check():
                return
        except (requests.RequestException, KeyError, IndexError):
            pass
        time.sleep(1)
    raise TimeoutError(check.__name__)


def verify(package, root):
    with package.open('rb') as src:
        digest = hashlib.file_digest(src, 'sha256').hexdigest()
    if digest != Path(str(package) + '.sha256').read_text().split()[0]:
        raise ValueError('checksum mismatch')
    with zipfile.ZipFile(package) as archive:
        archive.extractall(root)
    token = root / 'scrape'
    env = dict(os.environ, RELEASE_HOME=str(root / package.stem), TOKEN_FILE=str(token))
    for key in ('DB_PASS', 'GRAFANA_PASS', 'API_TOKEN', 'METRICS_TOKEN'):
        env[key] = secrets.token_hex(24)
    token.write_text(env['METRICS_TOKEN'])
    token.chmod(0o644)
    project = 'jdi48' + secrets.token_hex(6)

    def compose(*args):
        return subprocess.check_output(['docker', 'compose', '-p', project, *args],
                                       cwd=Path(__file__).parent, env=env, text=True).strip()

    def url(service, port):
        return 'http://' + compose('port', service, str(port))

    session = requests.Session()
    session.trust_env = False

    def get(endpoint, **opts):
        return session.get(endpoint, timeout=3, **opts)

    try:
        compose('up', '-d', '--pull', 'never')
        app = url('app', 8080)
        metrics = url('metrics', 9090)
        traces = url('traces', 16686)
        grafana = url('dashboard', 3000)
        auth = ('admin', env['GRAFANA_PASS'])
        api = {'Authorization': 'Bearer ' + env['API_TOKEN']}
        wait(lambda: get(app + '/health', headers=api).ok)
        trace, parent = secrets.token_hex(16), secrets.token_hex(8)
        result = get(app + '/health', headers=dict(api, traceparent=f'00-{trace}-{parent}-01'))
        assert result.headers['X-Trace-Id'] == trace
        assert get(app + '/metrics', headers=api).status_code == 401
        assert get(app + '/metrics', headers={'Authorization': 'Bearer ' + env['METRICS_TOKEN']}).ok

        def sampled():
            spans = get(traces + '/api/traces/' + trace).json()['data'][0]['spans']
            return any(s['operationName'] == 'jdocindex.health' and
                       any(r['spanID'] == parent for r in s['references']) for s in spans)

        def counted(base, auth=None):
            q = 'jdocindex_http_requests_total{operation="health",status="2xx"}'
            rows = get(base + '/api/v1/query', params={'query': q}, auth=auth).json()['data']['result']
            return float(rows[0]['value'][1]) >= 2

        wait(sampled)
        wait(lambda: counted(metrics))
        wait(lambda: len(get(grafana + '/api/dashboards/uid/jdocindex',
                             auth=auth).json()['dashboard']['panels']) == 3)
        wait(lambda: counted(grafana + '/api/datasources/proxy/uid/jdi', auth))
        print('PASS token isolation, Jaeger parent, Prometheus, Grafana dashboard and data source')
    finally:
        session.close()
        compose('down', '--volumes')


if __name__ == '__main__':
    if not __debug__:
        raise RuntimeError('Assertions required')
    with tempfile.TemporaryDirectory(dir='.build') as tmp:
        verify(Path(sys.argv[1]), Path(tmp).resolve())
