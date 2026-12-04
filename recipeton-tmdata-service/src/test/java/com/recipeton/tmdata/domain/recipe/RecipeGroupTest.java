package com.recipeton.tmdata.domain.recipe;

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

import com.recipeton.tmdata.domain.recipe.lang.RecipeGroupLang;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;

import static java.util.List.of;

// Important as I'm using equals before setting Id
class RecipeGroupTest {

    @Test
    void testEqualsGivenTwoRecipeGroupsWithNullIdButLanguageDifferentThenEqualsFalse() {
        Assertions.assertThat(new RecipeGroup().setLangs(of(new RecipeGroupLang()))).isNotEqualTo(new RecipeGroup());
    }

    @Test
    void testEqualsGivenTwoRecipeGroupsWithNullIdThenNotEquals() {
        Assertions.assertThat(new RecipeGroup()).isNotEqualTo(new RecipeGroup());
    }

    @Test
    void testEqualsGivenTwoRecipeGroupsWithSameIdThenEqualsTrue() {
        Assertions.assertThat(new RecipeGroup().setId(1L).setLangs(List.of(new RecipeGroupLang())))
                .isEqualTo(new RecipeGroup().setId(1L).setLangs(of(new RecipeGroupLang())));
    }

    @Test
    void testHashCodeGivenTwoRecipeGroupsThenHashCodeSame() {
        Assertions.assertThat(new RecipeGroup().hashCode()).isEqualTo(new RecipeGroup().hashCode());
    }
}
