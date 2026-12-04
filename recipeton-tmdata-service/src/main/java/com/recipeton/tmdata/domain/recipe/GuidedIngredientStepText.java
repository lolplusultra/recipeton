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

import com.recipeton.tmdata.config.ApplicationConfiguration;
import com.recipeton.tmdata.domain.Localized;
import com.recipeton.tmdata.domain.recipe.lang.GuidedIngredientStepTextLang;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.ToString;
import lombok.experimental.Accessors;
import org.hibernate.annotations.CacheConcurrencyStrategy;

import javax.persistence.*;
import java.io.Serializable;
import java.util.Collection;

import static com.recipeton.shared.util.StreamUtil.toStream;

/**
 * Generic or more detailed texts for ingredient operations.
 * Add, Place, Weight on scale, Weight on top of Varoma ....
 * <p>
 * Most used are type 1,2 and predefined (add, place)
 * <p>
 * Non predefinied are for recipe specific indication message
 */
@Entity
@Table(name = "guidedIngredientStepText")
@Cacheable
@org.hibernate.annotations.Cache(usage = CacheConcurrencyStrategy.NONSTRICT_READ_WRITE)
@Data
@Accessors(chain = true)
@ToString(onlyExplicitlyIncluded = true)
public class GuidedIngredientStepText implements Localized, Serializable {

    private static final long serialVersionUID = 1L;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false)
    private Long id;

    @ManyToOne
    @JoinColumn(name = "guidedIngredientStepTextAttribute_id", nullable = false)
    private GuidedIngredientStepTextAttribute attribute;

    @Column(name = "isPredefined", nullable = false)
    private boolean predefined;

    @EqualsAndHashCode.Exclude
    @OneToMany(mappedBy = "guidedIngredientStepText", cascade = CascadeType.ALL, orphanRemoval = true)
    @ToString.Include
    private Collection<GuidedIngredientStepTextLang> langs;

    @PrePersist
    public void prePersist() {
        toStream(langs).filter(n -> n.getGuidedIngredientStepText() == null).forEach(n -> n.setGuidedIngredientStepText(this));
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        GuidedIngredientStepText other = (GuidedIngredientStepText) o;

        return id != null && id.equals(other.id);
    }

    @Override
    public int hashCode() {
        return ApplicationConfiguration.ENTITY_HC;
    }
}
