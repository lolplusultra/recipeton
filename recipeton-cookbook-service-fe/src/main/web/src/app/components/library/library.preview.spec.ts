import { CommonModule } from '@angular/common';
import { NO_ERRORS_SCHEMA } from '@angular/core';
import { fakeAsync, TestBed, tick, waitForAsync } from '@angular/core/testing';
import { FormsModule } from '@angular/forms';
import { RouterTestingModule } from '@angular/router/testing';
import { of } from 'rxjs';
import { CookbookService } from '../../services/cookbook.service';
import { SelectionService } from '../../services/selection.service';
import { LibraryComponent } from './library.component';

describe('LibraryComponent rendered recipe sections', () => {
  beforeEach(waitForAsync(() => {
    sessionStorage.removeItem('tm5-view');
    TestBed.configureTestingModule({
      imports: [CommonModule, FormsModule, RouterTestingModule],
      declarations: [LibraryComponent],
      schemas: [NO_ERRORS_SCHEMA],
      providers: [
        { provide: SelectionService, useValue: {
          status: () => of({ selectedIds: [], activeIds: [], favoriteIds: [], libraryCount: 1, dirty: false,
            buildAvailable: true, securityEnabled: false, job: { running: false, status: 'idle' } }),
          library: () => of({ items: [], total: 0, page: 0 }),
        } },
        { provide: CookbookService, useValue: { getImageUrl: () => '', getThumbnailUrl: () => '' } },
      ],
    }).compileComponents();
  }));

  function render(sections: any[]) {
    const fixture = TestBed.createComponent(LibraryComponent);
    fixture.componentInstance.preview = { id: 'fixture', name: 'Test', bookId: 'source', keywords: [],
      selected: false, onTm5: false, warning: false, missing: false };
    fixture.componentInstance.detail = { name: 'Test', recipeSections: sections };
    fixture.detectChanges();
    return fixture;
  }

  it('shows Rezeptwelt import only in the library and keeps a typed URL when navigating', fakeAsync(() => {
    const fixture = render([]);
    fixture.componentInstance.importUrl = 'https://www.rezeptwelt.de/test';
    for (const view of ['selection', 'active', 'favorites', 'library'] as const) {
      fixture.componentInstance.view = view;
      fixture.detectChanges();
      tick();
      expect(!!fixture.nativeElement.querySelector('.url-import')).toBe(view === 'library');
    }
    expect(fixture.nativeElement.querySelector('#recipe-url').value).toBe('https://www.rezeptwelt.de/test');
    fixture.destroy();
  }));

  it('renders icon-only weekly controls and consistent add wording', () => {
    const fixture = render([]);
    const component = fixture.componentInstance;
    component.items = [{ ...component.preview }];
    fixture.detectChanges();
    const card = fixture.nativeElement.querySelector('.recipe-card');
    const calendar = card.querySelector('.calendar-button');
    expect(calendar.textContent.trim()).toBe('+');
    expect(calendar.querySelector('app-local-icon').getAttribute('name')).toBe('calendar');
    expect(calendar.getAttribute('aria-label')).toBe('Bald kochen: Test');
    expect(calendar.getAttribute('aria-pressed')).toBe('false');
    expect(card.querySelector('.card-actions .week-button')).toBeNull();
    const footer = fixture.nativeElement.querySelector('.preview-actions');
    expect(footer.querySelector('.week-button').textContent.trim()).toBe('+');
    expect(calendar.querySelector('.calendar-action-icon').getAttribute('aria-hidden')).toBe('true');
    expect(footer.querySelector('.week-button').getAttribute('aria-label')).toBe('Bald kochen');
    expect(footer.querySelector('.preview-selection-button').textContent.trim()).toBe('Hinzufügen');
    expect(card.querySelector('.selection-button').textContent.trim()).toBe('Hinzufügen');
    component.state.weekIds = ['fixture'];
    component.state.selectedIds = ['fixture'];
    component.preview.selected = true;
    fixture.detectChanges();
    expect(calendar.classList.contains('marked')).toBeTrue();
    expect(calendar.getAttribute('aria-pressed')).toBe('true');
    expect(calendar.getAttribute('aria-label')).toBe('Aus Meine Woche entfernen: Test');
    expect(calendar.querySelector('.calendar-action-sign').textContent).toBe('−');
    expect(footer.querySelector('.week-button').getAttribute('aria-label')).toBe('Aus Woche entfernen');
    expect(footer.querySelector('.week-button .calendar-action-sign').textContent).toBe('−');
    expect(footer.querySelector('.preview-selection-button').textContent.trim()).toBe('Entfernen');
    component.state.weekIds = [];
    fixture.detectChanges();
    expect(calendar.querySelector('.calendar-action-sign').textContent).toBe('+');
    expect(footer.querySelector('.week-button .calendar-action-sign').textContent).toBe('+');
    fixture.destroy();
  });

  it('disables weekly icons while saving and on unsupported recipes', () => {
    const fixture = render([]);
    const component = fixture.componentInstance;
    component.items = [{ ...component.preview, selectable: false }];
    component.preview.selectable = false;
    fixture.detectChanges();
    const card = fixture.nativeElement.querySelector('.calendar-button');
    const dialog = fixture.nativeElement.querySelector('.preview-actions .week-button');
    expect(card.disabled).toBeTrue();
    expect(dialog.disabled).toBeTrue();
    component.state.weekIds = ['fixture'];
    fixture.detectChanges();
    expect(card.disabled).toBeFalse();
    expect(dialog.disabled).toBeFalse();
    component.savingWeek.add('fixture');
    fixture.detectChanges();
    expect(card.disabled).toBeTrue();
    expect(dialog.disabled).toBeTrue();
    expect(card.getAttribute('aria-busy')).toBe('true');
    expect(dialog.getAttribute('aria-busy')).toBe('true');
    fixture.destroy();
  });

  it('does not render empty preparation blocks for ingredient-only groups', () => {
    const fixture = render([{ name: 'Sauce', ingredients: ['10 g Salz'], instructions: [] }]);
    const section = fixture.nativeElement.querySelector('.recipe-section');
    expect(section.querySelector('h3').textContent).toBe('Sauce');
    expect(section.querySelector('h4').textContent).toBe('Zutaten');
    expect(section.querySelectorAll('h4').length).toBe(1);
    expect(section.querySelector('ol')).toBeNull();
    expect(section.querySelector('ul li').textContent).toBe('10 g Salz');
    fixture.destroy();
  });

  it('does not render empty ingredient blocks for preparation-only groups', () => {
    const fixture = render([{ name: 'Das Testgemüse...', ingredients: [], instructions: ['Das Testgemüse marinieren.'] }]);
    const section = fixture.nativeElement.querySelector('.recipe-section');
    expect(section.querySelector('h3').textContent).toBe('Das Testgemüse...');
    expect(section.querySelector('h4').textContent).toBe('Zubereitung');
    expect(section.querySelectorAll('h4').length).toBe(1);
    expect(section.querySelector('ul')).toBeNull();
    expect(section.querySelector('ol li').textContent).toBe('Das Testgemüse marinieren.');
    fixture.destroy();
  });

  it('keeps mixed sections and source content but omits wholly empty groups', () => {
    const source = [{ name: 'Empty', ingredients: [], instructions: [] }, { name: 'Missing arrays' },
      { name: 'Mischen', ingredients: ['1 TL Salz'], instructions: ['[3 Sek./Stufe 5] mischen.'] }];
    const before = JSON.stringify(source);
    const fixture = render(source);
    const sections = fixture.nativeElement.querySelectorAll('.recipe-section');
    expect(sections.length).toBe(1);
    expect(sections[0].querySelectorAll('h4').length).toBe(2);
    expect(sections[0].querySelector('ol li').textContent).toBe('[3 Sek./Stufe 5] mischen.');
    expect(JSON.stringify(source)).toBe(before);
    fixture.destroy();
  });
});
