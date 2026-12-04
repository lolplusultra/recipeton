"""Exercise the built editor in Edge with synthetic, entirely local API fixtures.

Requires Playwright and a production frontend build. Never contacts the Pi.
Screenshots are private test artifacts in .local/recipe-editor-ui-checks.
"""
import functools
import json
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import threading
from urllib.parse import urlparse


ROOT = Path(__file__).resolve().parents[1]
PUBLIC = ROOT / 'recipeton-cookbook-service-fe/target/classes/public'


class QuietHandler(SimpleHTTPRequestHandler):
    def log_message(self, *_):
        pass


def main():
    # Optional browser dependencies must not break standard-library unit discovery.
    from playwright.sync_api import expect, sync_playwright
    assert (PUBLIC / 'index.html').is_file(), 'Build the frontend first'
    server = ThreadingHTTPServer(('127.0.0.1', 0), functools.partial(QuietHandler, directory=str(PUBLIC)))
    threading.Thread(target=server.serve_forever, daemon=True).start()
    base = f'http://127.0.0.1:{server.server_port}'
    output = ROOT / '.local/recipe-editor-ui-checks'
    output.mkdir(parents=True, exist_ok=True)
    original = dict(name='Testsuppe', recipeYield='2 Portionen', locale='de-DE', devices=['TM5'],
                    source='local-test', recipeSections=[dict(name='Suppe', ingredients=['30 g Öl'],
                    instructions=['Öl zugeben. [2 Min./100°C/Stufe 1] garen.'])])
    document = dict(version='original.1', edited=False, sourceChanged=False, name=original['name'],
                    recipeYield=original['recipeYield'], warnings=[], preview=original,
                    sections=[dict(name='Suppe', ingredients=[dict(amount='30', unit='g', name='Öl')],
                    steps=[dict(parts=[dict(text='Öl zugeben. '), dict(command=dict(seconds=120,
                    temperature='100', speed=1, reverse=False)), dict(text=' garen.')])])])
    state = dict(selectedIds=['r1'], activeIds=['r1'], favoriteIds=[], reviewedIds=[], lists=[],
                 libraryCount=1, dirty=False, securityEnabled=False, buildAvailable=True,
                 activeBookName='Test', job=dict(status='complete', running=False, recipeCount=1, message=''))
    item = dict(id='r1', name='Testsuppe', bookId='source', keywords=[], selected=True, onTm5=True,
                warning=False, missing=False, selectable=True, edited=False)
    requests, external, errors, writes = [], [], [], []

    def api(route):
        nonlocal document
        req = route.request
        path = urlparse(req.url).path
        requests.append((req.method, path))
        if req.method != 'GET':
            writes.append((req.method, path, req.post_data_json))
        if path == '/api/selection':
            result = state
        elif path == '/api/library':
            result = dict(items=[item], total=1, page=0)
        elif path == '/api/cookbook/source/recipe/r1':
            result = original
        elif path.endswith('/editor/preview'):
            result = dict(document, **req.post_data_json)
            result['preview'] = dict(original, name=result['name'], recipeYield=result['recipeYield'])
        elif path.endswith('/editor/reset'):
            document = dict(document, name=original['name'], edited=False, version='reset.3', preview=original)
            result = document
        elif path.endswith('/editor'):
            if req.method == 'PUT':
                document = dict(document, **req.post_data_json)
                document.update(edited=True, version='saved.2', preview=dict(original, name=document['name']))
                item.update(name=document['name'], edited=True)
                state['dirty'] = True
            result = document
        elif path == '/api/user/me':
            result = dict(name='guest')
        elif '/image' in path:
            route.fulfill(status=200, content_type='image/svg+xml', body='<svg xmlns="http://www.w3.org/2000/svg" width="640" height="320"><rect width="640" height="320" fill="#d5e9d8"/></svg>')
            return
        else:
            route.fulfill(status=404, content_type='application/json', body='{}')
            return
        route.fulfill(status=200, content_type='application/json', body=json.dumps(result))

    try:
        with sync_playwright() as pw:
            browser = pw.chromium.launch(channel='msedge', headless=True)
            context = browser.new_context(viewport=dict(width=1440, height=1050), locale='de-DE', service_workers='block')
            context.route('**/*', lambda route: route.continue_() if route.request.url.startswith(base + '/') else (external.append(route.request.url), route.abort())[-1])
            context.route('**/api/**', api)
            page = context.new_page()
            page.set_default_timeout(15000)
            page.on('pageerror', lambda error: errors.append(str(error)))
            page.goto(base)
            page.get_by_role('button', name='Testsuppe ansehen', exact=True).click()
            pen = page.get_by_role('button', name='Rezept bearbeiten', exact=True)
            close = page.get_by_role('button', name='Rezept schließen', exact=True)
            for width, height, screenshot in [(1440, 1050, 'preview-desktop.png'), (390, 844, 'preview-mobile.png')]:
                page.set_viewport_size(dict(width=width, height=height))
                expect(pen).to_be_visible()
                expect(pen.locator('svg')).to_have_count(1)
                expect(pen).to_have_attribute('title', 'Rezept bearbeiten')
                assert pen.evaluate('(e) => e.nextElementSibling.getAttribute("aria-label")') == 'Rezept schließen'
                edit_box, close_box = pen.bounding_box(), close.bounding_box()
                assert edit_box['x'] + edit_box['width'] <= close_box['x']
                assert abs(edit_box['y'] - close_box['y']) < 2, 'Header icons must stay side by side'
                page.screenshot(path=str(output / screenshot))
            page.set_viewport_size(dict(width=1440, height=1050))
            pen.click()
            expect(pen).to_have_count(0)
            editor = page.locator('app-recipe-editor')
            expect(editor.get_by_label('Titel', exact=True)).to_have_value('Testsuppe')
            editor.get_by_label('Titel', exact=True).fill('Meine Testsuppe')
            editor.get_by_label('Menge', exact=True).fill('45')
            editor.get_by_label('Minuten', exact=True).fill('3')
            editor.get_by_label('Sekunden', exact=True).fill('15')
            editor.get_by_label('Temperatur', exact=True).select_option('90')
            editor.get_by_label('Stufe', exact=True).select_option(label='2')
            editor.get_by_label('Linkslauf', exact=True).check()
            save = editor.get_by_role('button', name='Persönliche Fassung speichern', exact=True)
            expect(save).to_be_disabled()
            editor.get_by_role('button', name='Änderungen prüfen', exact=True).click()
            expect(save).to_be_enabled()
            editor.get_by_label('Menge', exact=True).fill('50')
            expect(save).to_be_disabled()
            page.once('dialog', lambda dialog: dialog.dismiss())
            page.keyboard.press('Escape')
            expect(editor).to_be_visible()
            editor.get_by_role('button', name='Änderungen prüfen', exact=True).click()
            expect(save).to_be_enabled()
            page.screenshot(path=str(output / 'desktop.png'))
            page.set_viewport_size(dict(width=390, height=844))
            expect(editor.get_by_label('Titel', exact=True)).to_be_visible()
            assert page.evaluate('document.documentElement.scrollWidth <= innerWidth'), 'Page overflows on mobile'
            assert editor.evaluate('(e) => e.scrollWidth <= e.clientWidth'), 'Editor overflows on mobile'
            page.screenshot(path=str(output / 'mobile.png'))
            save.click()
            expect(editor).to_have_count(0)
            expect(page.get_by_role('heading', name='Meine Testsuppe', exact=True)).to_be_visible()
            saved = [body for method, path, body in writes if method == 'PUT' and path.endswith('/editor')]
            assert len(saved) == 1
            assert saved[0]['sections'][0]['ingredients'][0]['amount'] == '50'
            assert saved[0]['sections'][0]['steps'][0]['parts'][1]['command'] == dict(seconds=195, temperature='90', speed=2, reverse=True)
            page.get_by_role('button', name='Rezept bearbeiten', exact=True).click()
            expect(editor.get_by_label('Titel', exact=True)).to_have_value('Meine Testsuppe')
            editor.get_by_role('button', name='Original wiederherstellen …', exact=True).click()
            editor.get_by_role('button', name='Ja, Original wiederherstellen', exact=True).click()
            expect(editor).to_have_count(0)
            assert not [path for method, path in requests if path.endswith('/selection/update')], 'Must never publish'
            assert not errors, errors
            assert not external, external
            browser.close()
        print('OK: desktop/mobile, quantity/time/temperature/speed/reverse controls, preview gate, unsaved confirmation, save and reset. No Pi or publication.')
    finally:
        server.shutdown()
        server.server_close()


if __name__ == '__main__':
    main()
