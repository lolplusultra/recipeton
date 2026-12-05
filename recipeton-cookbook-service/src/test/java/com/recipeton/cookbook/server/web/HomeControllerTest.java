package com.recipeton.cookbook.server.web;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class HomeControllerTest {
    @Test void manifestIsServedAsJsonAndRevalidatedRatherThanCachedIndefinitely() {
        var response = new HomeController().manifest();
        assertThat(response.getHeaders().getContentType().toString()).isEqualTo("application/manifest+json");
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-cache");
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getFilename()).isEqualTo("manifest.webmanifest");
    }
}
