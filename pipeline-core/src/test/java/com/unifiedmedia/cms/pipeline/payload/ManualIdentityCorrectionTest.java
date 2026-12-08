package com.unifiedmedia.cms.pipeline.payload;
import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
class ManualIdentityCorrectionTest {
 @Test void blankFieldsStayAutomaticAndValuesAreTrimmed(){assertEquals(Map.of("title","书名"),ManualIdentityCorrection.validate(Map.of("title"," 书名 ","author"," ")));assertEquals(Map.of(),ManualIdentityCorrection.validate(null));}
 @Test void frozenCorrectionBindsExactInputAndIsImmutable(){var result=ManualIdentityCorrection.freeze("/book.txt","hash",Map.of("author","作者"));assertEquals("/book.txt",result.get("path"));assertEquals("hash",result.get("contentHash"));assertThrows(UnsupportedOperationException.class,()->result.put("path","/other"));}
 @Test void rejectsUnknownKeysControlsAndExcessiveValues(){for(var values:java.util.List.of(Map.of("summary","简介"),Map.of("title","a\nb"),Map.of("author","a".repeat(257)),Map.of("title","a".repeat(513))))assertThrows(IllegalArgumentException.class,()->ManualIdentityCorrection.validate(values));}
 @Test void requiresInputFingerprint(){assertThrows(IllegalArgumentException.class,()->ManualIdentityCorrection.freeze("/book.txt",null,Map.of("title","书名")));}
}
