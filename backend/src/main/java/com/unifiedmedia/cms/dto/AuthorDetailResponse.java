package com.unifiedmedia.cms.dto;

import java.util.List;
import java.util.Map;

public record AuthorDetailResponse(String name,List<Map<String,String>> profiles,List<AssetSummaryDTO> works,long total,int page,int size) {
    public AuthorDetailResponse(String name,List<Map<String,String>> profiles,List<AssetSummaryDTO> works){this(name,profiles,works,works.size(),0,30);}
}
