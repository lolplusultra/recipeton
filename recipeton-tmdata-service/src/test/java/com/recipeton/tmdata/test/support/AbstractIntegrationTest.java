package com.recipeton.tmdata.test.support;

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
import org.junit.jupiter.api.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;

import java.nio.file.Path;

@SpringBootTest
@EnableConfigurationProperties
@ContextConfiguration(initializers = TestContextInitializer.class)
@Tag("integration")
@ActiveProfiles("test")
public class AbstractIntegrationTest implements TestFixtureTrait, AssertTrait {
    @Autowired
    protected TestFixtureService tFS;

    @Autowired
    protected ApplicationConfiguration applicationConfiguration;

    @Value("${test.root.path}")
    protected Path testRootPath;

    @Value("${test.bookExport.path}")
    protected Path testBookRootPath;
}
