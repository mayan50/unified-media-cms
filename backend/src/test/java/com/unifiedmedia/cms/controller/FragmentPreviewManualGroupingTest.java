package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.product.*;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 第三包：中性四文件结构（文件名数字前缀与正文段号相反、首行与文件名冲突）＋一份异书对照。
 * 核对自动候选为空、冲突文件仍在可手动选择清单内、指纹是服务端按真实字节计算的，
 * 并且人工确认结果能沿既有 ConfirmedFragments.freeze 冻结，不通过 SQL 或前端伪造。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class FragmentPreviewManualGroupingTest {
    @Mock StorageNodeRepository nodes;
    @Mock StorageAdapterRegistry adapters;
    @Mock TemporaryFileService temporary;
    @Mock StorageAdapter adapter;
    @TempDir Path root;

    private static final String[] NAMES = {"1342__中性短篇一.txt", "1341__中性短篇二.txt", "1335__中性短篇三.txt", "1334__中性短篇四.txt"};
    private static final String[] FIRST_LINES = {"中性短篇（四）", "中性短篇（三）", "中性短篇（二）", "中性短篇（一）"};

    private VfsFile file(String remote, String name, long size) {
        return VfsFile.builder().remotePath(remote).fileName(name).size(size)
                .format(MediaFormat.TXT).providerType("LOCAL").build();
    }

    @Test
    void conflictingFilesStaySelectableWithRealHashesAndManualGroupFreezes() throws Exception {
        var nodeId = UUID.randomUUID();
        var node = StorageNode.builder().id(nodeId).name("中性本地节点").providerType("LOCAL").connectionConfig("{}").build();
        when(nodes.findById(nodeId)).thenReturn(Optional.of(node));
        when(adapters.getAdapter("LOCAL")).thenReturn(adapter);
        when(adapter.canonicalPath(eq(node), eq("/books"))).thenReturn("/books");

        var listed = new ArrayList<VfsFile>();
        var expectedHashes = new LinkedHashMap<String, String>();
        for (int i = 0; i < NAMES.length; i++) {
            byte[] bytes = (FIRST_LINES[i] + "\n中性正文片段，仅用于结构验证。").getBytes(StandardCharsets.UTF_8);
            Files.write(root.resolve(NAMES[i]), bytes);
            expectedHashes.put(NAMES[i], DigestUtil.computeBytesHash(bytes));
            listed.add(file("/books/" + NAMES[i], NAMES[i], bytes.length));
        }
        byte[] other = "另一部作品的开头，没有分段标记。".getBytes(StandardCharsets.UTF_8);
        Files.write(root.resolve("900__另一部作品.txt"), other);
        listed.add(file("/books/900__另一部作品.txt", "900__另一部作品.txt", other.length));
        when(adapter.listFiles(eq(node), eq("/books"))).thenReturn(listed);
        when(adapter.downloadToSandbox(eq(node), any(VfsFile.class), anyString()))
                .thenAnswer(call -> root.resolve(((VfsFile) call.getArgument(1)).getFileName()));

        var response = new FragmentPreviewController(nodes, adapters, temporary)
                .preview(new FragmentPreviewController.Request(new ProductJobRequest.StoragePath(nodeId, "/books"), null));

        @SuppressWarnings("unchecked")
        var groups = (List<Map<String, Object>>) response.get("groups");
        @SuppressWarnings("unchecked")
        var warnings = (List<String>) response.get("warnings");
        @SuppressWarnings("unchecked")
        var files = (List<Map<String, Object>>) response.get("files");
        assertThat(groups).isEmpty();
        assertThat(warnings).hasSize(NAMES.length);
        assertThat(warnings).allMatch(w -> w.contains("文件名与首行序号冲突"));
        assertThat(files).hasSize(5);
        for (int i = 0; i < NAMES.length; i++) {
            var item = files.get(i);
            assertThat(item.get("sha256")).isEqualTo(expectedHashes.get(NAMES[i]));
            assertThat(item.get("strength")).isEqualTo("CONFLICT");
            assertThat(item.get("suggestedTitle")).isEqualTo("中性短篇");
            assertThat((String) item.get("note")).contains("请按正文核对");
        }
        assertThat(files.get(4).get("strength")).isEqualTo("NONE");
        assertThat(files.get(4).get("name")).isEqualTo("900__另一部作品.txt");

        // 用户按正文段号确认 4/3/2/1，沿用既有 PART 组织方式与同一来源目录约束。
        var chosen = new ArrayList<ConfirmedFragments.File>();
        for (int i = 0; i < NAMES.length; i++) {
            var item = files.get(i);
            chosen.add(new ConfirmedFragments.File((String) item.get("path"), (String) item.get("sha256"),
                    4 - i, "PART"));
        }
        var frozen = ConfirmedFragments.freeze(nodeId,
                List.of(new ConfirmedFragments.Group("manual-1", "中性短篇（人工核对）", chosen)), listed);
        assertThat(frozen).hasSize(4);
        assertThat(frozen).allSatisfy(part -> assertThat(part.title()).isEqualTo("中性短篇（人工核对）"));
        assertThat(frozen.stream().map(ConfirmedFragments.Part::ordinal).toList()).containsExactly(4, 3, 2, 1);
        assertThat(new HashSet<>(frozen.stream().map(ConfirmedFragments.Part::cohort).toList())).hasSize(1);

        // 混入另一目录的文件不能被人工确认悄悄跨目录归组。
        var mixed = new ArrayList<>(chosen.subList(0, 3));
        mixed.add(new ConfirmedFragments.File("/other/" + NAMES[3], (String) files.get(3).get("sha256"), 1, "PART"));
        assertThatThrownBy(() -> ConfirmedFragments.freeze(nodeId,
                List.of(new ConfirmedFragments.Group("manual-2", "中性短篇", mixed)), listed))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
