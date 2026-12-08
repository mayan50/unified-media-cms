package com.unifiedmedia.cms.library.text;

import java.util.*;
import java.util.regex.Pattern;

/** Pure, loss-accounted transformation. Sources are never mutated. */
public final class TextAssembly {
    private TextAssembly() {}
    private static final Pattern AD = Pattern.compile("^(?:【(?:本站公告|下载广告|网站推广)】|\\[(?:网站推广|下载广告)\\]).*(?:https?://|www\\.).*$");
    public record Part(String name, String text) {}
    public record Removal(int part, int line, String text) {}
    public record Result(String text, List<Removal> removed, List<Integer> overlaps) {}
    public static Result assemble(List<Part> parts, boolean ads, Set<String> exactLines, boolean overlap) {
        StringBuilder result = new StringBuilder();
        var removed = new ArrayList<Removal>(); var overlaps = new ArrayList<Integer>();
        for (int p=0;p<parts.size();p++) {
            String[] lines=parts.get(p).text().replace("\r\n","\n").replace('\r','\n').split("\n",-1);
            var kept=new ArrayList<String>();
            for(int i=0;i<lines.length;i++) {
                String trimmed=lines[i].trim();
                if(!trimmed.isEmpty() && (exactLines.contains(trimmed) || (ads && AD.matcher(trimmed).matches())))
                    removed.add(new Removal(p+1,i+1,lines[i]));
                else kept.add(lines[i]);
            }
            String next=String.join("\n",kept);
            int count=overlap ? boundaryOverlap(result,next) : 0;
            overlaps.add(count);
            if(!result.isEmpty() && count==0) result.append("\n\n");
            result.append(next.substring(count));
        }
        return new Result(result.toString(),List.copyOf(removed),List.copyOf(overlaps));
    }
    static int boundaryOverlap(StringBuilder before,String after) {
        int n=Math.min(10000,Math.min(before.length(),after.length()));
        String pattern=after.substring(0,n); int[] pi=new int[n];
        for(int i=1;i<n;i++){int j=pi[i-1];while(j>0&&pattern.charAt(i)!=pattern.charAt(j))j=pi[j-1];if(pattern.charAt(i)==pattern.charAt(j))j++;pi[i]=j;}
        int j=0;
        for(int i=before.length()-n;i<before.length();i++) {
            char c=before.charAt(i);while(j>0&&(j==n||c!=pattern.charAt(j)))j=pi[j-1];
            if(j<n&&c==pattern.charAt(j))j++;
        }
        return j>=64?j:0;
    }
}
