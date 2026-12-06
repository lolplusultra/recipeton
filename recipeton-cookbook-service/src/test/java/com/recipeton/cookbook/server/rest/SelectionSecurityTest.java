package com.recipeton.cookbook.server.rest;

import com.recipeton.cookbook.config.WebSecurityConfiguration;
import com.recipeton.cookbook.service.SelectionService;
import com.recipeton.cookbook.service.RezeptweltImportService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.ArgumentMatchers.anyBoolean;

@WebMvcTest({SelectionController.class, RecipeImportController.class})
@Import(WebSecurityConfiguration.class)
@TestPropertySource(properties = {"recipeton.server.security.enabled=true", "recipeton.server.security.username=test-admin", "recipeton.server.security.password=test-password", "server.httpsRequired=false"})
class SelectionSecurityTest {
    @Autowired MockMvc mvc;
    @MockBean SelectionService selection;
    @MockBean RezeptweltImportService imports;

    @Test void updateRequiresUserRoleAndCsrf() throws Exception {
        mvc.perform(post("/api/selection/update").with(csrf()).contentType("application/json").content("{\"confirmIdle\":true}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/selection/update").with(user("test-admin").roles("USER")).contentType("application/json").content("{\"confirmIdle\":true}"))
                .andExpect(status().isForbidden());
        verify(selection, never()).startUpdate(anyBoolean());
        mvc.perform(post("/api/selection/update").with(user("test-admin").roles("USER")).with(csrf()).contentType("application/json").content("{\"confirmIdle\":true}"))
                .andExpect(status().isAccepted());
        verify(selection).startUpdate(true);
    }

    @Test void recipeEditorWritesRequireRoleAndCsrf() throws Exception {
        String path = "/api/selection/recipes/r1/editor";
        mvc.perform(put(path).with(csrf()).contentType("application/json").content("{}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(put(path).with(user("test-admin").roles("USER")).contentType("application/json").content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(post(path + "/reset").with(user("test-admin").roles("USER")).contentType("application/json").content("{\"version\":\"v1\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post(path + "/preview").with(user("test-admin").roles("OTHER")).with(csrf()).contentType("application/json").content("{}"))
                .andExpect(status().isForbidden());
    }

    @Test void selectionWritesRequireCsrfAndExplicitBoolean() throws Exception {
        mvc.perform(put("/api/selection/recipes/r1").with(user("test-admin").roles("USER")).contentType("application/json").content("{\"selected\":true}"))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/selection/recipes/r1").with(user("test-admin").roles("USER")).with(csrf()).contentType("application/json").content("{}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/selection/recipes/r1").with(user("test-admin").roles("USER")).with(csrf()).contentType("application/json").content("{\"selected\":true}"))
                .andExpect(status().isOk());
        verify(selection).select("r1", true);
    }

    @Test void weeklyPlanningRequiresUserRoleCsrfAndExplicitBoolean() throws Exception {
        String path = "/api/selection/week/r1";
        mvc.perform(put(path).with(csrf()).contentType("application/json").content("{\"selected\":true}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(put(path).with(user("test-admin").roles("USER")).contentType("application/json").content("{\"selected\":true}"))
                .andExpect(status().isForbidden());
        mvc.perform(put(path).with(user("test-admin").roles("OTHER")).with(csrf()).contentType("application/json").content("{\"selected\":true}"))
                .andExpect(status().isForbidden());
        mvc.perform(put(path).with(user("test-admin").roles("USER")).with(csrf()).contentType("application/json").content("{}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put(path).with(user("test-admin").roles("USER")).with(csrf()).contentType("application/json").content("{\"selected\":true}"))
                .andExpect(status().isOk());
        verify(selection).week("r1", true);
    }

    @Test void importAndFavoritesRequireUserAndCsrf() throws Exception {
        mvc.perform(post("/api/import/rezeptwelt").with(csrf()).contentType("application/json").content("{\"url\":\"https://www.rezeptwelt.de/test\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/import/rezeptwelt").with(user("test-admin").roles("USER")).contentType("application/json").content("{\"url\":\"https://www.rezeptwelt.de/test\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/import/rezeptwelt").with(user("test-admin").roles("USER")).with(csrf()).contentType("application/json").content("{\"url\":\"\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/selection/favorites/r1").with(user("test-admin").roles("USER")).contentType("application/json").content("{\"selected\":true}"))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/selection/favorites/r1").with(user("test-admin").roles("USER")).with(csrf()).contentType("application/json").content("{\"selected\":true}"))
                .andExpect(status().isOk());
        verify(selection).favorite("r1", true);
    }
}
