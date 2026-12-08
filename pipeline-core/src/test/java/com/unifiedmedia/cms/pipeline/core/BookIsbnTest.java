package com.unifiedmedia.cms.pipeline.core;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class BookIsbnTest {
    @Test void validatesChecksumsAndUnifiesTenAndThirteenDigitIdentities() {
        assertEquals("9787506365437",BookIsbn.canonical("978-7-5063-6543-7"));
        assertEquals(BookIsbn.canonical("750636543X"),BookIsbn.canonical("9787506365437"));
        assertNull(BookIsbn.canonical("9787506365438"));assertNull(BookIsbn.canonical("7506365431"));
        assertNull(BookIsbn.canonical("fixture"));assertNull(BookIsbn.canonical(null));
    }
}
