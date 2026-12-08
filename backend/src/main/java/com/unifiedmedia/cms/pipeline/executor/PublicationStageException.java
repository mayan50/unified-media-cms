package com.unifiedmedia.cms.pipeline.executor;

import com.unifiedmedia.cms.pipeline.storage.StorageFailureMessages;
import com.unifiedmedia.cms.storage.spi.StorageProviderException;

/**
 * 2026-11-23 修复轮：把发布失败按真实阶段（源读取/目标上传/回读校验/登记）连同已
 * 脱敏的原因与下一步提示递交给任务页面。此前失败被压成一句「请检查来源可访问性和
 * 目标存储配置」，网络超时也会被误读成容量或权限问题。
 *
 * <p>安全边界：cause 的真实报文绝不进入用户可见消息（可能嵌入签名 URL、Cookie 或
 * 沙盒路径）；仅 {@link StorageProviderException} 的稳定分类经
 * {@link StorageFailureMessages} 翻译，其余只报「原因未分类」。</p>
 *
 * <p>豁免：既有归属保护、容量、取消、自动封面锁定异常各自携带明确语义，按原样
 * 透传，绝不包进本异常。</p>
 */
public final class PublicationStageException extends RuntimeException {
    public enum Stage {
        SOURCE_READ("源读取失败", "SOURCE_READ", "读取来源"),
        CHECK_CAPACITY("查询目标存储容量失败", "CHECK_CAPACITY", "查询目标容量"),
        CHECK_DIRECTORY("查目录失败", "CHECK_DIRECTORY", "查目录"),
        CREATE_DIRECTORY("建目录失败", "CREATE_DIRECTORY", "建目录"),
        UPLOAD_ORIGINAL("上传原件失败", "UPLOAD_ORIGINAL", "上传原件"),
        PUBLISH_COVER("发布封面失败", "PUBLISH_COVER", "发布封面"),
        TARGET_UPLOAD("目标上传失败", "TARGET_UPLOAD", "目标上传"),
        READBACK_VERIFY("回读校验失败", "VERIFY_TARGET", "核验目标"),
        VERIFY_TARGET("核验目标失败", "VERIFY_TARGET", "核验目标"),
        REGISTRATION("登记失败", "WRITE_METADATA", "写回资料"),
        WRITE_METADATA("写回资料失败", "WRITE_METADATA", "写回资料");
        private final String label;
        private final String stageCode;
        private final String stepLabel;
        Stage(String label, String stageCode, String stepLabel) {
            this.label = label;
            this.stageCode = stageCode;
            this.stepLabel = stepLabel;
        }
        public String stageCode() { return stageCode; }
        public String stepLabel() { return stepLabel; }
    }

    private final Stage stage;

    private PublicationStageException(Stage stage, String message) {
        super(message);
        this.stage = stage;
    }

    public Stage stage() { return stage; }
    public String stageCode() { return stage.stageCode(); }
    public String stageLabel() { return stage.stepLabel(); }

    /** 分类失败的阶段包装：原因取脱敏分类文本，不带任何原始报文。 */
    public static PublicationStageException of(Stage stage, Throwable failure) {
        String reason = failure instanceof StorageProviderException provider
                ? StorageFailureMessages.message(provider)
                : "存储服务处理失败（原因未分类）";
        return new PublicationStageException(stage, stage.label + "：" + reason + nextStep(stage));
    }

    /** 回读校验明确不一致（非暂时失败）：如实报告冲突，不套用「稍后重试」提示。 */
    public static PublicationStageException readbackMismatch(String detail) {
        return new PublicationStageException(Stage.READBACK_VERIFY, Stage.READBACK_VERIFY.label + "：" + detail);
    }

    /** 按阶段给出已保存了什么、下一步怎么做；与重试入口的核验/补登记语义一致。 */
    private static String nextStep(Stage stage) {
        return switch (stage) {
            case SOURCE_READ -> "。已处理的内容仍保留，稍后重试会重新读取来源";
            case CHECK_CAPACITY -> "。本次未写入该文件，重试时会重新查询目标容量";
            case CHECK_DIRECTORY -> "。未修改目标文件，稍后重试会重新检查目录";
            case CREATE_DIRECTORY -> "。尚未上传文件，稍后重试会重新创建目标目录";
            case UPLOAD_ORIGINAL, PUBLISH_COVER, TARGET_UPLOAD -> "。目标可能已写入，重试会先核验";
            // 回读失败可能是此前遗留：重试先核验原目标，按发布证据补登记，不重复上传。
            case READBACK_VERIFY, VERIFY_TARGET -> "。重试会先核验原目标，有匹配的发布证据时补登记";
            case REGISTRATION, WRITE_METADATA -> "。目标已通过校验，登记未确认，重试会按发布证据补登记";
        };
    }
}
