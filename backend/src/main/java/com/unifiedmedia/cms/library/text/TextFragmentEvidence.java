package com.unifiedmedia.cms.library.text;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.*;

/** A part label is evidence about organization, never evidence that two books share identity. */
public final class TextFragmentEvidence {
    private TextFragmentEvidence() {}
    private static final String NUMBER="[0-9零〇一二两三四五六七八九十百千]+";
    private static final Pattern PREFIX=Pattern.compile("^\\d{1,6}[\\s._、-]+");
    private static final Pattern EXPLICIT=Pattern.compile("^(.*?)\\s*[（(\\[【]?\\s*第?\\s*("+NUMBER+")\\s*(部分|分段|分册|章|回|卷|册)\\s*[）)\\]】]?\\s*$");
    private static final Pattern BARE=Pattern.compile("^(.+?)\\s*[（(\\[【]?([一二三四五六七八九十]+)[）)\\]】]?\\s*$");
    private static final Pattern ORDINAL_ONLY=Pattern.compile("^第?\\s*("+NUMBER+")\\s*(部分|分段|分册|章|回|卷|册)\\s*$");
    public record Evidence(String baseTitle,Integer ordinal,String kind,String strength,List<String> evidence) {
        public boolean strong(){return "STRONG".equals(strength);}
    }
    private record Label(String base,Integer ordinal,String kind,boolean explicit) {}

    /** bodyPrefix is already decoded by the ordinary reader; only its first nonblank line is consulted. */
    public static Evidence inspect(String fileName,String bodyPrefix) {
        String stem=Objects.toString(fileName,"").replaceFirst("(?i)\\.txt$","");
        stem=PREFIX.matcher(stem).replaceFirst("").trim();
        String first=Objects.toString(bodyPrefix,"").replace("\uFEFF","").lines().map(String::trim).filter(s->!s.isEmpty()).findFirst().orElse("");
        // A prose paragraph containing a marker is not a heading.
        Label filename=label(stem),body=first.length()<=160?label(first):null;
        List<String> notes=new ArrayList<>();
        if(filename!=null)notes.add("文件名线索："+stem);
        if(body!=null)notes.add("正文首个非空行："+first);
        if(filename!=null&&body!=null) {
            if(!filename.base().equals(body.base())||!filename.ordinal().equals(body.ordinal())||!filename.kind().equals(body.kind()))
                return new Evidence(filename.base(),filename.ordinal(),filename.kind(),"CONFLICT",List.copyOf(notes));
            return result(filename,filename.explicit()||body.explicit()?"STRONG":"WEAK",notes);
        }
        if(filename!=null) {
            Matcher only=ORDINAL_ONLY.matcher(first);
            if(only.matches()) {
                Integer number=number(only.group(1));String kind=kind(only.group(2));
                notes.add("正文首行只有分段标记："+first);
                if(!Objects.equals(number,filename.ordinal())||!kind.equals(filename.kind()))return result(filename,"CONFLICT",notes);
                return result(filename,"STRONG",notes);
            }
            return result(filename,filename.explicit()?"STRONG":"WEAK",notes);
        }
        if(body!=null)return result(body,body.explicit()?"STRONG":"WEAK",notes);
        return new Evidence(null,null,null,"NONE",List.of());
    }
    private static Evidence result(Label label,String strength,List<String> notes){return new Evidence(label.base(),label.ordinal(),label.kind(),strength,List.copyOf(notes));}
    private static Label label(String input) {
        String text=Normalizer.normalize(input,Normalizer.Form.NFKC).trim();
        Matcher explicit=EXPLICIT.matcher(text);
        if(explicit.matches()) {
            String base=title(explicit.group(1));Integer ordinal=number(explicit.group(2));
            if(!base.isEmpty()&&ordinal!=null&&ordinal>0)return new Label(base,ordinal,kind(explicit.group(3)),true);
        }
        Matcher bare=BARE.matcher(text);
        if(bare.matches()) {
            String base=title(bare.group(1));Integer ordinal=number(bare.group(2));
            if(!base.isEmpty()&&ordinal!=null&&ordinal>0)return new Label(base,ordinal,"PART",false);
        }
        return null;
    }
    private static String title(String input) {
        String title=input.trim().replaceFirst("[\\s_—-]+$","").trim();
        if(title.startsWith("《")&&title.endsWith("》"))title=title.substring(1,title.length()-1).trim();
        return title;
    }
    private static String kind(String label) {
        return switch(label){case "章","回"->"CHAPTER";case "卷"->"VOLUME";default->"PART";};
    }
    private static Integer number(String value) {
        if(value.matches("\\d+")){try{int n=Integer.parseInt(value);return n<=9999?n:null;}catch(NumberFormatException ignored){return null;}}
        Map<Character,Integer> digits=Map.of('零',0,'〇',0,'一',1,'二',2,'两',2,'三',3,'四',4,'五',5,'六',6,'七',7);
        int total=0,current=0;
        for(char c:value.toCharArray()) {
            if(c=='八')current=8;else if(c=='九')current=9;
            else if(c=='十'||c=='百'||c=='千'){int unit=c=='十'?10:c=='百'?100:1000;total+=(current==0?1:current)*unit;current=0;}
            else if(digits.containsKey(c))current=digits.get(c);else return null;
        }
        int n=total+current;return n<=9999?n:null;
    }
}
