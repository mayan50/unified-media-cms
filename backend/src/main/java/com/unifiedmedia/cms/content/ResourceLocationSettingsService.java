package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.repository.AppSettingRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.SettingsService;
import com.unifiedmedia.cms.service.StorageService;
import com.unifiedmedia.cms.pipeline.storage.StoragePaths;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.Map;
import java.util.UUID;

@Service @RequiredArgsConstructor
public class ResourceLocationSettingsService {
    private final BookContentLocation location;
    private final SettingsService settings;
    private final AppSettingRepository repository;
    private final StorageNodeRepository nodes;
    private final StorageService storage;
    public record Update(boolean useDefault,UUID storageNodeId,String path) {}
    public record View(BookContentLocation.Selection current,BookContentLocation.Selection deploymentDefault) {}

    public View get() { return new View(location.selection(),location.defaultSelection()); }

    @Transactional
    public View save(Update update) {
        if (update==null) throw new IllegalArgumentException("资源位置配置不能为空");
        if (update.useDefault()) {
            repository.findBySettingKey(BookContentLocation.SETTING_KEY).ifPresent(repository::delete);
            repository.flush();
        } else {
            if (update.storageNodeId()==null || update.path()==null || update.path().isBlank())
                throw new IllegalArgumentException("请选择资源存储连接及目录");
            var node=nodes.findById(update.storageNodeId()).orElseThrow(()->new IllegalArgumentException("资源存储连接不存在"));
            if (Boolean.TRUE.equals(node.getIsReadonly()) || Boolean.TRUE.equals(node.getIsMaintaining()))
                throw new IllegalArgumentException("资源存储连接只读或正在维护");
            String path;
            try {
                path=StoragePaths.directory(node,update.path());
                if ("LOCAL".equals(node.getProviderType()) && !java.nio.file.Files.isDirectory(StoragePaths.local(path)))
                    throw new IllegalArgumentException("资源路径不是现有目录");
                storage.browseNode(node.getId(),path);
            } catch (RuntimeException inaccessible) { throw new IllegalArgumentException("资源目录无法访问，请选择已有目录"); }
            settings.saveSetting(BookContentLocation.SETTING_KEY,Map.of("storageNodeId",node.getId().toString(),"path",path));
            repository.flush();
        }
        return get();
    }
}
