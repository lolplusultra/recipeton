/* SPDX-License-Identifier: GPL-3.0-or-later */
import { Inject, Injectable, InjectionToken, NgZone, OnDestroy } from '@angular/core';
import { SwUpdate } from '@angular/service-worker';
import { Subscription } from 'rxjs';

export const PWA_WINDOW = new InjectionToken<Window>('PWA browser window', {
  providedIn: 'root', factory: () => window,
});

interface InstallPromptEvent extends Event {
  prompt(): Promise<void>;
  userChoice: Promise<{ outcome: 'accepted' | 'dismissed' }>;
}

@Injectable({ providedIn: 'root' })
export class PwaService implements OnDestroy {
  readonly secure: boolean;
  online: boolean;
  busy = false;
  updateAvailable = false;
  error = '';
  private promptEvent?: InstallPromptEvent;
  private appInstalled = false;
  private subscriptions = new Subscription();
  private readonly onPrompt = (event: Event) => this.zone.run(() => {
    if (!this.secure || this.installed) return;
    event.preventDefault();
    this.promptEvent = event as InstallPromptEvent;
    this.error = '';
  });
  private readonly onInstalled = () => this.zone.run(() => {
    this.appInstalled = true;
    this.promptEvent = undefined;
  });
  private readonly onConnection = () => this.zone.run(() => {
    this.online = this.browser.navigator.onLine;
  });

  constructor(private zone: NgZone, @Inject(PWA_WINDOW) private browser: Window, updates: SwUpdate) {
    this.secure = browser.isSecureContext === true;
    this.online = browser.navigator.onLine;
    browser.addEventListener('beforeinstallprompt', this.onPrompt);
    browser.addEventListener('appinstalled', this.onInstalled);
    browser.addEventListener('online', this.onConnection);
    browser.addEventListener('offline', this.onConnection);
    if (updates.isEnabled) {
      this.subscriptions.add(updates.versionUpdates.subscribe(event => {
        if (event.type === 'VERSION_READY') this.updateAvailable = true;
      }));
      this.subscriptions.add(updates.unrecoverable.subscribe(() => {
        this.updateAvailable = true;
      }));
    }
  }

  get installed(): boolean {
    return this.appInstalled || !!(this.browser.navigator as Navigator & { standalone?: boolean }).standalone ||
      ['standalone', 'fullscreen', 'minimal-ui'].some(mode => this.browser.matchMedia(`(display-mode: ${mode})`).matches);
  }

  get canInstall(): boolean { return this.secure && !this.installed && !!this.promptEvent && !this.busy; }

  async install(): Promise<void> {
    if (!this.canInstall) return;
    const event = this.promptEvent;
    this.promptEvent = undefined; // A native install prompt can only be used once.
    this.busy = true;
    this.error = '';
    try {
      await event.prompt(); // Called directly from the user's click, not a timer.
      await event.userChoice;
      // Only appinstalled/display-mode confirms installation; accepting a prompt alone does not.
    } catch {
      this.error = 'Installation konnte nicht gestartet werden. Bitte das Brave-Menü verwenden.';
    } finally {
      this.busy = false;
    }
  }

  ngOnDestroy(): void {
    this.browser.removeEventListener('beforeinstallprompt', this.onPrompt);
    this.browser.removeEventListener('appinstalled', this.onInstalled);
    this.browser.removeEventListener('online', this.onConnection);
    this.browser.removeEventListener('offline', this.onConnection);
    this.subscriptions.unsubscribe();
  }
}
