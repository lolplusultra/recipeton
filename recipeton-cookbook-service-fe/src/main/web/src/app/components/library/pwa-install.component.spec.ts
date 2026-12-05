import { CommonModule } from '@angular/common';
import { TestBed } from '@angular/core/testing';
import { PwaService } from '../../services/pwa.service';
import { PwaInstallComponent } from './pwa-install.component';

describe('PWA installation controls', () => {
  let pwa: any;
  beforeEach(async () => {
    pwa = { installed: false, secure: false, canInstall: false, online: true,
      busy: false, error: '', updateAvailable: false, install: jasmine.createSpy('install') };
    await TestBed.configureTestingModule({ imports: [CommonModule], declarations: [PwaInstallComponent],
      providers: [{ provide: PwaService, useValue: pwa }] }).compileComponents();
  });

  it('explains HTTPS rather than offering an impossible LAN HTTP installation', () => {
    const fixture = TestBed.createComponent(PwaInstallComponent);
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('vertrauenswürdigen Zertifikat');
    expect(fixture.nativeElement.querySelector('button')).toBeNull();
    expect(pwa.install).not.toHaveBeenCalled();
  });

  it('offers the native install action only when available', () => {
    pwa.secure = pwa.canInstall = true;
    const fixture = TestBed.createComponent(PwaInstallComponent);
    fixture.detectChanges();
    const button: HTMLButtonElement = fixture.nativeElement.querySelector('button');
    expect(button.textContent).toContain('App installieren');
    button.click();
    expect(pwa.install).toHaveBeenCalledTimes(1);
  });

  it('hides installation in standalone mode but retains connectivity warnings', () => {
    pwa.installed = true;
    pwa.online = false;
    const fixture = TestBed.createComponent(PwaInstallComponent);
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.installation')).toBeNull();
    expect(fixture.nativeElement.textContent).toContain('Verbindung zum Pi erforderlich');
  });
});
