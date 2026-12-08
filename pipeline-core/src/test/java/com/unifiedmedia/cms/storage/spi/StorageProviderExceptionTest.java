package com.unifiedmedia.cms.storage.spi;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StorageProviderExceptionTest {
    @Test void existingConstructorsKeepCodesRetryBoundsAndNoConnectionClaim(){
        for(var code:StorageProviderException.Code.values()){
            var error=new StorageProviderException(code);
            assertEquals(code,error.code());assertEquals(code.name(),error.getMessage());
            assertEquals(StorageProviderException.ConnectionFailure.NONE,error.connectionFailure());
        }
        assertEquals(0,new StorageProviderException(StorageProviderException.Code.RATE_LIMITED,-1).retryAfterSeconds());
        assertEquals(86400,new StorageProviderException(StorageProviderException.Code.RATE_LIMITED,999999).retryAfterSeconds());
    }
    @Test void transportEvidenceKeepsTheExistingUnavailableCodeAndDoesNotExposeTheCause(){
        for(var reason:StorageProviderException.ConnectionFailure.values()){
            var error=StorageProviderException.connectionUnavailable(reason);
            assertEquals(StorageProviderException.Code.UNAVAILABLE,error.code());
            assertEquals(reason,error.connectionFailure());assertEquals(0,error.retryAfterSeconds());
            assertEquals("UNAVAILABLE",error.getMessage());assertNull(error.getCause());
        }
    }
}
