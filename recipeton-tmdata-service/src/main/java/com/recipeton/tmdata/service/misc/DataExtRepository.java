package com.recipeton.tmdata.service.misc;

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

import com.recipeton.tmdata.domain.misc.DataExt;
import com.recipeton.tmdata.domain.misc.DataExtType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.stream.Stream;

public interface DataExtRepository extends JpaRepository<DataExt, Long>, JpaSpecificationExecutor<DataExt> {

    default void getPersisted(String dbVersion, String exportDate, int release) {
        Stream.of(
                new DataExt(DataExtType.Enum.RECIPE_DB_VERSION.getId(), dbVersion),
                new DataExt(DataExtType.Enum.RECIPE_DB_EXPORT_DATE.getId(), exportDate),
                new DataExt(DataExtType.Enum.RELEASE_EXPORT.getId(), String.valueOf(release)))
                .filter(d -> !existsById(d.getDataExtTypeId()))
                .forEach(this::save);
    }
}
