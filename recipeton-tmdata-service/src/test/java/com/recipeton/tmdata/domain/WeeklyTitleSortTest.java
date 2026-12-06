package com.recipeton.tmdata.domain;

import org.junit.jupiter.api.Test;
import java.util.Arrays;
import static org.assertj.core.api.Assertions.assertThat;

class WeeklyTitleSortTest {
    @Test void hyphenMarkerSortsWeeklyTitlesBeforeNumbersAndLetters() {
        for (String normal : new String[]{"1 Kuchen", "Apfelkuchen", "Suppe", "Zwiebeln"}) {
            assertThat(Arrays.compareUnsigned(Localization.toSortKey("- Suppe"), Localization.toSortKey(normal))).isLessThan(0);
        }
        assertThat(Localization.toSortKey("_ Suppe")).isEqualTo(Localization.toSortKey(" Suppe"));
        // The native selection metadata path prepends these exact bytes; the
        // remainder stays byte-for-byte identical to the already compiled key.
        assertThat(Localization.toSortKey("- Suppe")).startsWith((byte) 0x06, (byte) 0x46, (byte) 0x04);
        assertThat(Arrays.copyOfRange(Localization.toSortKey("- Suppe"), 3, 8))
                .isEqualTo(Localization.toSortKey("Suppe"));
    }
}
