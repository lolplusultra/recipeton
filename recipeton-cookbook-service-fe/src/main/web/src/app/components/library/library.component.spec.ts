import { of, throwError } from 'rxjs';
import { LibraryComponent } from './library.component';
import { SelectionStatus } from '../../services/selection.service';

describe('LibraryComponent selection workflow', () => {
  let component: LibraryComponent;
  let api: any;
  let cookbooks: any;
  let status: SelectionStatus;
  const recipe = { id: 'r2', name: 'Kuchen', bookId: 'source', selected: false, onTm5: false, warning: false, missing: false, keywords: ['Backen'] };

  beforeEach(() => {
    sessionStorage.removeItem('tm5-view');
    status = { selectedIds: ['r1'], lists: [], activeIds: ['r1'], libraryCount: 2, dirty: false, activeBookName: 'Source',
      securityEnabled: false, buildAvailable: true, job: { id: null, status: 'idle', message: '', running: false, recipeCount: 0 } };
    api = jasmine.createSpyObj('selection', ['status', 'library', 'select', 'listRecipe', 'update', 'favorite', 'week', 'selectFavorites', 'preparation', 'importRezeptwelt', 'editor']);
    api.editor.and.returnValue(throwError({ status: 404 }));
    api.status.and.returnValue(of(status));
    api.library.and.returnValue(of({ items: [{ ...recipe }], total: 1, page: 0 }));
    cookbooks = jasmine.createSpyObj('cookbooks', ['getRecipeDefinition']);
    component = new LibraryComponent(api, cookbooks, { snapshot: { paramMap: { get: () => null } } } as any, {} as any);
    component.ngOnInit();
  });
  afterEach(() => component.ngOnDestroy());

  it('starts with the saved selection and does not publish', () => {
    expect(component.view).toBe('selection');
    expect(component.state.selectedIds).toEqual(['r1']);
    expect(component.canUpdate).toBeFalse();
    expect(api.update).not.toHaveBeenCalled();
  });

  it('adding a recipe changes selection only', () => {
    api.select.and.returnValue(of({ ...status, selectedIds: ['r1', 'r2'], dirty: true }));
    component.toggle({ ...recipe });
    expect(api.select).toHaveBeenCalledWith('r2', true);
    expect(component.state.activeIds).toEqual(['r1']);
    expect(component.added).toBe(1);
    expect(api.update).not.toHaveBeenCalled();
  });

  it('adds a recipe from a custom list directly to Aktuelles', () => {
    component.view = 'list';
    component.listId = 'backen';
    component.state = { ...status, lists: [{ id: 'backen', name: 'Backen', recipeIds: ['r2'] }] };
    api.select.and.returnValue(of({ ...component.state, selectedIds: ['r1', 'r2'], dirty: true }));
    component.toggle({ ...recipe });
    expect(api.select).toHaveBeenCalledWith('r2', true);
    expect(api.listRecipe).not.toHaveBeenCalled();
    expect(component.state.selectedIds).toContain('r2');
  });

  it('removing an active recipe leaves the actual TM5 state unchanged', () => {
    component.state = { ...status, selectedIds: ['r1', 'r2'], activeIds: ['r1', 'r2'] };
    api.select.and.returnValue(of({ ...status, activeIds: ['r1', 'r2'], dirty: true }));
    component.toggle({ ...recipe, selected: true, onTm5: true });
    expect(api.select).toHaveBeenCalledWith('r2', false);
    expect(component.removed).toBe(1);
    expect(api.update).not.toHaveBeenCalled();
  });

  it('starts the update directly without a confirmation dialog', () => {
    component.state = { ...status, selectedIds: ['r1', 'r2'], dirty: true };
    api.update.and.returnValue(of({ ...component.state, job: { ...status.job, running: true, status: 'running' } }));
    component.update();
    expect(api.update).toHaveBeenCalledTimes(1);
    expect(component.state.job.running).toBeTrue();
    expect(component.canUpdate).toBeFalse();
  });

  it('failed selection write displays the error without optimistic state changes', () => {
    api.select.and.returnValue(throwError({ error: { errorMessage: 'Quelle fehlt' } }));
    component.toggle({ ...recipe });
    expect(component.error).toBe('Quelle fehlt');
    expect(component.state.selectedIds).toEqual(['r1']);
    expect(component.savingIds.size).toBe(0);
  });

  it('translates warning labels and renders instruction markup as plain text', () => {
    expect(component.categories({ ...recipe, keywords: ['Zzz problems', 'Backen'] })).toBe('Backen');
    expect(component.instruction('<nobr>2 Sek./Stufe 5</nobr> <img src=x onerror=evil()>')).toBe('[2 Sek./Stufe 5] ');
  });

  it('favorites are independent of selection and publication', () => {
    api.favorite.and.returnValue(of({ ...status, favoriteIds: ['r2'] }));
    component.toggleFavorite({ ...recipe });
    expect(api.favorite).toHaveBeenCalledWith('r2', true);
    expect(component.state.selectedIds).toEqual(['r1']);
    expect(component.state.activeIds).toEqual(['r1']);
    expect(api.update).not.toHaveBeenCalled();
  });

  it('Bald kochen changes only the weekly plan and combined pending counts', () => {
    api.week.and.returnValue(of({ ...status, weekIds: ['r2'], publishIds: ['r2', 'r1'], dirty: true }));
    component.toggleWeek({ ...recipe });
    expect(api.week).toHaveBeenCalledWith('r2', true);
    expect(component.state.selectedIds).toEqual(['r1']);
    expect(component.inWeek(recipe)).toBeTrue();
    expect(component.added).toBe(1);
    expect(api.select).not.toHaveBeenCalled();
    expect(api.update).not.toHaveBeenCalled();
  });

  it('removing a weekly recipe leaves Aktuelles intact', () => {
    component.state = { ...status, selectedIds: ['r1', 'r2'], weekIds: ['r2'] };
    api.week.and.returnValue(of({ ...component.state, weekIds: [], dirty: true }));
    component.view = 'week';
    component.toggleWeek(recipe);
    expect(api.week).toHaveBeenCalledWith('r2', false);
    expect(component.state.selectedIds).toContain('r2');
    expect(api.select).not.toHaveBeenCalled();
    expect(api.update).not.toHaveBeenCalled();
  });

  it('deduplicates combined counts and does not mark weekly-only active recipes for removal', () => {
    component.state = { ...status, selectedIds: ['r1'], weekIds: ['r1', 'r2'], activeIds: ['r1', 'r2'] };
    expect(component.plannedIds).toEqual(['r1', 'r2']);
    expect(component.planned(recipe)).toBeTrue();
    expect(component.added).toBe(0);
    expect(component.removed).toBe(0);
  });

  it('requires a builder for weekly-only publication, but not to clear both lists', () => {
    component.state = { ...status, selectedIds: [], weekIds: ['r2'], dirty: true, buildAvailable: false };
    expect(component.canUpdate).toBeFalse();
    component.state.weekIds = [];
    expect(component.canUpdate).toBeTrue();
  });

  it('does not optimistically change the weekly plan on a failed request', () => {
    api.week.and.returnValue(throwError({ error: { errorMessage: 'Quelle fehlt' } }));
    component.toggleWeek(recipe);
    expect(component.inWeek(recipe)).toBeFalse();
    expect(component.savingWeek.size).toBe(0);
    expect(component.error).toBe('Quelle fehlt');
  });

  it('restores the weekly navigation view', () => {
    sessionStorage.setItem('tm5-view', 'week');
    const restored = new LibraryComponent(api, cookbooks, { snapshot: { paramMap: { get: () => null } } } as any, {} as any);
    restored.ngOnInit();
    expect(restored.title).toBe('Meine Woche');
    expect(api.library).toHaveBeenCalledWith('week', '', 0, false, '');
    restored.ngOnDestroy();
  });

  it('using favorites updates draft only, then asks for separate publication', () => {
    api.selectFavorites.and.returnValue(of({ ...status, favoriteIds: ['r2'], selectedIds: ['r2'], dirty: true }));
    component.useFavorites();
    expect(component.view).toBe('selection');
    expect(component.state.selectedIds).toEqual(['r2']);
    expect(component.state.activeIds).toEqual(['r1']);
    expect(api.update).not.toHaveBeenCalled();
  });

  it('import opens the library without selecting, favoriting or publishing', () => {
    component.importUrl = 'https://www.rezeptwelt.de/test';
    api.importRezeptwelt.and.returnValue(of({ id: 'rw_test', message: 'Importiert', alreadyImported: false }));
    component.importRecipe();
    expect(component.query).toBe('rw_test');
    expect(component.view).toBe('library');
    expect(api.select).not.toHaveBeenCalled();
    expect(api.favorite).not.toHaveBeenCalled();
    expect(api.update).not.toHaveBeenCalled();
  });

  it('adding a Rezeptwelt recipe needs no separate review approval and does not publish', () => {
    component.preview = { ...recipe, selectable: true };
    api.select.and.returnValue(of({ ...status, selectedIds: ['r1', 'r2'], dirty: true }));
    component.toggle(component.preview);
    expect(api.select).toHaveBeenCalledWith('r2', true);
    expect(component.state.selectedIds).toContain('r2');
    expect(api.update).not.toHaveBeenCalled();
  });

  it('shows extraction evidence alongside unchanged original instructions', () => {
    const original = { source: 'https://www.rezeptwelt.de/test', devices: ['TM31'], recipeSections: [{ instructions: ['10 Sekunden Stufe 4 mischen.'] }] };
    const report = { commands: [{ step: 1, source: '10 Sekunden Stufe 4', normalized: '[10 Sek./Stufe 4]' }], warnings: [] };
    cookbooks.getRecipeDefinition.and.returnValue(of(original));
    api.preparation.and.returnValue(of(report));
    component.open({ ...recipe, selectable: true });
    expect(component.detail).toBe(original);
    expect(component.detail.devices).toEqual(['TM31']);
    expect(component.preparation).toBe(report);
    expect(api.select).not.toHaveBeenCalled();
    expect(api.update).not.toHaveBeenCalled();
  });

  it('a preview report failure is visible and cannot trigger publication', () => {
    cookbooks.getRecipeDefinition.and.returnValue(of({ source: 'https://www.rezeptwelt.de/test' }));
    api.preparation.and.returnValue(throwError({ message: 'network' }));
    component.open({ ...recipe, selectable: true });
    expect(component.preparationError).toContain('konnte nicht geladen werden');
    expect(component.preparation).toBeUndefined();
    expect(api.update).not.toHaveBeenCalled();
  });
});
