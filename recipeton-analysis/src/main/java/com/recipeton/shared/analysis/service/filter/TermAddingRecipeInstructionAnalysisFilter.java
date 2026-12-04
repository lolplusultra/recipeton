package com.recipeton.shared.analysis.service.filter;

/*-
 * #%L
 * recipeton-analysis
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

import com.recipeton.shared.analysis.domain.RecipeInstructionAnalysis;
import com.recipeton.shared.analysis.domain.RecipeInstructionMatch;
import com.recipeton.shared.analysis.domain.RecipeInstructionTag;
import com.recipeton.shared.analysis.domain.RecipeInstructionTerm;

public abstract class TermAddingRecipeInstructionAnalysisFilter implements RecipeInstructionAnalysisFilter {

    private final String query;

    protected TermAddingRecipeInstructionAnalysisFilter(String query) {
        this.query = query;
    }

    public RecipeInstructionAnalysis addTerm(RecipeInstructionAnalysis recipeInstructionAnalysis, RecipeInstructionTag tag) {
        recipeInstructionAnalysis.addTerm(new RecipeInstructionTerm(tag, RecipeInstructionMatch.ofContext(query)));
        return recipeInstructionAnalysis;
    }

    public RecipeInstructionAnalysis addTermIfNotPresent(RecipeInstructionAnalysis recipeInstructionAnalysis, RecipeInstructionTag tag) {
        return recipeInstructionAnalysis.isTagPresent(tag) ? recipeInstructionAnalysis : addTerm(recipeInstructionAnalysis, tag);
    }
}
