import { HttpClient } from '@angular/common/http';
import { Injectable } from '@angular/core';
import { environment } from '../../environments/environment';
import { RecipeDraft } from '../components/library/recipe-editor.model';

export interface LibraryRecipe {
  id: string;
  name: string;
  bookId: string;
  keywords: string[];
  selected: boolean;
  favorite?: boolean;
  weekly?: boolean;
  reviewRequired?: boolean;
  reviewable?: boolean;
  onTm5: boolean;
  warning: boolean;
  missing: boolean;
  edited?: boolean;
  selectable?: boolean;
  unavailableReason?: string;
}

export interface SelectionStatus {
  selectedIds: string[];
  weekIds?: string[];
  publishIds?: string[];
  favoriteIds?: string[];
  reviewedIds?: string[];
  lists: RecipeList[];
  activeIds: string[];
  libraryCount: number;
  dirty: boolean;
  activeBookName: string;
  securityEnabled: boolean;
  buildAvailable: boolean;
  job: { id: string; status: string; message: string; running: boolean; recipeCount: number };
}

export interface RecipeList { id: string; name: string; recipeIds: string[]; }

@Injectable({ providedIn: 'root' })
export class SelectionService {
  private root = environment.apiRoot + '/api';
  constructor(private http: HttpClient) {}

  status() { return this.http.get<SelectionStatus>(this.root + '/selection'); }
  library(view: string, query: string, page: number, warnings: boolean, listId?: string) {
    return this.http.get<{ items: LibraryRecipe[]; total: number; page: number }>(this.root + '/library', {
      params: { view, query, page: String(page), size: '24', warnings: String(warnings), ...(listId ? { listId } : {}) },
    });
  }
  select(id: string, selected: boolean) {
    return this.http.put<SelectionStatus>(this.root + '/selection/recipes/' + encodeURIComponent(id), { selected });
  }
  update() { return this.http.post<SelectionStatus>(this.root + '/selection/update', { confirmIdle: true }); }
  week(id: string, selected: boolean) { return this.http.put<SelectionStatus>(this.root + '/selection/week/' + encodeURIComponent(id), { selected }); }
  favorite(id: string, selected: boolean) { return this.http.put<SelectionStatus>(this.root + '/selection/favorites/' + encodeURIComponent(id), { selected }); }
  selectFavorites() { return this.http.put<SelectionStatus>(this.root + '/selection/from-favorites', { confirmReplace: true }); }
  createList(name: string) { return this.http.post<SelectionStatus>(this.root + '/selection/lists', { name }); }
  renameList(id: string, name: string) { return this.http.put<SelectionStatus>(this.root + '/selection/lists/' + encodeURIComponent(id), { name }); }
  deleteList(id: string) { return this.http.delete<SelectionStatus>(this.root + '/selection/lists/' + encodeURIComponent(id)); }
  listRecipe(listId: string, recipeId: string, selected: boolean) {
    return this.http.put<SelectionStatus>(this.root + '/selection/lists/' + encodeURIComponent(listId) + '/recipes/' + encodeURIComponent(recipeId), { selected });
  }
  selectList(id: string) { return this.http.put<SelectionStatus>(this.root + '/selection/from-list/' + encodeURIComponent(id), { confirmReplace: true }); }
  preparation(id: string) { return this.http.get<any>(this.root + '/selection/recipes/' + encodeURIComponent(id) + '/preparation'); }
  editor(id: string) { return this.http.get<RecipeDraft>(this.root + '/selection/recipes/' + encodeURIComponent(id) + '/editor'); }
  previewEdit(id: string, draft: any) { return this.http.post<RecipeDraft>(this.root + '/selection/recipes/' + encodeURIComponent(id) + '/editor/preview', draft); }
  saveEdit(id: string, draft: any) { return this.http.put<RecipeDraft>(this.root + '/selection/recipes/' + encodeURIComponent(id) + '/editor', draft); }
  resetEdit(id: string, version: string) { return this.http.post<RecipeDraft>(this.root + '/selection/recipes/' + encodeURIComponent(id) + '/editor/reset', { version }); }
  importRezeptwelt(url: string) { return this.http.post<{id: string; message: string; alreadyImported: boolean}>(this.root + '/import/rezeptwelt', { url }); }
}
