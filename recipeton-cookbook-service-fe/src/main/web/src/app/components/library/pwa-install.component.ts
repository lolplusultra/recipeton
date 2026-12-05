/* SPDX-License-Identifier: GPL-3.0-or-later */
import { Component } from '@angular/core';
import { PwaService } from '../../services/pwa.service';

@Component({
  selector: 'app-pwa-install',
  template: `
    <div class="installation" *ngIf="!pwa.installed">
      <button *ngIf="pwa.canInstall" type="button" class="install" (click)="pwa.install()">App installieren</button>
      <details *ngIf="!pwa.canInstall && !pwa.busy">
        <summary>App-Installation</summary>
        <div class="help">
          <strong>Recipeton als App</strong>
          <p *ngIf="!pwa.secure">Diese HTTP-Adresse ist nicht für die PWA-Installation geeignet.
            Öffne Recipeton über HTTPS mit einem auf deinem Gerät vertrauenswürdigen Zertifikat.
            Eine Zertifikatswarnung zu übergehen genügt nicht.</p>
          <p *ngIf="pwa.secure">In Brave auf Android: Menü → „Zum Startbildschirm hinzufügen“ bzw. „App installieren“.
            Am Desktop: Installationssymbol in der Adressleiste oder Menü → Speichern und teilen → App installieren.
            Die genaue Bezeichnung hängt von der Brave-Version ab.</p>
          <p>Auf einem Laptop ist auch localhost über einen SSH-Tunnel möglich.
            Auf dem Tablet bezeichnet localhost das Tablet, nicht den Pi.</p>
          <p>Der Pi muss erreichbar bleiben. Die App speichert keine vollständige Offline-Rezeptbibliothek
            und überträgt keine Änderungen nachträglich im Hintergrund.</p>
        </div>
      </details>
    </div>
    <span *ngIf="pwa.busy" role="status">Installation wird geöffnet …</span>
    <p *ngIf="pwa.error" role="alert" class="status">{{ pwa.error }}</p>
    <p *ngIf="!pwa.online" role="status" class="status">Offline: Verbindung zum Pi erforderlich.
      Änderungen werden nicht zur späteren Übertragung gespeichert.</p>
    <p *ngIf="pwa.updateAvailable" role="status" class="status">Neue App-Version bereit.
      Erst Bearbeitung abschließen und laufende TM5-Aktualisierung abwarten, dann das App-Fenster neu laden.</p>
  `,
  styles: [`
    :host { display: block; max-width: 24rem; font-size: 12px; color: #2f6548; }
    button, summary { font: inherit; border: 1px solid #dce5d8; border-radius: 9px; background: #fff;
      color: #2f6548; padding: 11px 13px; cursor: pointer; }
    button:focus-visible, summary:focus-visible { outline: 3px solid #d59631; outline-offset: 3px; }
    details { position: relative; }
    summary { white-space: nowrap; }
    .help { position: absolute; z-index: 20; right: 0; top: calc(100% + 8px); width: min(320px, 85vw);
      background: #fff; padding: 18px; border: 1px solid #dce5d8; border-radius: 12px; box-shadow: 0 8px 30px #18302220;
      line-height: 1.65; color: #344a38; }
    p { margin: 8px 0 0; }
    .status { padding: 9px; border-radius: 8px; background: #eef2e8; line-height: 1.5; }
  `],
})
export class PwaInstallComponent {
  constructor(public pwa: PwaService) {}
}
