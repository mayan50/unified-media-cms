package com.unifiedmedia.cms.controller;
import com.unifiedmedia.cms.service.ProcessingRecordsService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController @RequestMapping("/api/processing-records") @RequiredArgsConstructor
public class ProcessingRecordsController {
    private final ProcessingRecordsService records;
    @GetMapping public Map<String,Object> list(@RequestParam(required=false) String status,@RequestParam(required=false) String q,
                                              @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int size) {
        return records.list(status,q,page,size);
    }
}
