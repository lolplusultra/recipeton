package com.recipeton.shared.analysis.service;

/*-
 * #%L
 * recipeton-shared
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

import com.recipeton.shared.analysis.configuration.RecipeAnalyzerConfiguration;
import com.recipeton.shared.analysis.configuration.RecipeInstructionAnalyzerConfiguration;
import com.recipeton.shared.analysis.domain.*;
import com.recipeton.shared.analysis.service.filter.RecipeInstructionAnalysisFilter;
import com.recipeton.shared.analysis.service.filter.RecipeInstructionAnalysisFilterFactory;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;

import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.recipeton.shared.analysis.domain.RecipeInstructionTag.*;

@Slf4j
@RequiredArgsConstructor
public class RecipeInstructionAnalyzer {

    public static final int SINGLE = 1;
    public static final int MAX_ALLOWED_OVERLAP = 2; // to config
    private static final double SCORE_BONUS_MAGNITUDE_OVERRIDE = 10; // To config
    private static final double SCORE_BONUS_EXACT_MATCH = 1000;

    private final RecipeLangAnalyzer recipeLangAnalyzer;
    private final RecipeMeasurementAnalyzer recipeMeasurementAnalyzer;
    private final RecipeInstructionSplitter recipeInstructionSplitter;
    private final RecipeInstructionAnalysisFilterFactory recipeInstructionAnalysisFilterFactory;
    private final List<RecipeInstructionAnalysisFilter> recipeInstructionAnalysisPreFilters;

    private final RecipeAnalyzerConfiguration configuration;

    public RecipeInstructionAnalyzer(
            RecipeLangAnalyzer recipeLangAnalyzer,
            RecipeMeasurementAnalyzer recipeMeasurementAnalyzer,
            RecipeInstructionSplitter recipeInstructionSplitter,
            RecipeInstructionAnalysisFilterFactory recipeInstructionAnalysisFilterFactory,
            RecipeAnalyzerConfiguration configuration) {
        this.recipeLangAnalyzer = recipeLangAnalyzer;
        this.recipeInstructionSplitter = recipeInstructionSplitter;
        this.recipeMeasurementAnalyzer = recipeMeasurementAnalyzer;
        this.recipeInstructionAnalysisFilterFactory = recipeInstructionAnalysisFilterFactory;

        this.recipeInstructionAnalysisPreFilters = recipeInstructionAnalysisFilterFactory.createRecipeInstructionAnalysisPreFilters();

        this.configuration = configuration;
    }

    public List<RecipeInstructionAnalysis> analyze(List<String> recipeInstructions, List<RecipeIngredientAnalysis> recipeIngredientAnalyses) {
        return analyze(recipeInstructions, recipeIngredientAnalyses, false);
    }

    public List<RecipeInstructionAnalysis> analyze(List<String> recipeInstructions, List<RecipeIngredientAnalysis> recipeIngredientAnalyses, boolean strictAnalysis) { // NOPMD Complex
        List<RecipeInstructionAnalysis> recipeInstructionAnalyses = toRecipeInstructionAnalyses(recipeInstructions);

        recipeInstructionAnalysisPreFilters.forEach(f -> recipeInstructionAnalyses.forEach(f::apply));

        // Search
        Map<String, Set<String>> ingredientAliases = resolveIngredientAliases(recipeIngredientAnalyses);
        recipeIngredientAnalyses.stream()
                .filter(i -> StringUtils.isNotBlank(i.getIngredientNotation()))
                .flatMap(i -> getIngredientTokenVariantsWithAliases(i, recipeIngredientAnalyses, recipeInstructionAnalyses, ingredientAliases).stream().map(v -> recipeInstructionAnalysisFilterFactory.createRecipeIngredientRecipeInstructionAnalysisFilter(i, v)))
                .forEach(f -> recipeInstructionAnalyses.forEach(f::apply));

        applyWeightedAliasesForWeighing(recipeIngredientAnalyses, recipeInstructionAnalyses, ingredientAliases);
        applyOrderedIngredientAliases(recipeIngredientAnalyses, recipeInstructionAnalyses, ingredientAliases);

        applyScores(recipeInstructionAnalyses);

        discardRecipeIngredientTermsByNonTop(recipeInstructionAnalyses);

        recipeInstructionAnalyses.forEach(
                ria -> {
                    List<RecipeIngredientTerm> ingredientTerms = ria.streamRecipeIngredientTerms().filter(t -> !t.isContextualMatch()).collect(Collectors.toCollection(LinkedList::new));

                    int i = 0;
                    int j = i + 1;
                    while (i < ingredientTerms.size() && j < ingredientTerms.size()) {
                        RecipeIngredientTerm termI = ingredientTerms.get(i);
                        RecipeIngredientTerm termJ = ingredientTerms.get(j);
                        if (isOverlapping(termI, termJ)) {
                            RecipeIngredientTerm termToKeep;
                            RecipeIngredientTerm termToDiscard;
                            if (termI.getTermScore() > termJ.getTermScore()) {
                                termToKeep = termI;
                                termToDiscard = termJ;
                                ingredientTerms.remove(j);
                            } else {
                                termToKeep = termJ;
                                termToDiscard = termI;
                                ingredientTerms.remove(i);
                                i = 0;
                                j = i + 1;
                            }
                            RecipeIngredientTerm alternativeTerm =
                                    ria.streamDiscardedRecipeIngredientTerms()
                                            .filter(t -> t.getIngredient().equals(termToDiscard.getIngredient()))
                                            .filter(t -> t.getTermScore() < termToDiscard.getTermScore())
                                            .filter(t -> !isOverlapping(termToKeep, t))
                                            .max(Comparator.comparing(RecipeIngredientTerm::getTermScore))
                                            .orElse(null);
                            if (alternativeTerm != null) {
                                ria.restoreTerm(alternativeTerm);
                            }
                            ria.discardTerm(termToDiscard);
                        } else {
                            j++;
                        }

                        if (j == ingredientTerms.size()) {
                            i++;
                            j = i + 1;
                        }
                    }
                });

        enforceOrderedIngredientAliases(recipeIngredientAnalyses, recipeInstructionAnalyses, ingredientAliases);

        Set<RecipeIngredientAnalysis> missingRecipeIngredientAnalysis = new HashSet<>(recipeIngredientAnalyses);
        for (RecipeIngredientAnalysis recipeIngredientAnalysis : recipeIngredientAnalyses) {
            List<Pair<RecipeInstructionAnalysis, RecipeIngredientTerm>> recipeIngredientTermByRecipeInstructionsBest = getRecipeIngredientTermByRecipeInstructionsBest(recipeIngredientAnalysis, recipeInstructionAnalyses);

            boolean ingredientFoundInAnyStep = recipeIngredientTermByRecipeInstructionsBest.stream().anyMatch(p -> p.getValue() != null);
            if (!ingredientFoundInAnyStep) {
                // try to recover single best match from discarded
                Pair<RecipeInstructionAnalysis, RecipeIngredientTerm> recoverableBest =
                        recipeInstructionAnalyses.stream()
                                .flatMap(ria -> ria.streamDiscardedRecipeIngredientTerms().filter(t -> t.getIngredient().equals(recipeIngredientAnalysis)).map(t -> Pair.of(ria, t)))
                                .max(Comparator.comparing(p -> p.getValue().getTermScore()))
                                .orElse(null);
                if (recoverableBest != null) {
                    recoverableBest.getLeft().restoreTerm(recoverableBest.getRight());

                    recipeIngredientTermByRecipeInstructionsBest = getRecipeIngredientTermByRecipeInstructionsBest(recipeIngredientAnalysis, recipeInstructionAnalyses);
                    ingredientFoundInAnyStep = true;
                }
            }

            if (!ingredientFoundInAnyStep) { // Not found at all expand criteria and try to match again
                List<String[]> preparationVariants = getIngredientPreparationTokenVariants(recipeIngredientAnalysis);
                if (preparationVariants != null) {
                    preparationVariants.stream().map(v -> recipeInstructionAnalysisFilterFactory.createRecipeIngredientRecipeInstructionAnalysisFilter(recipeIngredientAnalysis, v)).forEach(f -> recipeInstructionAnalyses.forEach(f::apply));

                    applyScores(recipeInstructionAnalyses);
                    discardRecipeIngredientTermsByNonTop(recipeInstructionAnalyses);

                    recipeIngredientTermByRecipeInstructionsBest = getRecipeIngredientTermByRecipeInstructionsBest(recipeIngredientAnalysis, recipeInstructionAnalyses);
                    ingredientFoundInAnyStep = recipeIngredientTermByRecipeInstructionsBest.stream().anyMatch(p -> p.getValue() != null);
                }
            }

            if (!ingredientFoundInAnyStep) {
                log.info("Ingredient not found in any step. Maybe referenced with generic term. ingredient={}", recipeIngredientAnalysis);
                continue;
            }

            // It is somewhere. Maybe usage is not conclusive but that is a different story
            missingRecipeIngredientAnalysis.remove(recipeIngredientAnalysis);

            // Trace!
            boolean conclusiveMatchFound = false;
            boolean weighed = false;
            boolean added = false;
            for (Pair<RecipeInstructionAnalysis, RecipeIngredientTerm> instructionWithTopIngredientMatch : recipeIngredientTermByRecipeInstructionsBest) {
                RecipeIngredientTerm recipeIngredientTerm = instructionWithTopIngredientMatch.getValue();
                if (recipeIngredientTerm == null) {
                    // Not found in step
                    continue;
                }
                RecipeInstructionAnalysis recipeInstructionAnalysis = instructionWithTopIngredientMatch.getKey();

                if (recipeInstructionAnalysis.isTagPresent(DO_WEIGH) && recipeInstructionAnalysis.isTagsAnyPresent(TAGS_LOCATION_WEIGH_INTERNAL)) { // Weigh step
                    if (recipeIngredientTerm.isPartialUse() || !weighed && !added
                            || configuration.getRecipeInstructionAnalyzerConfiguration().isAllowExplicitReweighing()
                                && recipeIngredientTerm.isLocalMagnitudeOverride()) {
                        recipeIngredientTerm.setConclusive(true);
                        recipeIngredientTerm.setTarget(RecipeIngredientTerm.Target.PREPROCESS);

                        weighed = true;

                        conclusiveMatchFound = true;
                    }
                    continue;
                }

                if (recipeInstructionAnalysis.isTagPresent(IS_INGREDIENT_ADDITION)) {
                    if (recipeIngredientTerm.isPartialUse() || !added) { // Partial use or not added before
                        recipeIngredientTerm.setConclusive(true);
                        recipeIngredientTerm.setTarget(RecipeIngredientTerm.Target.PROCESS);

                        added = true;

                        conclusiveMatchFound = true;
                    }
                    continue;
                }

                if (recipeInstructionAnalysis.isTagPresent(DO_SERVE)) {
                    if (!weighed && !added) {
                        recipeIngredientTerm.setConclusive(true);
                        recipeIngredientTerm.setTarget(RecipeIngredientTerm.Target.SERVING);

                        conclusiveMatchFound = true;
                    }
                    continue;
                }
            }

            if (!conclusiveMatchFound) {
                if (strictAnalysis) {
                    throw new IllegalStateException("Analyze found ingredient but not in any addition step. Maybe used for external preparation. ingredient=" + recipeIngredientAnalysis);
                }
                log.debug("Analyze found ingredient but not in any addition step. Maybe used for external preparation. ingredient={}", recipeIngredientAnalysis);
            }
        }

        if (!missingRecipeIngredientAnalysis.isEmpty()) {
            List<RecipeInstructionAnalysis> recipeInstructionsOfPlaceMainContainer = recipeInstructionAnalyses.stream().filter(ria -> ria.isTagPresent(IS_INGREDIENT_ADDITION)).collect(Collectors.toList());
            boolean guessUnmatched = configuration.getRecipeInstructionAnalyzerConfiguration().isGuessUnmatchedIngredients();
            if (recipeInstructionsOfPlaceMainContainer.isEmpty() && guessUnmatched) {
                log.info("No addition step found. Assuming all ingredients are accessory. Adding to step 0. count={}", recipeInstructionsOfPlaceMainContainer.size());
                // This happens in full accessory sub recipe
                missingRecipeIngredientAnalysis.forEach(ui -> recipeInstructionAnalyses.get(0).addTerm(RecipeIngredientTerm.ofMatchOnAll(ui, "__ALL_GUESSED0__")));
            } else if (recipeInstructionsOfPlaceMainContainer.size() == SINGLE && guessUnmatched) {
                RecipeInstructionAnalysis singleRecipeInstructionOfAdditionType = recipeInstructionsOfPlaceMainContainer.get(0);
                missingRecipeIngredientAnalysis.forEach(ui -> singleRecipeInstructionOfAdditionType.addTerm(RecipeIngredientTerm.ofMatchOnAll(ui, "__ALL_GUESSED1__")));
            } else {
                RecipeInstructionAnalysis addAllRemainingIngredientsInstruction = recipeInstructionsOfPlaceMainContainer.stream().filter(i -> i.isTagPresent(INGREDIENTS_ALL_REMAINING)).findFirst().orElse(null);
                if (addAllRemainingIngredientsInstruction == null) {
                    log.warn("Could not unambiguously assign missing ingredients. Leaving them unmatched. additionSteps={}", recipeInstructionsOfPlaceMainContainer.size());
                } else {
                    missingRecipeIngredientAnalysis.forEach(ui -> addAllRemainingIngredientsInstruction.addTerm(RecipeIngredientTerm.ofMatchOnAll(ui, "__ALL_GUESSED2__")));
                }
            }
        }

        //        réservé

        recipeInstructionAnalyses.stream()
                .filter(ria -> ria.isTagsAllPresent(FOCUS_MAIN, IS_INGREDIENT_ADDITION))
                .filter(ria -> ria.isTagsNonePresent(INGREDIENTS_ALL))
                .forEach(
                        ria -> {
                            List<RecipeDataTerm> unmatchedIngredientDataTerms =
                                    ria.streamTerms()
                                            .filter(t -> t instanceof RecipeDataTerm)
                                            .map(t -> (RecipeDataTerm) t)
                                            .filter(t -> t.getType().equals(RecipeDataTerm.RecipeDataTermType.INGREDIENT))
                                            .filter(t -> ria.streamRecipeIngredientTerms().noneMatch(rit -> isIngredientEstimateCovered(t, rit)))
                                            .collect(Collectors.toList());

                            unmatchedIngredientDataTerms.forEach(
                                    t -> {
                                        String text = t.getMatch().getText().trim();
                                        RecipeIngredientAnalysis ingredient = new RecipeIngredientAnalysis(text).setText(text).setIngredientNotation(recipeLangAnalyzer.toUid(text), text);
                                        RecipeIngredientTerm recipeTerm = new RecipeIngredientTerm(ingredient, t.getMatch(), true);
                                        recipeTerm.setConclusive(true); // make this optional
                                        ria.addTerm(recipeTerm);
                                    });

                            if (!unmatchedIngredientDataTerms.isEmpty() && ria.isTagsNonePresent(IS_USE_RESERVED)) {
                                ria.addTerm(new RecipeInstructionTerm(IS_INGREDIENT_POTENTIAL_MISMATCH, RecipeInstructionMatch.ofContext("isFoundIngredientsLessThanEstimated?")));
                            }
                        });

        enforceOrderedIngredientAliases(recipeIngredientAnalyses, recipeInstructionAnalyses, ingredientAliases);

        // Move this to filter (post)
        //        recipeInstructionAnalyses.stream()
        //                .filter(ria -> ria.isTagsAllPresent(LOCATION_MAIN, IS_INGREDIENT_ADDITION) && ria.isTagsAnyPresent(TAGS_DO_ADDITION)) // && ria.isTagsAnyPresent(TAGS_DO_ADDITION) probably redundant
        //                .filter(this::isIngredientCountMismatch)
        //                .forEach(ria -> ria.addTerm(new RecipeInstructionTerm(IS_INGREDIENT_POTENTIAL_MISMATCH, RecipeInstructionMatch.ofContext("isFoundIngredientsLessThanEstimated?"))));

        // ADD SANITY WARNING IF  PLACE OR ADD STEPS DO NOT CONTAIN ANY CONCLUSIVE TERMS!!!!

        return recipeInstructionAnalyses;
    }

    private boolean isIngredientEstimateCovered(RecipeDataTerm estimate, RecipeIngredientTerm matched) {
        if (!matched.isConclusive()) {
            return false;
        }
        int overlap = matched.getOverlap(estimate);
        // Öl and Ei cannot exceed the fuzzy overlap margin. The estimate can
        // also include whitespace or punctuation ("Ei," is still "Ei").
        return overlap > MAX_ALLOWED_OVERLAP || overlap > 0
                && Arrays.equals(recipeLangAnalyzer.getTokens(matched.getMatch().getText()),
                        recipeLangAnalyzer.getTokens(estimate.getMatch().getText()));
    }

    public void applyScores(List<RecipeInstructionAnalysis> recipeInstructionAnalyses) {
        recipeInstructionAnalyses.forEach(ria -> java.util.stream.Stream.concat(
                        ria.streamRecipeIngredientTerms(), ria.streamDiscardedRecipeIngredientTerms())
                .filter(t -> t.getTermScore() == null).forEach(t -> t.setTermScore(getScore(t))));
    }

    private void discardRecipeIngredientTermsByNonTop(List<RecipeInstructionAnalysis> recipeInstructionAnalyses) {
        recipeInstructionAnalyses.forEach(
                ria -> {
                    Map<RecipeIngredientAnalysis, List<RecipeIngredientTerm>> termsByIngredient = ria.streamRecipeIngredientTerms().collect(Collectors.groupingBy(RecipeIngredientTerm::getIngredient));
                    termsByIngredient.forEach(
                            (k, v) -> {
                                RecipeIngredientTerm top = v.stream().max(Comparator.comparing(RecipeIngredientTerm::getTermScore)).get();
                                v.stream().filter(t -> !top.equals(t)).forEach(ria::discardTerm);
                            });
                });
    }

    private String getIngredientBestMatchText(RecipeIngredientAnalysis recipeIngredientAnalysis) {
        int notationIndex = StringUtils.indexOf(recipeIngredientAnalysis.getText(), recipeIngredientAnalysis.getIngredientNotation());
        return recipeIngredientAnalysis.getText().substring(0, notationIndex + recipeIngredientAnalysis.getIngredientNotation().length());
    }

    public List<String[]> getIngredientPreparationTokenVariants(RecipeIngredientAnalysis recipeIngredientAnalysis) {
        String preparationText = recipeIngredientAnalysis.getPreparation();
        if (preparationText == null) {
            return null;
        }

        String[] tokens = recipeLangAnalyzer.getTokens(preparationText, configuration.getRecipeIngredientAnalyzerConfiguration().getIngredientPreparationTokens());
        List<String[]> variants = new ArrayList<>();
        getIngredientTokenVariants(variants, tokens);
        return variants;
    }

    private Map<String, Set<String>> resolveIngredientAliases(List<RecipeIngredientAnalysis> ingredients) {
        Map<String, Set<String>> configured = configuration.getRecipeInstructionAnalyzerConfiguration().getIngredientAliases();
        Map<String, Set<String>> resolved = new HashMap<>(configured);
        for (RecipeIngredientAnalysis ingredient : ingredients) {
            if (StringUtils.isBlank(ingredient.getIngredientNotation())) {
                continue;
            }
            String notation = ingredient.getIngredientNotation().toLowerCase(Locale.ROOT);
            List<String> tokens = Arrays.asList(recipeLangAnalyzer.getTokens(notation));
            Set<String> inherited = new HashSet<>();
            configured.forEach((base, aliases) -> {
                if (containsTokenSequence(tokens, recipeLangAnalyzer.getTokens(base))) {
                    inherited.addAll(aliases);
                    if (!notation.equals(base)) inherited.add(base);
                }
            });
            inherited.addAll(configuration.getRecipeInstructionAnalyzerConfiguration().getIngredientPreparationAliases().apply(ingredient));
            if (!inherited.isEmpty()) {
                resolved.put(notation, inherited);
            }
        }
        return resolved;
    }

    private void applyWeightedAliasesForWeighing(List<RecipeIngredientAnalysis> ingredients,
            List<RecipeInstructionAnalysis> instructions, Map<String, Set<String>> aliases) {
        var config = configuration.getRecipeInstructionAnalyzerConfiguration();
        if (!config.isPreferWeightedAliasesForWeighing()) {
            return;
        }
        Set<String> names = aliases.values().stream().flatMap(Set::stream).collect(Collectors.toSet());
        ingredients.stream().map(RecipeIngredientAnalysis::getIngredientNotation)
                .filter(StringUtils::isNotBlank).map(name -> name.toLowerCase(Locale.ROOT)).forEach(names::add);
        for (String alias : names) {
            String[] tokens = recipeLangAnalyzer.getTokens(alias);
            if (tokens.length == 0) continue;
            List<RecipeIngredientAnalysis> weighted = ingredients.stream()
                    .filter(ingredient -> ingredient.isWeighted() && ingredient.getMagnitudeFromValue() != null)
                    .filter(ingredient -> StringUtils.isNotBlank(ingredient.getIngredientNotation()))
                    .filter(ingredient -> config.getIngredientAliasAllowed().test(ingredient, alias))
                    .filter(ingredient -> containsTokenSequence(Arrays.asList(recipeLangAnalyzer.getTokens(ingredient.getIngredientNotation())), tokens)
                            || aliases.getOrDefault(ingredient.getIngredientNotation().toLowerCase(Locale.ROOT), Set.of()).contains(alias))
                    .toList();
            if (weighted.size() != 1) {
                continue; // Two gram-denominated oils must remain ambiguous.
            }
            RecipeIngredientAnalysis assigned = weighted.get(0);
            for (var instruction : instructions) {
                if (!instruction.isTagPresent(DO_WEIGH) || !containsTokenSequence(instruction.getTokenization().getTokens(), tokens)) {
                    continue;
                }
                if (config.getWeighingAliasExclusionPattern() != null
                        && config.getWeighingAliasExclusionPattern().matcher(instruction.getText()).find()) {
                    continue; // Explicit quantities/units take precedence over a unitless alias heuristic.
                }
                recipeInstructionAnalysisFilterFactory.createRecipeIngredientRecipeInstructionAnalysisFilter(assigned, tokens).apply(instruction);
                instruction.streamRecipeIngredientTerms()
                        .filter(term -> !term.getIngredient().isWeighted())
                        .filter(term -> Arrays.equals(recipeLangAnalyzer.getTokens(term.getMatch().getText()), tokens))
                        // This is an incompatible unit, not a fuzzy alternative
                        // that the later missing-ingredient recovery may restore.
                        .toList().forEach(term -> instruction.getTerms().remove(term));
            }
        }
    }

    private List<String[]> getIngredientTokenVariantsWithAliases(
            RecipeIngredientAnalysis ingredient,
            List<RecipeIngredientAnalysis> ingredients,
            List<RecipeInstructionAnalysis> instructions,
            Map<String, Set<String>> aliases) {
        List<String[]> variants = getIngredientStandardTokenVariants(ingredient);
        RecipeInstructionAnalyzerConfiguration instructionConfiguration = configuration.getRecipeInstructionAnalyzerConfiguration();
        String ingredientNotation = ingredient.getIngredientNotation().toLowerCase(Locale.ROOT);
        Map<String, Set<String>> blockersByVariant = instructionConfiguration.getIngredientStandardVariantBlockers()
                .getOrDefault(ingredientNotation, Collections.emptyMap());
        blockersByVariant.forEach((variant, blockers) -> {
            boolean blockerPresent = ingredients.stream()
                    .filter(other -> other != ingredient)
                    .map(other -> other.getIngredientNotation().toLowerCase(Locale.ROOT))
                    .anyMatch(notation -> blockers.contains(notation)
                            || aliases.getOrDefault(notation, Collections.emptySet()).stream().anyMatch(blockers::contains));
            if (blockerPresent) {
                String[] blockedTokens = recipeLangAnalyzer.getTokens(variant);
                variants.removeIf(tokens -> Arrays.equals(tokens, blockedTokens));
            }
        });
        for (String alias : aliases.getOrDefault(ingredientNotation, Collections.emptySet())) {
            if (!configuration.getRecipeInstructionAnalyzerConfiguration().getIngredientAliasAllowed().test(ingredient, alias)) {
                continue;
            }
            long candidates = ingredients.stream().filter(other -> {
                String notation = other.getIngredientNotation().toLowerCase(Locale.ROOT);
                return notation.contains(alias) || aliases.getOrDefault(notation, Collections.emptySet()).contains(alias);
            }).count();
            // Never guess which oil/garlic/etc. was intended when several fit.
            boolean singleInstructionBulkMatch = instructionConfiguration.getIngredientAliasesMatchAllWhenSingleInstruction().contains(alias)
                    && countInstructionsContaining(instructions, alias) == 1;
            if (candidates == 1 || singleInstructionBulkMatch) {
                String[] tokens = recipeLangAnalyzer.getTokens(alias);
                if (tokens.length > 0) {
                    variants.add(tokens);
                }
            }
        }
        instructionConfiguration.getIngredientEquivalentGroups().stream()
                .filter(group -> group.contains(ingredientNotation))
                // Equivalent names are fallback references, not competitors
                // for an ingredient explicitly named in the instructions.
                .filter(group -> countInstructionsContaining(instructions, ingredientNotation) == 0)
                .filter(group -> ingredients.stream()
                                .filter(other -> belongsToEquivalentGroup(other, group))
                                .count()
                        == 1)
                .flatMap(Collection::stream)
                .filter(equivalent -> !equivalent.equals(ingredientNotation))
                .map(recipeLangAnalyzer::getTokens)
                .filter(tokens -> tokens.length > 0)
                .forEach(variants::add);
        return variants;
    }

    private boolean belongsToEquivalentGroup(RecipeIngredientAnalysis ingredient, Set<String> group) {
        List<String> tokens = Arrays.asList(recipeLangAnalyzer.getTokens(ingredient.getIngredientNotation().replace('-', ' ')));
        return group.stream().anyMatch(name -> {
            String[] search = recipeLangAnalyzer.getTokens(name);
            return containsTokenSequence(tokens, search) || search.length == 1 && search[0].length() >= 5
                    && tokens.stream().anyMatch(token -> token.startsWith(search[0]));
        });
    }

    private Set<String> orderedIngredientNames(List<RecipeIngredientAnalysis> ingredients) {
        Set<String> names = new HashSet<>(configuration.getRecipeInstructionAnalyzerConfiguration().getIngredientAliasesMatchInOrder());
        if (!configuration.getRecipeInstructionAnalyzerConfiguration().isMatchRepeatedIngredientNamesInOrder()) {
            return names;
        }
        Map<String, Long> counts = ingredients.stream()
                .filter(ingredient -> StringUtils.isNotBlank(ingredient.getIngredientNotation())).collect(Collectors.groupingBy(
                ingredient -> ingredient.getIngredientNotation().toLowerCase(Locale.ROOT), Collectors.counting()));
        counts.forEach((name, count) -> {
            if (count > 1) {
                names.add(name);
            }
        });
        return names;
    }

    private boolean hasConflictingOrderedAmounts(List<RecipeIngredientAnalysis> candidates, List<RecipeInstructionAnalysis> instructions) {
        for (int index = 0; index < candidates.size(); index++) {
            RecipeIngredientAnalysis assigned = candidates.get(index);
            if (instructions.get(index).isTagPresent(DO_WEIGH) && !assigned.isWeighted()
                    && instructions.get(index).streamRecipeIngredientTerms()
                        .anyMatch(term -> term.getIngredient().isWeighted()
                                && candidates.stream().anyMatch(candidate -> candidate == term.getIngredient()))) {
                return true;
            }
            if (instructions.get(index).streamRecipeIngredientTerms()
                    .filter(term -> term.getIngredient() == assigned && term.isLocalMagnitudeOverride())
                    .anyMatch(term -> assigned.getMagnitudeFromValue() == null
                            || term.getLocalMagnitudeFromValue().compareTo(assigned.getMagnitudeFromValue()) != 0)) {
                return true;
            }
        }
        return false;
    }

    private long countInstructionsContaining(List<RecipeInstructionAnalysis> instructions, String text) {
        String[] searchTokens = recipeLangAnalyzer.getTokens(text);
        if (searchTokens.length == 0) {
            return 0;
        }
        return instructions.stream()
                .map(RecipeInstructionAnalysis::getTokenization)
                .map(RecipeInstructionTokenization::getTokens)
                .filter(tokens -> containsTokenSequence(tokens, searchTokens))
                .count();
    }

    private void applyOrderedIngredientAliases(
            List<RecipeIngredientAnalysis> ingredients,
            List<RecipeInstructionAnalysis> instructions,
            Map<String, Set<String>> aliases) {
        for (String alias : orderedIngredientNames(ingredients)) {
            List<RecipeIngredientAnalysis> candidates = ingredients.stream()
                    .filter(ingredient -> {
                        String notation = ingredient.getIngredientNotation().toLowerCase(Locale.ROOT);
                        return notation.equals(alias) || aliases.getOrDefault(notation, Collections.emptySet()).contains(alias);
                    })
                    .collect(Collectors.toList());
            String[] aliasTokens = recipeLangAnalyzer.getTokens(alias);
            List<RecipeInstructionAnalysis> matchingInstructions = instructions.stream()
                    .filter(instruction -> containsTokenSequence(instruction.getTokenization().getTokens(), aliasTokens))
                    .collect(Collectors.toList());
            if (candidates.size() <= 1 || candidates.size() != matchingInstructions.size()
                    || hasConflictingOrderedAmounts(candidates, matchingInstructions)) {
                continue;
            }
            for (int index = 0; index < candidates.size(); index++) {
                RecipeIngredientAnalysis assigned = candidates.get(index);
                RecipeInstructionAnalysis instruction = matchingInstructions.get(index);
                recipeInstructionAnalysisFilterFactory
                        .createRecipeIngredientRecipeInstructionAnalysisFilter(assigned, aliasTokens)
                        .apply(instruction);
                List<RecipeIngredientTerm> misassignedTerms = instruction.streamRecipeIngredientTerms()
                        .filter(term -> candidates.stream().anyMatch(candidate -> candidate == term.getIngredient()))
                        .filter(term -> term.getIngredient() != assigned)
                        .collect(Collectors.toList());
                misassignedTerms.forEach(instruction::discardTerm);
            }
        }
    }

    private void enforceOrderedIngredientAliases(
            List<RecipeIngredientAnalysis> ingredients,
            List<RecipeInstructionAnalysis> instructions,
            Map<String, Set<String>> aliases) {
        for (String alias : orderedIngredientNames(ingredients)) {
            List<RecipeIngredientAnalysis> candidates = ingredients.stream()
                    .filter(ingredient -> {
                        String notation = ingredient.getIngredientNotation().toLowerCase(Locale.ROOT);
                        return notation.equals(alias) || aliases.getOrDefault(notation, Collections.emptySet()).contains(alias);
                    })
                    .collect(Collectors.toList());
            String[] aliasTokens = recipeLangAnalyzer.getTokens(alias);
            List<RecipeInstructionAnalysis> matchingInstructions = instructions.stream()
                    .filter(instruction -> containsTokenSequence(instruction.getTokenization().getTokens(), aliasTokens))
                    .collect(Collectors.toList());
            if (candidates.size() <= 1 || candidates.size() != matchingInstructions.size()
                    || hasConflictingOrderedAmounts(candidates, matchingInstructions)) {
                continue;
            }
            for (int index = 0; index < candidates.size(); index++) {
                RecipeIngredientAnalysis assigned = candidates.get(index);
                RecipeInstructionAnalysis instruction = matchingInstructions.get(index);
                List<RecipeIngredientTerm> misassignedTerms = instruction.streamRecipeIngredientTerms()
                        .filter(term -> candidates.stream().anyMatch(candidate -> candidate == term.getIngredient())
                                || term.getIngredient().getIngredientNotation().equalsIgnoreCase(alias))
                        .filter(term -> term.getIngredient() != assigned)
                        .collect(Collectors.toList());
                misassignedTerms.forEach(instruction::discardTerm);

                boolean assignedActive = instruction.streamRecipeIngredientTerms()
                        .anyMatch(term -> term.getIngredient() == assigned);
                if (!assignedActive) {
                    instruction.streamDiscardedRecipeIngredientTerms()
                            .filter(term -> term.getIngredient() == assigned)
                            .max(Comparator.comparing(RecipeIngredientTerm::getTermScore))
                            .ifPresent(instruction::restoreTerm);
                }
            }
        }
    }

    private boolean containsTokenSequence(List<String> tokens, String[] searchTokens) {
        for (int start = 0; start <= tokens.size() - searchTokens.length; start++) {
            boolean matches = true;
            for (int offset = 0; offset < searchTokens.length; offset++) {
                if (!tokens.get(start + offset).equals(searchTokens[offset])) {
                    matches = false;
                    break;
                }
            }
            if (matches) {
                return true;
            }
        }
        return false;
    }

    public List<String[]> getIngredientStandardTokenVariants(RecipeIngredientAnalysis recipeIngredientAnalysis) {
        List<String[]> variants = new ArrayList<>();

        String bestMatch = getIngredientBestMatchText(recipeIngredientAnalysis);
        //        En filtro descarta si seccion contiene coma o separadores y

        if (!bestMatch.equals(recipeIngredientAnalysis.getIngredientNotation())) {
            Pattern pattern = configuration.getRecipeInstructionAnalyzerConfiguration().getRecipeInstructionIngredientSeparatorPattern();
            if (pattern == null || !pattern.matcher(bestMatch).find()) {
                String[] superMatchTokens = recipeLangAnalyzer.getTokens(bestMatch);
                variants.add(superMatchTokens);
            }
        }

        String[] ingredientNotationTokens = recipeLangAnalyzer.getTokens(recipeIngredientAnalysis.getIngredientNotation());
        getIngredientTokenVariants(variants, ingredientNotationTokens);

        RecipeIngredientAnalysis alternative = recipeIngredientAnalysis.getAlternative();
        if (alternative != null) {
            String[] tokens = recipeLangAnalyzer.getTokens(alternative.getIngredientNotation());
            getIngredientTokenVariants(variants, tokens);
        }
        return variants;
    }

    private void getIngredientTokenVariants(List<String[]> variants, String... ingredientNotationTokens) {
        int first = 0;
        int last = ingredientNotationTokens.length;
        for (int i = first; i < last; i++) {
            for (int j = last; j > i; j--) {
                variants.add(Arrays.copyOfRange(ingredientNotationTokens, i, j));
            }
        }
    }

    public Optional<RecipeIngredientTerm> getRecipeIngredientTermByRecipeInstructionBest(RecipeInstructionAnalysis recipeInstructionAnalysis, RecipeIngredientAnalysis recipeIngredientAnalysis) {
        return recipeInstructionAnalysis.streamRecipeIngredientTerms().filter(t -> t.getIngredient().equals(recipeIngredientAnalysis)).max(Comparator.comparing(RecipeIngredientTerm::getTermScore));
    }

    private List<Pair<RecipeInstructionAnalysis, RecipeIngredientTerm>> getRecipeIngredientTermByRecipeInstructionsBest(RecipeIngredientAnalysis recipeIngredientAnalysis, List<RecipeInstructionAnalysis> recipeInstructionAnalyses) {
        return recipeInstructionAnalyses.stream().map(ria -> Pair.of(ria, getRecipeIngredientTermByRecipeInstructionBest(ria, recipeIngredientAnalysis).orElse(null))).collect(Collectors.toList());
    }

    // better use function if need to change
    private double getScore(RecipeIngredientTerm recipeIngredientTerm) {
        String ingredientBestMatch = getIngredientBestMatchText(recipeIngredientTerm.getIngredient());
        String matchText = recipeIngredientTerm.getMatch().getText();
        double balance = (double) matchText.length() / ingredientBestMatch.length();
        double score = recipeIngredientTerm.getMatch().getScore() * balance;
        // An exact token match beats a longer fuzzy/equivalent candidate.
        // Otherwise an amount-dependent length score can attach Eigelb to
        // Weißwein or Orangeat to Orangensaft and then invent the real name.
        if (configuration.getRecipeInstructionAnalyzerConfiguration().isPreferExactIngredientMatches()
                && recipeIngredientTerm.getMatch().getScore() == RecipeInstructionMatch.SCORE_MAX) {
            score += SCORE_BONUS_EXACT_MATCH;
        }
        if (recipeIngredientTerm.isLocalMagnitudeOverride()) { // better match
            score += SCORE_BONUS_MAGNITUDE_OVERRIDE;
        }
        log.trace("score {} ({},{})({})", score, ingredientBestMatch, matchText, recipeIngredientTerm.getMatch().getQuery());
        return score;
    }

    public List<RecipeTerm> getTermsByConclusiveAndSortedByTypeAndOffset(RecipeInstructionAnalysis recipeInstructionAnalysis) {
        // REMOVE ORDER and calculate here based on types, conclusive and match position
        return recipeInstructionAnalysis.getTerms().stream()
                .filter(RecipeTerm::isConclusive)
                .sorted(
                        (o1, o2) -> {
                            if (o1 instanceof RecipeInstructionTerm && !(o2 instanceof RecipeInstructionTerm)) {
                                return -1;
                            }
                            if (o2 instanceof RecipeInstructionTerm && !(o1 instanceof RecipeInstructionTerm)) {
                                return 1;
                            }
                            if (o1 instanceof RecipeToolComposedActionTerm && !(o2 instanceof RecipeToolComposedActionTerm)) {
                                return -1;
                            }
                            if (o2 instanceof RecipeToolComposedActionTerm && !(o1 instanceof RecipeToolComposedActionTerm)) {
                                return 1;
                            }
                            return o1.getOffset() - o2.getOffset();
                        })
                .collect(Collectors.toList());
    }

    public String getTextAsHumanReadable(RecipeInstructionAnalysis recipeInstructionAnalysis) {
        return recipeLangAnalyzer.formatHumanReadable(recipeInstructionAnalysis.getText());
    }

    private boolean isOverlapping(RecipeIngredientTerm term2, RecipeIngredientTerm term1) {
        if (term1.isContextualMatch() || term2.isContextualMatch()) {
            return false;
        }
        int overlap = term1.getOverlap(term2);
        return overlap > MAX_ALLOWED_OVERLAP;
    }

    private List<RecipeInstructionAnalysis> toRecipeInstructionAnalyses(List<String> recipeInstructions) {
        List<RecipeInstructionAnalysis> collect =
                recipeInstructions.stream()
                        .map(recipeLangAnalyzer::normalizeText)
                        .map(recipeMeasurementAnalyzer::formatRecipeMeasurementUnits)
                        .map(s -> configuration.getRecipeInstructionAnalyzerConfiguration().getPreprocessor().apply(s))
                        .flatMap(s -> recipeInstructionSplitter.splitInstruction(s).stream())
                        .filter(StringUtils::isNotBlank)
                        .map(String::trim)
                        .map(recipeLangAnalyzer::getTokenization)
                        .filter(t -> !t.isEmpty()) // Instruction without tokens is just made of stop words
                        .map(RecipeInstructionAnalysis::new)
                        .collect(Collectors.toList());

        for (int i = 0; i < collect.size(); i++) {
            RecipeInstructionAnalysis recipeInstructionAnalysis = collect.get(i);
            if (i > 0) {
                recipeInstructionAnalysis.setPrev(collect.get(i - 1));
            }
            if (i < collect.size() - 1) {
                recipeInstructionAnalysis.setNext(collect.get(i + 1));
            }
        }

        return collect;
    }
}

// Idea??
//    /**
//     * Call like this. Will make everything fit and this is not what I need
//     *             List<RecipeIngredientTerm> ingredientTerms = ria.streamRecipeIngredientTerms()
//     *                     .filter(t -> !t.isContextualMatch())
//     *                     .sorted(Comparator.comparing(t -> t.getMatch().getOffset()))
//     *                     .collect(Collectors.toCollection(LinkedList::new));
//     *
//     *             Collection<RecipeIngredientTerm> bestSolution = best(ingredientTerms, new HashSet<>());
//     * @param ingredientTerms
//     * @param usedBefore
//     * @return
//     */
//    private Collection<RecipeIngredientTerm> best(List<RecipeIngredientTerm> ingredientTerms, Set<RecipeIngredientTerm> usedBefore) {
//        if (ingredientTerms.isEmpty()) {
//            return usedBefore;
//        }
//        RecipeIngredientTerm recipeIngredientTerm = ingredientTerms.get(0);
//        if (usedBefore.stream().anyMatch(t -> t.getIngredient().equals(recipeIngredientTerm.getIngredient()) || isOverlapping(t, recipeIngredientTerm))) {
//            return usedBefore;
//        }
//
//        Collection<RecipeIngredientTerm> bestSolution = Collections.emptyList();
//        double bestScore = 0;
//
//        for (int i = 1; i < ingredientTerms.size(); i++) {
//            List<RecipeIngredientTerm> remainder = ingredientTerms.subList(i, ingredientTerms.size());
//
//            Collection<RecipeIngredientTerm> solutionA = best(remainder, new HashSet<>());
//            double solutionAScore = solutionA.stream().mapToDouble(RecipeIngredientTerm::getTermScore).sum();
//            if (solutionA.size() > bestSolution.size() || (solutionA.size() == bestSolution.size() && solutionAScore > bestScore)) {
//                bestSolution = solutionA;
//                bestScore = solutionAScore;
//            }
//
//            Set<RecipeIngredientTerm> used = new HashSet<>(usedBefore);
//            used.add(recipeIngredientTerm);
//            Collection<RecipeIngredientTerm> solutionB = best(remainder, used);
//            double solutionBScore = solutionB.stream().mapToDouble(RecipeIngredientTerm::getTermScore).sum();
//            if (solutionB.size() > bestSolution.size() || (solutionB.size() == bestSolution.size() && solutionBScore > bestScore)) {
//                bestSolution = solutionB;
//                bestScore = solutionBScore;
//            }
//        }
//        return bestSolution;
//    }
