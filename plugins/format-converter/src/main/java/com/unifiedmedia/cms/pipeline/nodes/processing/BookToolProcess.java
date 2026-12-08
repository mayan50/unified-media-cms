package com.unifiedmedia.cms.pipeline.nodes.processing;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Cancellable child process shared by the two local book tools. */
final class BookToolProcess {
    static int run(List<String> command,Map<String,String> environment,Runnable cancellation,int minutes)throws IOException {
        return run(command,environment,cancellation,minutes,null,null);
    }
    /** stderrLog==null discards; otherwise the real stderr is kept for classified failure reporting. */
    static int run(List<String> command,Map<String,String> environment,Runnable cancellation,int minutes,Path stderrLog)throws IOException {
        return run(command,environment,cancellation,minutes,stderrLog,null);
    }
    /** Streams completed stderr lines while the child is running; checks cancellation before every callback. */
    static int run(List<String> command,Map<String,String> environment,Runnable cancellation,int minutes,Path stderrLog,Consumer<String> stderrLines)throws IOException {
        cancellation.run();
        var builder=new ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD);
        if(stderrLog==null)builder.redirectError(ProcessBuilder.Redirect.DISCARD);else builder.redirectError(stderrLog.toFile());
        builder.environment().putAll(environment);
        var process=builder.start();
        long stderrOffset=0L;
        var pendingBytes=new ByteArrayOutputStream();
        try {
            long deadline=System.nanoTime()+TimeUnit.MINUTES.toNanos(minutes);
            while(!process.waitFor(200,TimeUnit.MILLISECONDS)) {
                cancellation.run();
                if(stderrLog!=null&&stderrLines!=null) {
                    stderrOffset=drainStderrLines(stderrLog,stderrOffset,pendingBytes,stderrLines,false,cancellation);
                }
                if(System.nanoTime()>deadline)throw new IOException("本地图书处理超时");
            }
            cancellation.run();
            if(stderrLog!=null&&stderrLines!=null) {
                drainStderrLines(stderrLog,stderrOffset,pendingBytes,stderrLines,true,cancellation);
            }
            return process.exitValue();
        } catch(InterruptedException interrupted) {
            Thread.currentThread().interrupt();throw new IOException("图书处理已中止");
        } finally {
            if(process.isAlive()){process.descendants().forEach(ProcessHandle::destroyForcibly);process.destroyForcibly();}
        }
    }

    private static long drainStderrLines(Path stderrLog,long offset,ByteArrayOutputStream pending,
                                         Consumer<String> consumer,boolean flushFinal,Runnable cancellation) {
        try(var channel=FileChannel.open(stderrLog,StandardOpenOption.READ)) {
            long size=channel.size();
            if(size>offset) {
                var buffer=ByteBuffer.allocate(4096);
                channel.position(offset);
                while(offset<size) {
                    buffer.clear();
                    int read=channel.read(buffer);
                    if(read<=0)break;
                    offset+=read;
                    byte[] arr=buffer.array();
                    for(int i=0;i<read;i++) {
                        byte b=arr[i];
                        if(b=='\n') {
                            cancellation.run();
                            emitLine(pending,consumer);
                        } else if(b!='\r') {
                            pending.write(b);
                        }
                    }
                }
            }
        } catch(IOException ignored) {
            // File may not yet have flushed bytes or may be unreadable; retry on next tick.
        }
        if(flushFinal&&pending.size()>0) {
            cancellation.run();
            emitLine(pending,consumer);
        }
        return offset;
    }

    private static void emitLine(ByteArrayOutputStream pending,Consumer<String> consumer) {
        String line=pending.toString(StandardCharsets.UTF_8);
        pending.reset();
        if(!line.isBlank())consumer.accept(line);
    }
}
