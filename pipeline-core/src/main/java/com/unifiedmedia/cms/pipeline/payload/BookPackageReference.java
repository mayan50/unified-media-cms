package com.unifiedmedia.cms.pipeline.payload;

import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.HexFormat;

/** Task-lifetime access to an immutable structured book package, never a database blob. */
public final class BookPackageReference implements AutoCloseable {
    @FunctionalInterface public interface Opener { InputStream open() throws IOException; }
    private final String contentHash;
    private final long size;
    private final Opener opener;
    private final Runnable release;
    public BookPackageReference(String contentHash,long size,Opener opener) {
        this(contentHash,size,opener,()->{});
    }
    public BookPackageReference(String contentHash,long size,Opener opener,Runnable release) {
        if(contentHash==null||!contentHash.matches("[0-9a-f]{64}")||size<1||opener==null) throw new IllegalArgumentException("图书包引用不合法");
        this.contentHash=contentHash;this.size=size;this.opener=opener;this.release=java.util.Objects.requireNonNull(release);
    }
    /** Only owned recovery snapshots have cleanup; ordinary task/package references are borrowed. */
    @Override public void close(){release.run();}
    public String contentHash(){return contentHash;}
    public long size(){return size;}
    public InputStream open() throws IOException {return opener.open();}
    /** Bounded copy verifies every byte; a changed resource must never replace this package. */
    public void copyTo(Path target) throws IOException {
        MessageDigest digest;
        try{digest=MessageDigest.getInstance("SHA-256");}catch(NoSuchAlgorithmException failure){throw new IOException("图书包校验不可用");}
        long count=0;
        try(var input=open();var output=Files.newOutputStream(target)){
            byte[] buffer=new byte[65536];int length;
            while((length=input.read(buffer))!=-1){count+=length;if(count>size)throw new IOException("图书包内容已变化");digest.update(buffer,0,length);output.write(buffer,0,length);}
        }
        if(count!=size||!contentHash.equals(HexFormat.of().formatHex(digest.digest())))throw new IOException("图书包内容校验失败");
    }
    @Override public String toString(){return "BookPackageReference{resource=***}";}
}
