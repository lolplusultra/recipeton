import { Component, EventEmitter, HostListener, Input, OnDestroy, OnInit, Output } from '@angular/core';
import { Subscription } from 'rxjs';
import { SelectionService } from '../../services/selection.service';
import { EditorStep, MachineCommand, RecipeDraft } from './recipe-editor.model';

@Component({ selector: 'app-recipe-editor', templateUrl: './recipe-editor.component.html', styleUrls: ['./recipe-editor.component.scss'] })
export class RecipeEditorComponent implements OnInit, OnDestroy {
  @Input() recipeId: string;
  @Output() saved = new EventEmitter<RecipeDraft>();
  @Output() closed = new EventEmitter<void>();
  draft: RecipeDraft;
  checked: RecipeDraft;
  loading = true;
  busy = false;
  error = '';
  confirmingReset = false;
  readonly temperatures = ['off', '37', ...Array.from({ length: 17 }, (_, i) => String(40 + i * 5)), 'Varoma'];
  readonly speeds = [0, 0.3, ...Array.from({ length: 20 }, (_, i) => (i + 1) / 2)];
  private baseline = '';
  private checkedPayload = '';
  private subscriptions = new Subscription();
  constructor(private api: SelectionService) { }
  ngOnInit() {
    this.subscriptions.add(this.api.editor(this.recipeId).subscribe(doc => {
      this.draft = doc; this.baseline = this.payload(); this.loading = false;
    }, error => { this.loading = false; this.showError(error); }));
  }
  payload() { return this.draft ? JSON.stringify({ version: this.draft.version, name: this.draft.name, recipeYield: this.draft.recipeYield, sections: this.draft.sections }) : ''; }
  get dirty() { return this.payload() !== this.baseline; }
  get canSave() { return this.dirty && this.checkedPayload === this.payload() && !this.busy; }
  invalidatePreview() { this.checked = undefined; this.checkedPayload = ''; }
  minutes(command: MachineCommand) { return Math.floor(command.seconds / 60); }
  seconds(command: MachineCommand) { return command.seconds % 60; }
  setMinutes(command: MachineCommand, minutes: number) { command.seconds = Number(minutes) * 60 + this.seconds(command); this.invalidatePreview(); }
  setSeconds(command: MachineCommand, seconds: number) { command.seconds = this.minutes(command) * 60 + Number(seconds); this.invalidatePreview(); }
  addCommand(step: EditorStep) { step.parts.push({ command: { seconds: 10, speed: 1, temperature: 'off', reverse: false } }); this.invalidatePreview(); }
  move(items: any[], index: number, delta: number) {
    if (index + delta < 0 || index + delta >= items.length) return;
    [items[index], items[index + delta]] = [items[index + delta], items[index]]; this.invalidatePreview();
  }
  remove(items: any[], index: number) { items.splice(index, 1); this.invalidatePreview(); }
  preview() {
    if (this.busy || !this.draft) return;
    const payload = this.payload(); this.busy = true; this.error = '';
    this.subscriptions.add(this.api.previewEdit(this.recipeId, JSON.parse(payload)).subscribe(doc => {
      this.busy = false;
      if (payload === this.payload()) { this.checked = doc; this.checkedPayload = payload; }
    }, error => { this.busy = false; this.invalidatePreview(); this.showError(error); }));
  }
  save() {
    if (!this.canSave) return;
    this.busy = true; this.error = '';
    this.subscriptions.add(this.api.saveEdit(this.recipeId, JSON.parse(this.payload())).subscribe(doc => {
      this.busy = false; this.draft = doc; this.baseline = this.payload(); this.saved.emit(doc);
    }, error => { this.busy = false; this.showError(error); }));
  }
  reset() {
    if (!this.confirmingReset || this.busy) return;
    this.busy = true; this.error = '';
    this.subscriptions.add(this.api.resetEdit(this.recipeId, this.draft.version).subscribe(doc => {
      this.busy = false; this.draft = doc; this.baseline = this.payload(); this.saved.emit(doc);
    }, error => { this.busy = false; this.showError(error); }));
  }
  canClose() { return !this.busy && (!this.dirty || window.confirm('Ungespeicherte Rezeptänderungen verwerfen?')); }
  @HostListener('window:beforeunload', ['$event']) beforeUnload(event: BeforeUnloadEvent) {
    if (this.dirty) { event.preventDefault(); event.returnValue = ''; }
  }
  cancel() { if (this.canClose()) this.closed.emit(); }
  private showError(error: any) { this.error = error?.error?.message || error?.error?.errorMessage || error?.message || 'Rezept konnte nicht gespeichert werden. Deine Eingaben bleiben erhalten.'; }
  ngOnDestroy() { this.subscriptions.unsubscribe(); }
}
