import { Component, ElementRef, OnDestroy, OnInit, ViewChild } from '@angular/core';
import { ActivatedRoute, Router } from '@angular/router';
import { Subscription } from 'rxjs';
import { AppConfig } from '../../app.config';
import { CookbookService } from '../../services/cookbook.service';
import { LibraryRecipe, RecipeList, SelectionService, SelectionStatus } from '../../services/selection.service';
import { RecipeEditorComponent } from './recipe-editor.component';
import { RecipeDraft } from './recipe-editor.model';

@Component({
  selector: 'app-library',
  templateUrl: './library.component.html',
  styleUrls: ['./library.component.scss'],
})
export class LibraryComponent implements OnInit, OnDestroy {
  @ViewChild(RecipeEditorComponent) recipeEditor: RecipeEditorComponent;
  editing = false;
  personalPreview = false;
  @ViewChild('previewClose') previewClose: ElementRef<HTMLButtonElement>;
  @ViewChild('updateButton') updateButton: ElementRef<HTMLButtonElement>;
  state: SelectionStatus;
  items: LibraryRecipe[] = [];
  view = 'selection';
  query = '';
  warnings = false;
  page = 0;
  total = 0;
  loading = true;
  error = '';
  notice = '';
  savingIds = new Set<string>();
  starting = false;
  savingFavorites = new Set<string>();
  savingWeek = new Set<string>();
  confirmingFavorites = false;
  replacingFavorites = false;
  listId = '';
  newListName = '';
  savingList = false;
  importUrl = '';
  importing = false;
  preparation: any;
  preparationError = '';
  preview: LibraryRecipe;
  detail: any;
  detailLoading = false;
  private listRequest: Subscription;
  private subscriptions = new Subscription();
  private searchTimer: ReturnType<typeof setTimeout>;
  private pollTimer: ReturnType<typeof setTimeout>;
  private lastFocus: HTMLElement;
  private destroyed = false;

  constructor(private selection: SelectionService, private cookbooks: CookbookService,
              private route: ActivatedRoute, private router: Router) {}

  ngOnInit() {
    const stored = sessionStorage.getItem('tm5-view');
    if (['library', 'favorites', 'week', 'selection', 'active'].includes(stored)) this.view = stored;
    this.refresh();
    const book = this.route.snapshot.paramMap.get('cookbookId');
    const id = this.route.snapshot.paramMap.get('recipeId');
    if (book && id) this.open({ id, bookId: book, name: 'Rezept', keywords: [], selected: false, onTm5: false, warning: false, missing: false });
  }

  get currentList(): RecipeList { return this.state?.lists?.find(list => list.id === this.listId); }
  get title() { return this.view === 'library' ? 'Bibliothek' : this.view === 'favorites' ? 'Favoriten' : this.view === 'week' ? 'Meine Woche' : this.view === 'active' ? 'Auf dem TM5' : this.view === 'list' ? this.currentList?.name || 'Liste' : 'Aktuelles'; }
  get description() {
    return this.view === 'library' ? 'Entdecken, auswählen und deine Sammlung zusammenstellen.' :
      this.view === 'favorites' ? 'Deine gemerkten Rezepte. Erst für den TM5 vormerken, danach ausdrücklich veröffentlichen.' :
      this.view === 'week' ? 'Bald kochen: Diese Rezepte werden zusammen mit „Aktuelles“ veröffentlicht und auf dem TM5 mit „- “ vorangestellt.' :
      this.view === 'active' ? 'Diese Rezepte sind im aktuell bereitgestellten Kochbuch enthalten.' :
      this.view === 'list' ? 'Deine eigene Rezeptliste. Du kannst sie nach „Aktuelles“ übernehmen; „Meine Woche“ bleibt erhalten.' :
      'Deine dauerhafte Auswahl. Beim Aktualisieren wird „Meine Woche“ zusätzlich übernommen.';
  }
  get plannedIds(): string[] { return this.state?.publishIds || [...new Set([...(this.state?.weekIds || []), ...(this.state?.selectedIds || [])])]; }
  get added() { return this.state ? this.plannedIds.filter(id => !this.state.activeIds.includes(id)).length : 0; }
  get removed() { return this.state ? this.state.activeIds.filter(id => !this.plannedIds.includes(id)).length : 0; }
  get pages() { return Math.max(1, Math.ceil(this.total / 24)); }
  get canUpdate() { return this.state && !this.state.job.running && !this.starting && this.state.dirty && (this.state.buildAvailable || !this.plannedIds.length); }

  refresh() {
    this.subscriptions.add(this.selection.status().subscribe(state => {
      this.applyStatus(state);
      this.load();
    }, error => { this.loading = false; this.showError(error); }));
  }

  private applyStatus(state: SelectionStatus) {
    const finished = this.state && this.state.job.running && !state.job.running;
    this.state = state;
    this.items.forEach(item => {
      item.selected = state.selectedIds.includes(item.id);
      item.favorite = (state.favoriteIds || []).includes(item.id);
      item.weekly = (state.weekIds || []).includes(item.id);
      item.onTm5 = state.activeIds.includes(item.id);
    });
    if (this.preview) {
      this.preview.selected = state.selectedIds.includes(this.preview.id);
      this.preview.favorite = (state.favoriteIds || []).includes(this.preview.id);
      this.preview.weekly = (state.weekIds || []).includes(this.preview.id);
    }
    if (this.pollTimer) clearTimeout(this.pollTimer);
    if (state.job.running && !this.destroyed) this.pollTimer = setTimeout(() => this.poll(), 3000);
    if (finished) {
      this.notice = state.job.status === 'complete' ? state.job.message : '';
      this.load();
    }
  }

  private poll() {
    this.subscriptions.add(this.selection.status().subscribe(state => this.applyStatus(state), error => {
      this.showError(error);
      if (!this.destroyed) this.pollTimer = setTimeout(() => this.poll(), 6000);
    }));
  }

  load() {
    if (this.listRequest) this.listRequest.unsubscribe();
    this.loading = true;
    this.listRequest = this.selection.library(this.view, this.query, this.page, this.warnings, this.listId).subscribe(result => {
      this.items = result.items;
      this.total = result.total;
      this.loading = false;
      if (this.page >= this.pages) { this.page = this.pages - 1; this.load(); }
    }, error => { this.loading = false; this.showError(error); });
  }

  navigate(view: string) {
    clearTimeout(this.searchTimer);
    this.view = view;
    sessionStorage.setItem('tm5-view', view);
    this.page = 0;
    this.query = '';
    this.warnings = false;
    this.load();
  }

  openList(list: RecipeList) {
    this.listId = list.id;
    this.navigate('list');
  }

  createList() {
    const name = this.newListName.trim();
    if (!name || this.savingList) return;
    this.savingList = true;
    this.subscriptions.add(this.selection.createList(name).subscribe(state => {
      this.savingList = false; this.newListName = ''; this.applyStatus(state);
      const created = state.lists[state.lists.length - 1];
      if (created) this.openList(created);
    }, error => { this.savingList = false; this.showError(error); }));
  }

  renameCurrentList() {
    if (!this.currentList) return;
    const name = window.prompt('Neuer Listenname', this.currentList.name)?.trim();
    if (!name || name === this.currentList.name) return;
    this.subscriptions.add(this.selection.renameList(this.currentList.id, name).subscribe(state => this.applyStatus(state), error => this.showError(error)));
  }

  deleteCurrentList() {
    if (!this.currentList || !window.confirm('Liste „' + this.currentList.name + '“ löschen? Die Rezepte bleiben in der Bibliothek.')) return;
    this.subscriptions.add(this.selection.deleteList(this.currentList.id).subscribe(state => {
      this.applyStatus(state); this.listId = ''; this.navigate('library');
    }, error => this.showError(error)));
  }

  useCurrentList() {
    if (!this.currentList || !window.confirm('„Aktuelles“ durch „' + this.currentList.name + '“ ersetzen? „Meine Woche“ bleibt erhalten.')) return;
    const total = this.currentList.recipeIds.length;
    this.subscriptions.add(this.selection.selectList(this.currentList.id).subscribe(state => {
      const skipped = total - state.selectedIds.length;
      this.applyStatus(state);
      this.notice = state.selectedIds.length + ' geeignete Rezepte als TM5-Auswahl vorgemerkt.' +
        (skipped ? ' ' + skipped + ' nicht verfügbare oder nicht TM5-kompatible Rezepte bleiben nur in der Liste.' : '') +
        ' Veröffentlicht wird erst mit „TM5 aktualisieren“.';
      this.navigate('selection');
    }, error => this.showError(error)));
  }

  included(item: LibraryRecipe) { return item.selected; }
  inWeek(item: LibraryRecipe) { return (this.state?.weekIds || []).includes(item.id); }
  planned(item: LibraryRecipe) { return this.plannedIds.includes(item.id); }

  addToList(item: LibraryRecipe, listId: string) {
    if (!listId || this.savingIds.has(item.id)) return;
    this.savingIds.add(item.id);
    this.subscriptions.add(this.selection.listRecipe(listId, item.id, true).subscribe(state => {
      this.savingIds.delete(item.id); this.applyStatus(state);
      const list = state.lists.find(candidate => candidate.id === listId);
      this.notice = 'Zu „' + (list?.name || 'Liste') + '“ hinzugefügt.';
    }, error => { this.savingIds.delete(item.id); this.showError(error); }));
  }

  removeFromCurrentList(item: LibraryRecipe) {
    if (!this.listId || this.savingIds.has(item.id)) return;
    this.savingIds.add(item.id);
    const listName = this.currentList?.name || 'Liste';
    this.subscriptions.add(this.selection.listRecipe(this.listId, item.id, false).subscribe(state => {
      this.savingIds.delete(item.id);
      this.applyStatus(state);
      this.notice = 'Aus „' + listName + '“ entfernt.';
      this.load();
    }, error => { this.savingIds.delete(item.id); this.showError(error); }));
  }

  search() {
    clearTimeout(this.searchTimer);
    this.searchTimer = setTimeout(() => { this.page = 0; this.load(); }, 300);
  }
  filterWarnings() { this.page = 0; this.load(); }
  paginate(delta: number) { this.page += delta; this.load(); }
  trackRecipe(index: number, item: LibraryRecipe) { return item.id; }
  thumbnail(item: LibraryRecipe) { return this.cookbooks.getThumbnailUrl(item.bookId, item.id); }
  image() { return this.preview ? this.cookbooks.getImageUrl(this.preview.bookId, this.preview.id) : ''; }
  categories(item: LibraryRecipe) { return item.keywords.filter(k => k !== 'Zzz problems' && k !== 'Textrezept – manuell einstellen').slice(0, 2).join(' · '); }

  toggle(item: LibraryRecipe) {
    if (this.savingIds.has(item.id)) return;
    this.error = '';
    const include = !this.included(item);
    this.savingIds.add(item.id);
    this.subscriptions.add(this.selection.select(item.id, include).subscribe(state => {
      this.savingIds.delete(item.id);
      this.applyStatus(state);
      this.notice = include ? 'Zu „Aktuelles“ hinzugefügt. Der TM5 bleibt bis zur Aktualisierung unverändert.' : 'Aus „Aktuelles“ entfernt. Das Rezept bleibt in der Bibliothek.';
      if (this.view === 'selection') this.load();
    }, error => { this.savingIds.delete(item.id); this.showError(error); }));
  }

  toggleWeek(item: LibraryRecipe) {
    if (!this.state || this.savingWeek.has(item.id)) return;
    const include = !this.inWeek(item);
    this.error = '';
    this.savingWeek.add(item.id);
    this.subscriptions.add(this.selection.week(item.id, include).subscribe(state => {
      this.savingWeek.delete(item.id);
      this.applyStatus(state);
      this.notice = include ? 'Zu „Meine Woche“ hinzugefügt. Erst „TM5 aktualisieren“ überträgt das Rezept.' : 'Aus „Meine Woche“ entfernt. „Aktuelles“ bleibt unverändert.';
      if (this.view === 'week') this.load();
    }, error => { this.savingWeek.delete(item.id); this.showError(error); }));
  }

  toggleFavorite(item: LibraryRecipe) {
    if (this.savingFavorites.has(item.id)) return;
    this.savingFavorites.add(item.id);
    const include = !(this.state.favoriteIds || []).includes(item.id);
    this.subscriptions.add(this.selection.favorite(item.id, include).subscribe(state => {
      this.savingFavorites.delete(item.id);
      this.applyStatus(state);
      this.notice = include ? 'Als Favorit gemerkt. TM5-Auswahl und Veröffentlichung bleiben unverändert.' : 'Favorit entfernt. Die TM5-Auswahl bleibt unverändert.';
      if (this.view === 'favorites') this.load();
    }, error => { this.savingFavorites.delete(item.id); this.showError(error); }));
  }

  useFavorites() {
    if (this.replacingFavorites) return;
    this.replacingFavorites = true;
    this.subscriptions.add(this.selection.selectFavorites().subscribe(state => {
      this.replacingFavorites = false; this.confirmingFavorites = false;
      this.applyStatus(state);
      this.notice = 'Favoriten als TM5-Auswahl vorgemerkt. Zum Veröffentlichen jetzt „TM5 aktualisieren“ wählen.';
      this.navigate('selection');
    }, error => { this.replacingFavorites = false; this.confirmingFavorites = false; this.showError(error); }));
  }

  importRecipe() {
    if (this.importing || !this.importUrl.trim()) return;
    this.importing = true; this.error = ''; this.notice = '';
    this.subscriptions.add(this.selection.importRezeptwelt(this.importUrl.trim()).subscribe(result => {
      this.importing = false; this.importUrl = ''; this.notice = result.message;
      this.view = 'library'; sessionStorage.setItem('tm5-view', this.view);
      this.query = result.id; this.page = 0; this.warnings = false;
      this.refresh();
    }, error => { this.importing = false; this.showError(error); }));
  }

  update() {
    if (!this.canUpdate) return;
    this.starting = true;
    this.error = '';
    this.subscriptions.add(this.selection.update().subscribe(state => {
      this.starting = false;
      this.applyStatus(state);
      this.updateButton?.nativeElement.focus();
    }, error => { this.starting = false; this.showError(error); }));
  }

  open(item: LibraryRecipe) {
    if (!item.bookId || item.missing) return;
    this.lastFocus = document.activeElement as HTMLElement;
    this.preview = { ...item };
    this.editing = false;
    this.personalPreview = false;
    this.preparation = undefined;
    this.preparationError = '';
    this.detail = undefined;
    this.detailLoading = true;
    setTimeout(() => this.previewClose?.nativeElement.focus());
    this.subscriptions.add(this.cookbooks.getRecipeDefinition(item.bookId, item.id).subscribe(recipe => {
      if (!this.preview || this.preview.id !== item.id) return;
      this.detail = recipe;
      this.detailLoading = false;
      if (this.view !== 'active' && item.selectable !== false) {
        this.subscriptions.add(this.selection.editor(item.id).subscribe(doc => {
          if (this.preview?.id === item.id && !this.editing) {
            this.detail = doc.preview;
            this.personalPreview = doc.edited;
            if (doc.edited) this.preparation = undefined;
          }
        }, () => { /* Keep read-only preview when the original cannot be edited. */ }));
      }
      if (recipe.source?.startsWith('https://www.rezeptwelt.de/') && item.selectable !== false) {
        this.subscriptions.add(this.selection.preparation(item.id).subscribe(report => {
          if (this.preview?.id === item.id) this.preparation = report;
        }, () => { if (this.preview?.id === item.id) this.preparationError = 'Geräteerkennung konnte nicht geladen werden. Bitte erneut öffnen.'; }));
      }
    }, error => { this.detailLoading = false; this.showError(error); }));
  }
  closePreview() {
    if (this.editing && this.recipeEditor && !this.recipeEditor.canClose()) return;
    this.editing = false;
    this.preview = undefined;
    this.lastFocus?.focus();
    if (this.route.snapshot.paramMap.get('recipeId')) this.router.navigate([AppConfig.routes.recipeton]);
  }
  editedRecipe(doc: RecipeDraft) {
    this.editing = false;
    this.detail = doc.preview;
    this.personalPreview = doc.edited;
    this.preview.name = doc.name;
    this.preview.edited = doc.edited;
    this.preparation = undefined;
    this.notice = doc.edited ? 'Persönliche Fassung gespeichert. Der TM5 bleibt bis zur Aktualisierung unverändert.' : 'Original wiederhergestellt. Der TM5 bleibt bis zur Aktualisierung unverändert.';
    this.refresh();
  }
  instruction(text: string) { return text.replace(/<nobr>/g, '[').replace(/<\/nobr>/g, ']').replace(/<[^>]*>/g, ''); }
  private showError(error: any) {
    this.error = error?.error?.message || error?.error?.errorMessage || error?.message || 'Die Anfrage ist fehlgeschlagen. Bitte erneut versuchen.';
  }
  ngOnDestroy() {
    this.destroyed = true;
    clearTimeout(this.pollTimer);
    clearTimeout(this.searchTimer);
    this.listRequest?.unsubscribe();
    this.subscriptions.unsubscribe();
  }
}
