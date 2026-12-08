package com.unifiedmedia.cms.exception;

import com.unifiedmedia.cms.pipeline.spi.MetadataSourceException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MetadataSourceErrorTest {
    @Test void failedSourceImageHasFixedSafeResponse() {
        var response=new GlobalExceptionHandler().handleRemoteArtifact(
                new com.unifiedmedia.cms.pipeline.fetch.RemoteFetchException(
                        com.unifiedmedia.cms.pipeline.fetch.RemoteFetchException.Code.HTTP_STATUS,"fixture-private-detail"));
        assertEquals(502,response.getStatusCode().value());
        assertEquals("REMOTE_ARTIFACT_FETCH_FAILED",response.getBody().get("code"));
        assertFalse(response.getBody().toString().contains("fixture-private-detail"));
    }
    @Test void missingApiResourceIs404WithoutReflectingTheRequestPath() {
        var response=new GlobalExceptionHandler().handleMissingResource(
                new org.springframework.web.servlet.resource.NoResourceFoundException(
                        org.springframework.http.HttpMethod.GET,"private/resource"));
        assertEquals(404,response.getStatusCode().value());
        assertFalse(response.getBody().toString().contains("private/resource"));
    }
    @Test void sourceFailureHasSafeStableResponse() {
        for (var reason : MetadataSourceException.Reason.values()) {
            var response = new GlobalExceptionHandler().handleMetadataSource(new MetadataSourceException(reason));
            assertEquals(502, response.getStatusCode().value());
            assertEquals("METADATA_SOURCE_" + reason.name(), response.getBody().get("code"));
            assertFalse(response.getBody().toString().contains("http"));
            assertFalse(response.getBody().toString().contains("managed:"));
            assertNull(new MetadataSourceException(reason).getCause());
        }
    }
}
