package com.unifiedmedia.cms.architecture;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class PublicApiBoundaryTest {
 @Test void sdkDoesNotPackageShadowHostEntities(){
  var loader=getClass().getClassLoader();
  for(String name:new String[]{"Asset","MediaDetail","StorageNode"})assertNull(loader.getResource("com/unifiedmedia/cms/entity/"+name+".class"),"SDK must not shadow host ORM entity "+name);
  assertNotNull(loader.getResource("com/unifiedmedia/cms/pipeline/core/StorageConnection.class"));
 }
}
