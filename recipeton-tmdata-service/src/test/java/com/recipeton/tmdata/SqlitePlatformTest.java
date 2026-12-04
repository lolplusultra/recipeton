package com.recipeton.tmdata;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SqlitePlatformTest {
    @Test void jdbcDriverContainsNativeLibraryForOriginalPiZero() {
        assertThat(org.sqlite.JDBC.class.getResource("/org/sqlite/native/Linux/armv6/libsqlitejdbc.so")).isNotNull();
    }
}
