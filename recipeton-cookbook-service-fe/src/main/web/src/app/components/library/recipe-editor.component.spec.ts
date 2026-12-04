import { of, throwError } from 'rxjs';
import { RecipeEditorComponent } from './recipe-editor.component';
import { RecipeDraft } from './recipe-editor.model';

describe('RecipeEditorComponent personal drafts', () => {
  let editor: RecipeEditorComponent;
  let api: any;
  let doc: RecipeDraft;
  beforeEach(() => {
    doc = { version: 'v1', edited: false, sourceChanged: false, name: 'Suppe', recipeYield: '2 Portionen', warnings: [],
      sections: [{ name: 'Gemüse', ingredients: [{ amount: '30', unit: 'g', name: 'Öl' }],
        steps: [{ parts: [{ text: 'Mischen ' }, { command: { seconds: 90, speed: 2, temperature: 'off', reverse: false } }] }] }],
      preview: { name: 'Suppe', recipeSections: [] } };
    api = jasmine.createSpyObj('selection', ['editor', 'previewEdit', 'saveEdit', 'resetEdit', 'update']);
    api.editor.and.returnValue(of(JSON.parse(JSON.stringify(doc))));
    editor = new RecipeEditorComponent(api); editor.recipeId = 'r1'; editor.ngOnInit();
  });
  afterEach(() => editor.ngOnDestroy());
  it('loads structured values without saving or publishing', () => {
    expect(editor.minutes(editor.draft.sections[0].steps[0].parts[1].command)).toBe(1);
    expect(editor.dirty).toBeFalse(); expect(editor.canSave).toBeFalse(); expect(api.update).not.toHaveBeenCalled();
  });
  it('requires a current checked preview before saving', () => {
    editor.draft.name = 'Eigene Suppe'; editor.save(); expect(api.saveEdit).not.toHaveBeenCalled();
    api.previewEdit.and.returnValue(of({ ...doc, name: 'Eigene Suppe' })); editor.preview(); expect(editor.canSave).toBeTrue();
    editor.draft.name = 'Noch eine Änderung'; expect(editor.canSave).toBeFalse();
  });
  it('saves a personal version only, and emits the result', () => {
    editor.draft.name = 'Eigene Suppe'; api.previewEdit.and.returnValue(of(doc)); editor.preview();
    const saved = jasmine.createSpy('saved'); editor.saved.subscribe(saved);
    api.saveEdit.and.returnValue(of({ ...doc, edited: true, version: 'v2', name: 'Eigene Suppe' })); editor.save();
    expect(saved).toHaveBeenCalled(); expect(editor.dirty).toBeFalse(); expect(api.update).not.toHaveBeenCalled();
    expect(api.saveEdit.calls.mostRecent().args[1].version).toBe('v1');
  });
  it('keeps entered data on a version conflict', () => {
    editor.draft.name = 'Nicht verlieren'; api.previewEdit.and.returnValue(of(doc)); editor.preview();
    api.saveEdit.and.returnValue(throwError({ status: 409, error: { message: 'Rezept wurde geändert' } })); editor.save();
    expect(editor.error).toContain('geändert'); expect(editor.draft.name).toBe('Nicht verlieren'); expect(editor.dirty).toBeTrue();
  });
  it('preserves multiple operations and updates minute/second values', () => {
    const step = editor.draft.sections[0].steps[0]; editor.addCommand(step);
    expect(step.parts.filter(p => p.command).length).toBe(2);
    editor.setMinutes(step.parts[1].command, 2); editor.setSeconds(step.parts[1].command, 15);
    expect(step.parts[1].command.seconds).toBe(135);
  });
  it('requires explicit reset confirmation and never publishes', () => {
    editor.reset(); expect(api.resetEdit).not.toHaveBeenCalled();
    editor.confirmingReset = true; api.resetEdit.and.returnValue(of(doc)); editor.reset();
    expect(api.resetEdit).toHaveBeenCalledWith('r1', 'v1'); expect(api.update).not.toHaveBeenCalled();
  });
  it('asks before discarding unsaved changes and refuses closing during a request', () => {
    editor.draft.name = 'Entwurf'; spyOn(window, 'confirm').and.returnValue(false);
    expect(editor.canClose()).toBeFalse(); editor.busy = true; expect(editor.canClose()).toBeFalse();
  });
});
