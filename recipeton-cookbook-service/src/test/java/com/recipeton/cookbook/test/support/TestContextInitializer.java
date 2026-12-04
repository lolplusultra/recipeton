package com.recipeton.cookbook.test.support;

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

import com.recipeton.shared.util.MapUtil;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.FileUtils;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.test.context.support.TestPropertySourceUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

@Slf4j
public class TestContextInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    @Override
    @SneakyThrows
    public void initialize(ConfigurableApplicationContext configurableApplicationContext) {
        Path tempDirectoryPath = Files.createTempDirectory("recipeton-test");

        configurableApplicationContext.addApplicationListener(
                (ApplicationListener<ContextClosedEvent>)
                        event -> {
                            log.debug("contextClosed");
                            try {
                                FileUtils.deleteDirectory(tempDirectoryPath.toFile());
                            } catch (IOException e) {
                                log.error("failed trying to cleanup directory. path={}", tempDirectoryPath, e);
                            }
                        });

        Map<String, String> propertiesMap = MapUtil.toMap("test.root.path", tempDirectoryPath.toUri().toString());

        String[] inlinedProperties = propertiesMap.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue().replace('\\', '/')).toArray(String[]::new);
        TestPropertySourceUtils.addInlinedPropertiesToEnvironment(configurableApplicationContext, inlinedProperties);
    }
}
