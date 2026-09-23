package com.unifiedmedia.cms.dto;

import lombok.Data;

import java.util.List;

@Data
public class GraphValidationResponse {
    private String status;
    private String message;
    private int nodeCount;
    private List<String> topoSorted;
}