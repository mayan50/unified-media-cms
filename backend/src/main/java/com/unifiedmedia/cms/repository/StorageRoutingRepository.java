package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.StorageRouting;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface StorageRoutingRepository extends JpaRepository<StorageRouting, UUID> {

    /**
     * 加载所有路由规则，预加载 primaryNode 以避免缓存后 LazyInitializationException。
     */
    @EntityGraph(attributePaths = {"primaryNode"})
    List<StorageRouting> findAll();

    /**
     * 检查是否存在匹配的路由规则。
     */
    boolean existsByMediaCategoryAndAttachmentRole(String mediaCategory, String attachmentRole);
}
