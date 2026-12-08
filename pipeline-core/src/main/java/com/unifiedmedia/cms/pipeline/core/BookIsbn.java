package com.unifiedmedia.cms.pipeline.core;

import java.util.Locale;

/** Validated publication identity shared by readers, sources and persistence. */
public final class BookIsbn {
    private BookIsbn() { }
    public static String canonical(String raw) {
        if(raw==null)return null;
        String value=raw.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
        if(value.matches("[0-9]{9}[0-9X]")) {
            int sum=0;for(int i=0;i<10;i++)sum+=(10-i)*(value.charAt(i)=='X'?10:value.charAt(i)-'0');
            if(sum%11!=0)return null;
            value="978"+value.substring(0,9);
            int checksum=0;for(int i=0;i<12;i++)checksum+=(i%2==0?1:3)*(value.charAt(i)-'0');
            return value+(10-checksum%10)%10;
        }
        if(!value.matches("(?:978|979)[0-9]{10}"))return null;
        int sum=0;for(int i=0;i<13;i++)sum+=(i%2==0?1:3)*(value.charAt(i)-'0');
        return sum%10==0?value:null;
    }
}
