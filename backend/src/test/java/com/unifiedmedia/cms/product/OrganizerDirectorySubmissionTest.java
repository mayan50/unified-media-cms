package com.unifiedmedia.cms.product;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.content.BookContentLocation;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.engine.JobSourceScanner;
import com.unifiedmedia.cms.plugin.NodeDefaultSettingsService;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.*;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class OrganizerDirectorySubmissionTest {
    @Test void submittingValidatesPreviewThenEnumeratesFreshManifestAndNeverScansParent() {
        var jobs=mock(PipelineJobService.class);
        var nodes=mock(StorageNodeRepository.class);
        var settings=mock(SettingsService.class);
        when(settings.getSetting(anyString())).thenReturn(Optional.empty());
        var scanner=mock(JobSourceScanner.class);
        var previews=mock(OrganizerInputPreviewService.class);
        var locations=mock(BookContentLocation.class);
        var defaults=mock(NodeDefaultSettingsService.class);
        when(defaults.effective(anyString(),anyMap())).thenAnswer(c -> c.getArgument(1));
        var node=StorageNode.builder().id(UUID.randomUUID()).providerType("LOCAL").build();
        when(nodes.findById(node.getId())).thenReturn(Optional.of(node));
        when(locations.target()).thenReturn(new BookContentLocation.Target(node,"/fixture/library"));
        var service=new ProductService(OrganizerTestSources.catalog(),jobs,nodes,locations,settings,new ObjectMapper(),scanner,defaults,mock(OrganizerCapabilityService.class));
        ReflectionTestUtils.setField(service,"inputPreviews",previews);
        UUID token=UUID.randomUUID();
        var files=List.of(VfsFile.builder().storageNodeId(node.getId()).providerType("LOCAL").remotePath("/fixture/input/nested/book.txt").fileName("book.txt").format(MediaFormat.TXT).build());
        // 新契约：预览快照只作确认凭据；真实输入清单由提交时的现场全量枚举给出。
        when(previews.resolve(token,node,"/fixture/input")).thenReturn(files);
        when(previews.enumerate(new ProductJobRequest.StoragePath(node.getId(),"/fixture/input"))).thenReturn(files);
        var request=new ProductJobRequest("directory",new ProductJobRequest.StoragePath(node.getId(),"/fixture/input"),
                Map.of("policyMode","custom","analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),
                Map.of(),null,Map.of(),null,null,null,"NONE",List.of(),token);
        service.createJob(BuiltInProductCatalog.NOVEL_ORGANIZER_ID,request);
        @SuppressWarnings("unchecked") var configs=org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(jobs).submitBookJob(eq("directory"),eq(node.getId()),eq("/fixture/input"),configs.capture(),any());
        assertThat(configs.getValue().get(SelectedOrganizerInputs.KEY)).isEqualTo(SelectedOrganizerInputs.freeze(files));
        verifyNoInteractions(scanner);
        clearInvocations(jobs);
        var mixed=new ProductJobRequest("directory",request.input(),request.options(),Map.of(),List.of("/fixture/input/other.txt"),Map.of(),null,null,null,"NONE",List.of(),token);
        assertThatThrownBy(() -> service.createJob(BuiltInProductCatalog.NOVEL_ORGANIZER_ID,mixed)).hasMessageContaining("混用");
        verifyNoInteractions(jobs);
        when(previews.resolve(token,node,"/fixture/input")).thenThrow(new IllegalArgumentException("目录预览已过期"));
        assertThatThrownBy(() -> service.createJob(BuiltInProductCatalog.NOVEL_ORGANIZER_ID,request)).hasMessageContaining("过期");
        verifyNoInteractions(jobs);
    }
}
