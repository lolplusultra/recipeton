import { NgZone } from '@angular/core';
import { Subject } from 'rxjs';
import { PwaService } from './pwa.service';

describe('PwaService', () => {
  let service: PwaService;
  let browser: any;
  let events: Map<string, EventListener>;
  let versions: Subject<any>;
  let unrecoverable: Subject<any>;

  function create(secure = true, standalone = false) {
    events = new Map();
    versions = new Subject();
    unrecoverable = new Subject();
    browser = {
      isSecureContext: secure,
      navigator: { onLine: true },
      matchMedia: () => ({ matches: standalone }),
      addEventListener: (name, listener) => events.set(name, listener),
      removeEventListener: name => events.delete(name),
      location: { reload: jasmine.createSpy('reload') },
    };
    service = new PwaService(new NgZone({ enableLongStackTrace: false }), browser,
      { isEnabled: true, versionUpdates: versions, unrecoverable } as any);
  }

  function offer(outcome = 'accepted') {
    const event: any = new Event('beforeinstallprompt', { cancelable: true });
    event.prompt = jasmine.createSpy('prompt').and.returnValue(Promise.resolve());
    event.userChoice = Promise.resolve({ outcome });
    events.get('beforeinstallprompt')(event);
    return event;
  }

  afterEach(() => service?.ngOnDestroy());

  it('does not offer installation on an insecure LAN origin', async () => {
    create(false);
    const event = offer();
    expect(service.secure).toBeFalse();
    expect(service.canInstall).toBeFalse();
    expect(event.defaultPrevented).toBeFalse();
    await service.install();
    expect(event.prompt).not.toHaveBeenCalled();
  });

  it('waits for a user click and consumes each native prompt only once', async () => {
    create();
    const event = offer();
    expect(service.canInstall).toBeTrue();
    expect(event.defaultPrevented).toBeTrue();
    expect(event.prompt).not.toHaveBeenCalled();
    await service.install();
    await service.install();
    expect(event.prompt).toHaveBeenCalledTimes(1);
    expect(service.canInstall).toBeFalse();
    expect(service.installed).toBeFalse();
    events.get('appinstalled')(new Event('appinstalled'));
    expect(service.installed).toBeTrue();
  });

  it('does not claim installation after dismissal and accepts a fresh offer later', async () => {
    create();
    offer('dismissed');
    await service.install();
    expect(service.installed).toBeFalse();
    expect(service.canInstall).toBeFalse();
    offer();
    expect(service.canInstall).toBeTrue();
  });

  it('hides installation in an already installed window', () => {
    create(true, true);
    const event = offer();
    expect(service.installed).toBeTrue();
    expect(service.canInstall).toBeFalse();
    expect(event.prompt).not.toHaveBeenCalled();
  });

  it('handles prompt failures without retry loops', async () => {
    create();
    const event = offer();
    event.prompt.and.returnValue(Promise.reject(new Error('not available')));
    await service.install();
    expect(service.busy).toBeFalse();
    expect(service.error).toContain('Brave-Menü');
    expect(service.canInstall).toBeFalse();
  });

  it('tracks connectivity without persisting or replaying writes', () => {
    create();
    browser.navigator.onLine = false;
    events.get('offline')(new Event('offline'));
    expect(service.online).toBeFalse();
    browser.navigator.onLine = true;
    events.get('online')(new Event('online'));
    expect(service.online).toBeTrue();
  });

  it('announces ready or unrecoverable versions without reloading', () => {
    create();
    versions.next({ type: 'VERSION_DETECTED' });
    expect(service.updateAvailable).toBeFalse();
    versions.next({ type: 'VERSION_READY' });
    expect(service.updateAvailable).toBeTrue();
    service.updateAvailable = false;
    unrecoverable.next({ reason: 'cache lost' });
    expect(service.updateAvailable).toBeTrue();
    expect(browser.location.reload).not.toHaveBeenCalled();
  });

  it('cleans up listeners and subscriptions', () => {
    create();
    service.ngOnDestroy();
    expect(events.size).toBe(0);
    expect(versions.observers.length).toBe(0);
    expect(unrecoverable.observers.length).toBe(0);
  });
});
