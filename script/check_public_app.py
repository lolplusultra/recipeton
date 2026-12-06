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
    parser.add_argument('--browser-executable', type=Path, help='Optional installed Brave/Chromium executable')
    parser.add_argument('--pwa', action='store_true', help='Also check a real service worker and installability (requires Playwright)')
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[1]
    jar = root / 'recipeton-cookbook-service/target/recipeton-cookbook-service-0.4.0-SNAPSHOT-exec.jar'
    assert jar.is_file(), 'Build the public app first'
    with tempfile.TemporaryDirectory(prefix='recipeton-public-check-') as temporary:
        data = Path(temporary) / 'tmdata'
        source = data / 'Local_Test/recipe'
        source.mkdir(parents=True)
        original = (root / 'examples/de/warmwasser.yaml').read_bytes()
        recipe = json.loads(original)
        (source / 'synthetic.yaml').write_bytes(original)
        (source / 'synthetic.jpg').write_bytes((root / 'examples/de/warmwasser.jpg').read_bytes())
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
                assert request('/api/selection/week/synthetic', 'PUT', dict(selected=True), csrf=False)[0] == 403
                weekly = request('/api/selection/week/synthetic', 'PUT', dict(selected=True))
                assert weekly[0] == 200 and weekly[1]['weekIds'] == ['synthetic']
                assert weekly[1]['selectedIds'] == ['synthetic'] and weekly[1]['publishIds'] == ['synthetic']
                assert request('/api/library?view=week')[1]['items'][0]['weekly']
                assert request('/api/selection/recipes/synthetic', 'PUT', dict(selected=False))[1]['publishIds'] == ['synthetic']
                assert request('/api/selection/week/synthetic', 'PUT', dict(selected=False))[1]['publishIds'] == []
                assert request('/api/selection/recipes/synthetic', 'PUT', dict(selected=True))[0] == 200
                assert request('/actuator/env')[0] in (401, 403, 404)
                check_pwa_assets(client, base)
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
                    browser_check(base, password, args.browser_channel, args.browser_executable)
                if args.pwa:
                    pwa_browser_check(base, args.browser_channel, args.browser_executable)
                print('OK: real public JAR, login/session, CSRF, personal draft, immutable original; no keys, downloads or USB publication.')
            finally:
                process.terminate()
                try: process.wait(timeout=15)
                except subprocess.TimeoutExpired:
                    process.kill(); process.wait()


def browser_check(base, password, channel, executable=None):
    from playwright.sync_api import sync_playwright, expect
    with sync_playwright() as pw:
        launch = dict(executable_path=str(executable)) if executable else dict(channel=channel)
        browser = pw.chromium.launch(**launch, headless=True)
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
        expect(editor).to_have_count(0)
        dialog = page.locator('.preview-dialog')
        expect(dialog.get_by_role('heading', name='Browser Wassertest', exact=True)).to_be_visible()
        expect(dialog.get_by_role('button', name='Aus Aktuelles entfernen', exact=True)).to_have_text('Entfernen')
        dialog.get_by_role('button', name='Aus Aktuelles entfernen', exact=True).click()
        expect(dialog.get_by_role('button', name='Zu Aktuelles hinzufügen', exact=True)).to_have_text('Hinzufügen')
        expect(dialog.locator('.preview-selection-button app-local-icon svg')).to_be_visible()
        dialog.get_by_role('button', name='Zu Aktuelles hinzufügen', exact=True).click()
        expect(dialog.get_by_role('button', name='Aus Aktuelles entfernen', exact=True)).to_be_visible()
        expect(dialog.get_by_role('button', name='Bald kochen', exact=True)).to_have_text('+')
        expect(dialog.locator('.week-button app-local-icon svg')).to_be_visible()
        dialog.get_by_role('button', name='Bald kochen', exact=True).click()
        expect(dialog.get_by_role('button', name='Aus Woche entfernen', exact=True)).to_be_visible()
        expect(dialog.get_by_role('button', name='Aus Woche entfernen', exact=True)).to_have_attribute('aria-pressed', 'true')
        expect(dialog.locator('.week-button .calendar-action-sign')).to_have_text('−')
        dialog.get_by_role('button', name='Aus Woche entfernen', exact=True).click()
        expect(dialog.get_by_role('button', name='Bald kochen', exact=True)).to_be_visible()
        expect(dialog.locator('.week-button .calendar-action-sign')).to_have_text('+')
        page.get_by_role('button', name='Rezept schließen', exact=True).click()
        expect(page.locator('.preview-dialog')).to_have_count(0)
        calendar = page.get_by_role('button', name='Bald kochen: Browser Wassertest', exact=True)
        expect(calendar).to_have_class('calendar-button')
        expect(calendar).to_have_text('+')
        assert calendar.evaluate("el => getComputedStyle(el).borderRadius") == '50%'
        page.get_by_role('button', name='Bald kochen: Browser Wassertest', exact=True).click()
        page.get_by_role('button', name='Meine Woche 1', exact=True).click()
        expect(page.get_by_role('heading', name='Meine Woche', exact=True)).to_be_visible()
        screenshots = Path(__file__).resolve().parents[1] / '.local/week-ui-checks'
        screenshots.mkdir(parents=True, exist_ok=True)
        for width, height, name in [(1280, 900, 'desktop.png'), (390, 844, 'mobile.png')]:
            page.set_viewport_size(dict(width=width, height=height))
            assert page.evaluate('document.documentElement.scrollWidth <= innerWidth'), 'Weekly view overflows'
            card = page.locator('.recipe-card').first
            week_button = card.locator('.calendar-button')
            favorite_button = card.locator('.favorite-button')
            expect(week_button).to_have_attribute('aria-pressed', 'true')
            expect(week_button.locator('.calendar-action-sign')).to_have_text('−')
            assert week_button.evaluate("el => getComputedStyle(el).borderRadius") == '50%'
            week_box, favorite_box = week_button.bounding_box(), favorite_button.bounding_box()
            assert week_box['width'] == favorite_box['width'] and week_box['height'] == favorite_box['height']
            assert week_box['y'] == favorite_box['y']
            assert week_box['x'] + week_box['width'] < favorite_box['x'], 'Calendar overlaps favorite'
            assert card.locator('.card-actions .week-button').count() == 0
            page.screenshot(path=str(screenshots / name), full_page=True)
            card.locator('.image-button').click()
            modal_week = page.locator('.preview-dialog .week-button')
            expect(modal_week).to_be_visible()
            expect(modal_week.locator('.calendar-action-sign')).to_have_text('−')
            assert modal_week.bounding_box()['width'] == 44, 'Calendar footer button must stay compact on mobile'
            assert page.evaluate('document.documentElement.scrollWidth <= innerWidth'), 'Recipe dialog overflows'
            page.screenshot(path=str(screenshots / ('recipe-' + name)), full_page=True)
            page.get_by_role('button', name='Rezept schließen', exact=True).click()
        page.get_by_role('button', name='Aus Meine Woche entfernen: Browser Wassertest', exact=True).click()
        expect(page.get_by_role('heading', name='Was möchtest du bald kochen?', exact=True)).to_be_visible()
        browser.close()


def check_pwa_assets(client, base):
    """The shipped JAR must serve real assets, not an HTML router fallback."""
    with client.open(base + '/manifest.webmanifest', timeout=5) as response:
        assert response.headers.get_content_type() in ('application/manifest+json', 'application/json'), response.headers.get('Content-Type')
        manifest = json.load(response)
    assert manifest['id'] == '/' and manifest['start_url'] == '/recipeton'
    assert manifest['display'] == 'standalone'
    for icon in manifest['icons']:
        with client.open(base + '/' + icon['src'], timeout=5) as response:
            assert response.headers.get_content_type() == 'image/png'
            assert response.read(8) == b'\x89PNG\r\n\x1a\n'
    with client.open(base + '/ngsw.json', timeout=5) as response:
        worker = json.load(response)
    assert not worker['dataGroups']
    assert all(not path.startswith(('/api/', '/user', '/actuator')) for path in worker['hashTable'])
    with client.open(base + '/ngsw-worker.js', timeout=5) as response:
        assert 'javascript' in response.headers.get_content_type()


def pwa_browser_check(base, channel, executable=None):
    """Isolated real Chromium profile: no user's cookies/profile or actual installation."""
    from playwright.sync_api import sync_playwright, expect
    launch = dict(executable_path=str(executable)) if executable else dict(channel=channel)
    with tempfile.TemporaryDirectory(prefix='recipeton-pwa-browser-') as profile, sync_playwright() as pw:
        context = pw.chromium.launch_persistent_context(profile, **launch, headless=True,
            args=['--no-proxy-server', '--host-resolver-rules=MAP recipeton.test 127.0.0.1'],
            service_workers='allow', viewport=dict(width=1024, height=768))
        try:
            page = context.pages[0]
            page.goto(base + '/recipeton')
            expect(page.locator('app-library')).to_be_visible()
            assert page.evaluate('window.isSecureContext')
            page.wait_for_function('navigator.serviceWorker.controller !== null', timeout=45000)
            cdp = context.new_cdp_session(page)
            manifest = cdp.send('Page.getAppManifest')
            assert not manifest.get('errors'), manifest.get('errors')
            installability = cdp.send('Page.getInstallabilityErrors')['installabilityErrors']
            assert not installability, installability
            worker_state = page.evaluate("async () => (await fetch('/ngsw/state')).text()")
            assert 'Driver state: NORMAL' in worker_state, worker_state
            required_assets = page.evaluate("async () => (await (await fetch('/ngsw.json')).json()).assetGroups.find(g => g.name === 'app').urls")
            cache_check = '''async (required) => {
                const cached = new Set();
                for (const name of await caches.keys()) {
                    for (const request of await (await caches.open(name)).keys()) cached.add(new URL(request.url).pathname);
                }
                return required.every(path => cached.has(path));
            }'''
            for attempt in range(120):
                if page.evaluate(cache_check, required_assets):
                    break
                time.sleep(.25)
            else:
                raise AssertionError('Static app prefetch did not complete')
            requests = []
            page.on('request', lambda request: requests.append(request.method))
            # Test offline shell only: never cache or replay state-changing requests.
            context.set_offline(True)
            page.reload(wait_until='domcontentloaded')
            expect(page.locator('app-library')).to_be_visible()
            # A disconnected server need not make navigator.onLine false (e.g.
            # Wi-Fi remains connected). The API failure must still be visible.
            expect(page.locator('[role="alert"]')).to_be_visible()
            if not page.evaluate('navigator.onLine'):
                expect(page.get_by_text('Offline: Verbindung zum Pi erforderlich.', exact=False)).to_be_visible()
            cache_urls = page.evaluate('''async () => {
                const result = [];
                for (const name of await caches.keys()) {
                    for (const request of await (await caches.open(name)).keys()) result.push(request.url);
                }
                return result;
            }''')
            from urllib.parse import urlparse
            assert all(not urlparse(url).path.startswith(('/api/', '/user', '/actuator')) for url in cache_urls)
            context.set_offline(False)
            page.reload()
            expect(page.locator('app-library')).to_be_visible()
            assert not {'POST', 'PUT', 'DELETE', 'PATCH'} & set(requests)
            insecure = page.context.new_page()
            insecure.goto(base.replace('127.0.0.1', 'recipeton.test') + '/recipeton')
            expect(insecure.locator('app-library')).to_be_visible()
            assert not insecure.evaluate('window.isSecureContext')
            insecure.locator('app-pwa-install summary').click()
            expect(insecure.get_by_text('Diese HTTP-Adresse ist nicht für die PWA-Installation geeignet.', exact=False)).to_be_visible()
            assert insecure.get_by_role('button', name='App installieren', exact=True).count() == 0
            print('OK: real PWA manifest, worker control, Chromium installability, offline shell, no private API cache/write replay; LAN HTTP correctly rejected.')
        finally:
            context.close()


if __name__ == '__main__':
    main()
