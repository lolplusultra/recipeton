package com.recipeton.tmdata.service.recipe;

/*-
 * #%L
 * recipeton-tmdata-service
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

import com.recipeton.tmdata.domain.recipe.RecipeCategory;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;

import javax.persistence.QueryHint;
import java.util.List;
import java.util.Optional;

import static org.hibernate.jpa.QueryHints.HINT_CACHEABLE;

public interface RecipeCategoryRepository extends JpaRepository<RecipeCategory, Long>, JpaSpecificationExecutor<RecipeCategory> {

    @QueryHints(@QueryHint(name = HINT_CACHEABLE, value = "true"))
    List<RecipeCategory> findByPrimaryOrderByPosition(boolean primary);

    @QueryHints(@QueryHint(name = HINT_CACHEABLE, value = "true"))
    List<RecipeCategory> findByPrimaryOrderByUid(boolean primary);

    @Query("select rc from RecipeCategory rc join rc.recipes rcr GROUP BY rc HAVING count(rcr) > :count")
    List<RecipeCategory> findByRecipeCountIsGreaterThan(@Param("count") long count);

    @Query("select rc from RecipeCategory rc join rc.recipes rcr GROUP BY rc HAVING count(rcr) < :count")
    List<RecipeCategory> findByRecipeCountIsLessThan(@Param("count") long count);

    @QueryHints(@QueryHint(name = HINT_CACHEABLE, value = "true"))
    Optional<RecipeCategory> findByUid(String uid);
}
