package com.unifiedmedia.cms.content;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class BookPublicationIdentityServiceTest {
    @Test void isbn10And13WithWhitespaceOrHyphensRepresentSamePublication() {
        assertThat(BookPublicationIdentityService.canonicalIsbn("0-306-40615-2")).isEqualTo("9780306406157");
        assertThat(BookPublicationIdentityService.canonicalIsbn("978 0 306 40615 7")).isEqualTo("9780306406157");
        assertThat(BookPublicationIdentityService.canonicalIsbn("080442957x")).isEqualTo("9780804429573");
    }
    @Test void invalidChecksumOrArbitraryIdentifierIsNotPublicationEvidence() {
        for(String raw:new String[]{"9780306406158","0306406153","title","fixture-isbn","1234567890128",""})
            assertThat(BookPublicationIdentityService.canonicalIsbn(raw)).isNull();
    }
}
