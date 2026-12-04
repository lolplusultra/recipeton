package com.recipeton.tmdata.service;

import com.recipeton.tmdata.config.ApplicationConfiguration;
import com.recipeton.tmdata.service.recipe.RecipeImportBulkService;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.junit.jupiter.api.extension.ExtendWith;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class StartupOrchestratorServiceTest {
    @Mock ApplicationConfiguration config;
    @Mock RecipeImportBulkService imports;
    @InjectMocks StartupOrchestratorService startup;

    @Test void cacheReuseStillImportsButDoesNotReinitializeDefaultTables() throws Exception {
        when(config.isReuseInitializedDatabase()).thenReturn(true);
        when(config.isImportOnStart()).thenReturn(true);
        when(config.isCloseAfterImport()).thenReturn(true);
        startup.doStartup();
        verify(imports).doDataInitialize();
        verify(imports).doImport();
        verify(imports, never()).startDirectoryWatch();
        // Other initialization dependencies are intentionally null: touching
        // them would fail this test rather than silently repeat the slow phase.
    }

    @Test void disablingInitializationKeepsItsExistingMeaning() throws Exception {
        when(config.isDataDefaultAutocreateDisabled()).thenReturn(true);
        startup.doStartup();
        verifyNoInteractions(imports);
    }

    @Test void defaultConfigurationDoesNotAssumeAPreinitializedDatabase() {
        assertThat(new ApplicationConfiguration().isReuseInitializedDatabase()).isFalse();
    }
}
