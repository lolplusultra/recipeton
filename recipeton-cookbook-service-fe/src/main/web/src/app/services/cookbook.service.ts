/*-
 * #%L
 * recipeton-cookbook-service-fe
 * %%
 * Copyright (C) 2021 tincomisc
 * %%
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public
 * License along with this program.  If not, see
 * <http://www.gnu.org/licenses/gpl-3.0.html>.
 * #L%
 */
import { HttpClient } from '@angular/common/http';
import { Injectable } from '@angular/core';
import { Observable } from 'rxjs';

import { AppConfig } from '../app.config';
import { Cookbook } from '../models/cookbook';
import { CookbookContents } from '../models/cookbookContents';
import { CookbookPublishRequest } from '../models/cookbookPublishRequest';
import { Recipe } from '../models/recipe';

@Injectable({
  providedIn: 'root',
})
export class CookbookService {
  private endpoint: string;

  constructor(private http: HttpClient) {
    this.endpoint = AppConfig.endpoints.cookbookApi;
  }

  getThumbnailUrl(cookbookId: string, recipeId: string): string {
    // Web cards need the original photo, not the TM5's 150px export.
    // Images are lazy-loaded by the cards and cached by the HTTP endpoint.
    return this.getImageUrl(cookbookId, recipeId);
  }

  getImageUrl(cookbookId: string, recipeId: string): string {
    return `${this.endpoint}/${cookbookId}/recipe/${recipeId}/image`;
  }

  getRecipeDefinition(
    cookbookId: string,
    recipeId: string
  ): Observable<Recipe> {
    // @ts-ignore
    return this.http.get(`${this.endpoint}/${cookbookId}/recipe/${recipeId}`);
  }

  get(cookbookId: string): Observable<Cookbook> {
    // @ts-ignore
    return this.http.get(`${this.endpoint}/${cookbookId}`);
  }

  getAll(): Observable<Cookbook[]> {
    return this.http.get<Cookbook[]>(this.endpoint);
  }

  getContents(cookbookId: string): Observable<CookbookContents> {
    // @ts-ignore
    return this.http.get(`${this.endpoint}/${cookbookId}/content`);
  }

  postPublishRequest(
    cookbookPublishRequest: CookbookPublishRequest
  ): Observable<any> {
    return this.http.post(
      `${this.endpoint}/${cookbookPublishRequest.id}/publish`,
      cookbookPublishRequest
    );
  }

  put(cookbook: Cookbook): Observable<any> {
    return this.http.put(`${this.endpoint}/${cookbook.id}`, cookbook);
  }

  static toTerms(text: string) {
    return text
      .normalize('NFD')
      .replace(/[/(/)\u0300-\u036f]/g, '')
      .replace("d'", 'de ')
      .replace("l'", ' ')
      .replace(/[-_]/g, ' ')
      .toLowerCase()
      .split(' ')
      .filter((s) => s.length >= 3)
      .filter((value, index, self) => {
        return self.indexOf(value) == index;
      })
      .sort();
  }
}
