package com.recipeton.tmdata.service.control;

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

import com.recipeton.tmdata.domain.control.TmControlProgramSoftBlendingSpeedRangeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

public interface TmControlProgramSoftBlendingSpeedRangeTypeRepository extends JpaRepository<TmControlProgramSoftBlendingSpeedRangeType, Long>, JpaSpecificationExecutor<TmControlProgramSoftBlendingSpeedRangeType> {

    default TmControlProgramSoftBlendingSpeedRangeType getOne(TmControlProgramSoftBlendingSpeedRangeType.Enum value) {
        return getOne(value.getId());
    }

}
