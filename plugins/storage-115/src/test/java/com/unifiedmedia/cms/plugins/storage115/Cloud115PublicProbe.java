package com.unifiedmedia.cms.plugins.storage115;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
/** Explicit public endpoint probe. It never authorizes an account or retrieves a cookie. */
class Cloud115PublicProbe {
 @Test void publicQrEndpointsReturnUsableImage()throws Exception{
  assertEquals("1",System.getenv("CMS_115_PUBLIC_PROBE"),"Explicit public probe only");
  try(var login=new Cloud115Login(new Cloud115Runtime(),"qr",new char[0])){
   var view=login.poll();assertTrue(view.qrAvailable());assertNull(view.account());
   long started=System.nanoTime();var next=login.poll();System.out.println("Second pending QR poll elapsedSeconds="+((System.nanoTime()-started)/1000000000L)+" state="+next.state());assertTrue(next.qrAvailable());
   assertTrue(login.qrImage().length>100);Files.write(Path.of("/tmp/cms-115-public-qr.png"),login.qrImage());
  }
 }
}
