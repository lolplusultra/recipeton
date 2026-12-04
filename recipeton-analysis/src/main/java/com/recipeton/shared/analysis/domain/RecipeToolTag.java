package com.recipeton.shared.analysis.domain;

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

import lombok.ToString;

@ToString(includeFieldNames = false)
public class RecipeToolTag implements RecipeTag {

    public static final RecipeToolTag TOOL_MAIN = new RecipeToolTag("TOOL_MAIN");
    public static final RecipeToolTag TOOL_INTERNAL = new RecipeToolTag("TOOL_INTERNAL");
    public static final RecipeToolTag TOOL_EXTERNAL = new RecipeToolTag("TOOL_EXTERNAL");

    private final String value;

    RecipeToolTag(String value) {
        this.value = value;
    }

    @Override
    public String getValue() {
        return value;
    }
}
