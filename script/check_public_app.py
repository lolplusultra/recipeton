"""Start the built public web JAR on loopback with synthetic temporary data.

Tests authentication, CSRF, personal drafts and untouched sources. Never calls
publication, contacts the Pi, uses a media key or downloads recipes. Optional
--browser requires Playwright and Edge (or --browser-channel chromium).
"""
import argparse
import base64
from http.cookiejar import CookieJar
import json
import os
from pathlib import Path
import secrets
import socket
import subprocess
import tempfile
import time
from urllib.error import HTTPError, URLError
from urllib.request import build_opener, HTTPCookieProcessor, Request


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--java', default='java')
    parser.add_argument('--browser', action='store_true')
    parser.add_argument('--browser-channel', default='msedge')
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[1]
    jar = root / 'recipeton-cookbook-service/target/recipeton-cookbook-service-0.4.0-SNAPSHOT-exec.jar'
    assert jar.is_file(), 'Build the public app first'
    with tempfile.TemporaryDirectory(prefix='recipeton-public-check-') as temporary:
        data = Path(temporary) / 'tmdata'
        source = data / 'Local_Test/recipe'
        source.mkdir(parents=True)
        recipe = dict(name='Synthetischer Wassertest', locale='de-DE', devices=['TM5'], source='local',
            recipeYield='2 Portionen', recipeSections=[dict(name='Test', ingredients=['100 g Wasser'],
            instructions=['Wasser zugeben. [10 Sek./Stufe 1] rühren.'])])
        original = json.dumps(recipe, ensure_ascii=False).encode()
        (source / 'synthetic.yaml').write_bytes(original)
        (source / 'synthetic.jpg').write_bytes(bytes([255, 216, 255, 0]))
        (source.parent / 'Local_Test.json').write_text(json.dumps([dict(uid='synthetic', title=recipe['name'], keywords=[])]))
        with socket.socket() as sock:
            sock.bind(('127.0.0.1', 0))
            port = sock.getsockname()[1]
        base = f'http://127.0.0.1:{port}'
        password = secrets.token_urlsafe(24)
        environment = dict(os.environ, RECIPETON_PASSWORD=password)
        cookies = CookieJar()
        client = build_opener(HTTPCookieProcessor(cookies))

        def request(path, method='GET', body=None, auth=False, csrf=True):
            headers = {'Content-Type': 'application/json'}
            if auth: headers['Authorization'] = 'Basic ' + base64.b64encode(('admin:' + password).encode()).decode()
            if method != 'GET' and csrf:
                headers['X-XSRF-TOKEN'] = next(c.value for c in cookies if c.name == 'XSRF-TOKEN')
            req = Request(base + path, method=method, headers=headers,
                          data=None if body is None else json.dumps(body).encode())
            try:
                with client.open(req, timeout=5) as response:
                    return response.status, json.load(response)
            except HTTPError as error:
                return error.code, {}

        with (Path(temporary) / 'server.log').open('w', encoding='utf-8') as log:
            process = subprocess.Popen([args.java, '-Xmx160m', '-jar', str(jar), f'--server.port={port}',
                '--server.address=127.0.0.1', f'--recipeton.dataRootPath={data}',
                '--recipeton.selectionBuilderScript=/nonexistent-public-test-builder'],
                env=environment, stdout=log, stderr=subprocess.STDOUT)
            try:
                for _ in range(120):
                    if process.poll() is not None: raise RuntimeError('Test server exited; inspect configuration/build')
                    try:
                        if request('/api/selection')[0] == 200: break
                    except (URLError, TimeoutError, OSError): pass
                    time.sleep(.5)
                else: raise RuntimeError('Test server did not start')
                assert request('/api/selection/recipes/synthetic', 'PUT', dict(selected=True))[0] == 401
                assert request('/api/user/me', auth=True)[1]['name'] == 'admin'
                assert request('/api/selection/recipes/synthetic', 'PUT', dict(selected=True), csrf=False)[0] == 403
                # Deliberately omit Authorization: the browser login's session must work.
                assert request('/api/selection/recipes/synthetic', 'PUT', dict(selected=True))[0] == 200
                assert request('/actuator/env')[0] in (401, 403, 404)
                path = '/api/selection/recipes/synthetic/editor'
                doc = request(path)[1]
                doc['name'] = 'Persönlicher Wassertest'
                assert request(path + '/preview', 'POST', doc)[0] == 200
                saved = request(path, 'PUT', doc)
                assert saved[0] == 200 and saved[1]['edited']
                assert (source / 'synthetic.yaml').read_bytes() == original
                assert not list(data.rglob('*.iso'))
                assert not (data / '.published-image').exists()
                if args.browser:
                    browser_check(base, password, args.browser_channel)
                print('OK: real public JAR, login/session, CSRF, personal draft, immutable original; no keys, downloads or USB publication.')
            finally:
                process.terminate()
                try: process.wait(timeout=15)
                except subprocess.TimeoutExpired:
                    process.kill(); process.wait()


def browser_check(base, password, channel):
    from playwright.sync_api import sync_playwright, expect
    with sync_playwright() as pw:
        browser = pw.chromium.launch(channel=channel, headless=True)
        page = browser.new_page(service_workers='block')
        page.goto(base)
        page.locator('[data-sem="login"]').click()
        page.locator('[data-sem="username"]').fill('admin')
        page.locator('[data-sem="password"]').fill(password)
        page.locator('[data-sem="loginAccept_do"]').click()
        expect(page.locator('[data-sem="logout"]')).to_be_visible()
        page.get_by_role('button', name='Persönlicher Wassertest ansehen', exact=True).click()
        page.get_by_role('button', name='Rezept bearbeiten', exact=True).click()
        editor = page.locator('app-recipe-editor')
        editor.get_by_label('Titel', exact=True).fill('Browser Wassertest')
        editor.get_by_role('button', name='Änderungen prüfen', exact=True).click()
        editor.get_by_role('button', name='Persönliche Fassung speichern', exact=True).click()
        expect(page.get_by_role('heading', name='Browser Wassertest', exact=True)).to_be_visible()
        page.get_by_role('button', name='Rezept schließen', exact=True).click()
        browser.close()


if __name__ == '__main__':
    main()
