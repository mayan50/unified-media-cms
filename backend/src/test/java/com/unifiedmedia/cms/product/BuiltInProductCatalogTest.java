package com.unifiedmedia.cms.product;

import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.assertj.core.api.Assertions.*;

class BuiltInProductCatalogTest {
    final BuiltInProductCatalog catalog=OrganizerTestSources.catalog();
    @Test void textAnalysisDefaultsOnButAcceptsIndependentExplicitFalse() {
        assertThat(catalog.normalizeOptions(Map.of())).containsEntry("recognizeFragments",true).containsEntry("compareTexts",true);
        assertThat(catalog.normalizeOptions(Map.of("recognizeFragments",false)))
                .containsEntry("recognizeFragments",false).containsEntry("compareTexts",true);
        assertThat(catalog.normalizeOptions(Map.of("compareTexts",false)))
                .containsEntry("recognizeFragments",true).containsEntry("compareTexts",false);
    }
    @Test void textAnalysisRejectsStringAndNumericBooleans() {
        for(String key:java.util.List.of("recognizeFragments","compareTexts"))
            for(Object value:java.util.List.of("false",0,1))
                assertThatThrownBy(()->catalog.normalizeOptions(Map.of(key,value))).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void internetIsExplicitlyOptInAndRequiredFieldsAreValidated() {
        assertThat(catalog.normalizeOptions(Map.of())).containsEntry("internetSupplement",false)
                .containsEntry("internetSupplementFields",java.util.List.of("summary","tags","categories"));
        assertThat(catalog.normalizeOptions(Map.of("internetSupplement",true))).containsEntry("internetSupplement",true);
        assertThatThrownBy(()->catalog.normalizeOptions(Map.of("internetSupplementFields",java.util.List.of("isbn"))))
                .isInstanceOf(IllegalArgumentException.class);
    }
    @Test void removedAiImplementationCannotBeReenabled() {
        assertThatThrownBy(()->catalog.normalizeOptions(Map.of("analysis.ai",true)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("不支持");
    }
    @Test void defaultChoicesPreserveSourceWithoutTransferOrConversionOptions() {
        var options=catalog.normalizeOptions(Map.of());
        assertThat(options).containsEntry("retries",3).containsEntry("extensionOrder",java.util.List.of())
                .doesNotContainKeys("sourceAction","generation.epub");
        assertThatThrownBy(()->options.put("secret","value")).isInstanceOf(UnsupportedOperationException.class);
    }
    @Test void customFailurePolicyIsPreservedForFixedPlanCapture() {
        assertThat(catalog.normalizeOptions(Map.of("retries",7,"exhausted","stop")))
                .containsEntry("retries",7).containsEntry("exhausted","stop");
    }
    @Test void invalidOptionsFailClosedWithoutLeakingValues() {
        for(var options:java.util.List.of(Map.<String,Object>of("unknown","credential-fixture"),
                Map.<String,Object>of("retries",1.5),Map.<String,Object>of("retries",-1),
                Map.<String,Object>of("sourceAction","COPY"),Map.<String,Object>of("generation.epub",true),
                Map.<String,Object>of("analysis.ai","true")))
            assertThatThrownBy(()->catalog.normalizeOptions(options)).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageNotContaining("credential-fixture");
    }
}
