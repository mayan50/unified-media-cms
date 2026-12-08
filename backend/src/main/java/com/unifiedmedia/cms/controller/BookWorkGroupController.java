package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.content.BookWorkGroupService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.util.*;

@RestController @RequestMapping("/api/assets/{assetId}/work-group") @RequiredArgsConstructor
public class BookWorkGroupController {
    private final BookWorkGroupService groups;
    public record Association(@NotNull UUID targetId,UUID expectedGroupId,@NotNull @PositiveOrZero Long expectedRevision){}
    public record Selection(@NotNull UUID assetId,UUID expectedGroupId,@NotNull @PositiveOrZero Long expectedRevision){}
    public record Revision(UUID expectedGroupId,@NotNull @PositiveOrZero Long expectedRevision){}
    public record BatchMember(@NotNull UUID assetId,UUID groupId,@NotNull @PositiveOrZero Long revision){}
    public record Batch(@NotNull @Size(min=2,max=100) List<@NotNull @Valid BatchMember> members){}
    @GetMapping public BookWorkGroupService.View view(@PathVariable UUID assetId){return groups.view(assetId);}
    @GetMapping("/candidates") public List<BookWorkGroupService.Member> candidates(@PathVariable UUID assetId,@RequestParam(defaultValue="") String search){return groups.candidates(assetId,search);}
    @GetMapping("/suggestions") public List<BookWorkGroupService.Member> suggestions(@PathVariable UUID assetId){return groups.suggestions(assetId);}
    @PostMapping public BookWorkGroupService.View associate(@PathVariable UUID assetId,@Valid @RequestBody Association request){return groups.associate(assetId,request.targetId(),request.expectedGroupId(),request.expectedRevision());}
    @PostMapping("/batch") public BookWorkGroupService.View associateBatch(@PathVariable UUID assetId,@Valid @RequestBody Batch request){return groups.associateBatch(assetId,request.members().stream().map(m->new BookWorkGroupService.RevisionSnapshot(m.assetId(),m.groupId(),m.revision())).toList());}
    @PostMapping("/selection") public BookWorkGroupService.View select(@PathVariable UUID assetId,@Valid @RequestBody Selection request){return groups.select(assetId,request.assetId(),request.expectedGroupId(),request.expectedRevision());}
    @PostMapping("/detach") public void detach(@PathVariable UUID assetId,@Valid @RequestBody Revision request){groups.detach(assetId,request.expectedGroupId(),request.expectedRevision());}
}
