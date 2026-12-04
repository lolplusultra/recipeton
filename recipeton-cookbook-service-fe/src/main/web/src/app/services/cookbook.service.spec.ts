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
import { HttpClientTestingModule } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { CookbookService } from './cookbook.service';

describe('CookbookService', () => {
  let service: CookbookService;

  beforeEach(() => {
    TestBed.configureTestingModule({ imports: [HttpClientTestingModule] });
    service = TestBed.inject(CookbookService);
  });

  it('should be created', () => {
    expect(service).toBeTruthy();
  });

  it('uses original photos for both web cards and previews without changing TM5 exports', () => {
    expect(service.getThumbnailUrl('book', 'recipe')).toBe(service.getImageUrl('book', 'recipe'));
    expect(service.getThumbnailUrl('book', 'recipe')).toContain('/recipe/recipe/image');
    expect(service.getThumbnailUrl('book', 'recipe')).not.toContain('/thumbnail');
  });
});
