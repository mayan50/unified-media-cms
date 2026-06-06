package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.StorageNode;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface StorageNodeRepository extends JpaRepository<StorageNode, UUID> {

    /**
     * 查询所有可写入的节点（非只读），用于溢出降级时寻找备用着陆点。
     */
    List<StorageNode> findByIsReadonlyFalse();
}
