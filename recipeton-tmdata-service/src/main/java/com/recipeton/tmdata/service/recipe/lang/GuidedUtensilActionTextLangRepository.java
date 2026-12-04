package com.recipeton.tmdata.service.recipe.lang;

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

import com.recipeton.tmdata.domain.misc.Locale;
import com.recipeton.tmdata.domain.recipe.lang.GuidedUtensilActionTextLang;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.QueryHints;

import javax.persistence.QueryHint;
import java.util.List;
import java.util.Optional;

import static org.hibernate.jpa.QueryHints.HINT_CACHEABLE;

public interface GuidedUtensilActionTextLangRepository extends JpaRepository<GuidedUtensilActionTextLang, GuidedUtensilActionTextLang.ID>, JpaSpecificationExecutor<GuidedUtensilActionTextLang> {

    @QueryHints(@QueryHint(name = HINT_CACHEABLE, value = "true"))
    List<GuidedUtensilActionTextLang> findByTextAndLocale(String text, Locale locale);

    @QueryHints(@QueryHint(name = HINT_CACHEABLE, value = "true"))
    Optional<GuidedUtensilActionTextLang> findFirstByTextAndLocale(String text, Locale locale);
}
