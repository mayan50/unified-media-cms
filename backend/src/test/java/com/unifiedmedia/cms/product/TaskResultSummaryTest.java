package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.core.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class TaskResultSummaryTest {
    private PipelineTask task() { return PipelineTask.builder().id(UUID.randomUUID()).runId(UUID.randomUUID()).jobId(UUID.randomUUID()).currentAttemptNo(1).build(); }
    private AssetDraft draft() {
        var draft=new AssetDraft();draft.setTitleDirect("本次书名");draft.addCreator(CreatorRole.AUTHOR,"作者");
        return draft;
    }
    private VfsFile input() { return VfsFile.builder().fileName("原文件.txt").format(MediaFormat.TXT).size(120L).build(); }

    @Test void snapshotIsIndependentOfDraftAndEditionDeletion() {
        var task=task();var draft=draft();task.setContentVersionId(UUID.randomUUID());
        TaskResultSummary.captureCommitted(task,input(),draft,new BookDetailDraft());
        draft.setTitleDirect("后来修改");draft.getPendingCreators().clear();
        task.setAssetId(null);task.setContentVersionId(null);
        assertThat(task.getResultSummary()).containsEntry("title","本次书名").containsEntry("authors",List.of("作者"))
                .containsEntry("format","TXT").containsEntry("fileSize",120L).containsKey("savedContentVersionId");
    }
    @Test void newAttemptDoesNotBorrowEarlierIdentityOrFileFacts() {
        var task=task();
        TaskResultSummary.captureCommitted(task,input(),draft(),new BookDetailDraft());
        task.setCurrentAttemptNo(2);assertThat(task.getResultSummary()).isNull();
        TaskResultSummary.captureCommitted(task,null,new AssetDraft(),new BookDetailDraft());
        assertThat(task.getResultSummary()).doesNotContainKeys("title","authors","fileName","format","fileSize");
        assertThat(task.getResultSnapshots().get("1")).containsEntry("title","本次书名");
    }
    @Test void missingAttemptIsRejected() {
        var task=task();task.setCurrentAttemptNo(null);
        assertThatThrownBy(()->TaskResultSummary.captureCommitted(task,input(),draft(),new BookDetailDraft()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("轮次");
        assertThat(task.getResultSummary()).isNull();
    }
    @Test void explicitAllowlistExcludesConfigBodyAndUnconfirmedTitle() {
        var task=task();var draft=draft();draft.setTitleProvisional(true);
        draft.setCoverUrl("https://example.test/private?token=secret");
        draft.setSummary("a".repeat(5000));
        var input=input();input.setLocalPath("/private/file/body");
        TaskResultSummary.captureCommitted(task,input,draft,new BookDetailDraft());
        assertThat(task.getResultSummary()).doesNotContainKeys("title","coverUrl","localPath","body");
        assertThat((String)task.getResultSummary().get("summary")).hasSizeLessThanOrEqualTo(2000);
        assertThat(task.getResultSummary().toString()).doesNotContain("token=secret","/private/file/body");
    }
    @Test void fixedCommittedSnapshotReplacesIdentityButPreservesOnlyFileFactsBetweenStages() {
        var task=task();var asset=new AssetDraft();var book=new BookDetailDraft();
        asset.setTitleDirect("规则书名");
        var file=VfsFile.builder().fileName("原文件.txt").format(MediaFormat.TXT).size(123L)
                .localPath("/private/body").build();
        TaskResultSummary.captureCommitted(task,file,asset,book);
        asset.setTitleDirect("匹配书名");asset.addCreator(CreatorRole.AUTHOR,"已核实作者");
        asset.setCoverUrl("https://example.test/image?token=private");
        TaskResultSummary.captureCommitted(task,null,asset,book);
        asset.setTitleDirect("未提交的后续变化");
        assertThat(task.getResultSummary()).containsEntry("title","匹配书名")
                .containsEntry("authors",List.of("已核实作者")).containsEntry("fileSize",123L)
                .doesNotContainKeys("coverUrl","localPath");
        task.setCurrentAttemptNo(2);
        TaskResultSummary.captureCommitted(task,file,new AssetDraft(),new BookDetailDraft());
        assertThat(task.getResultSummary()).doesNotContainKeys("title","authors");
        assertThat(task.getResultSnapshots().get("1")).containsEntry("title","匹配书名");
    }
}
