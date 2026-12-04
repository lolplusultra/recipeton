package com.recipeton.tmdata.config;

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

import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Configuration;

//import net.sf.ehcache.event.CacheEventListenerAdapter;

@Slf4j
@Configuration
@EnableCaching
public class CacheConfiguration {

//    @Bean
//    public EhCacheManagerFactoryBean ehCacheManagerFactoryBean() {
//
//        EhCacheManagerFactoryBean cacheManagerFactoryBean = new EhCacheManagerFactoryBean();
//        cacheManagerFactoryBean.setConfigLocation(new ClassPathResource("ehcache2.xml"));
//        cacheManagerFactoryBean.setShared(true);
//
//        return cacheManagerFactoryBean;
//    }
//
//    public class CacheEventLogger extends CacheEventListenerAdapter {
//
//    }
}
