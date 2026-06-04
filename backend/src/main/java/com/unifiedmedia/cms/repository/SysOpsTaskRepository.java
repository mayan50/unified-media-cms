package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.SysOpsTask;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface SysOpsTaskRepository extends JpaRepository<SysOpsTask, UUID> {

    List<SysOpsTask> findByJobId(UUID jobId);
}
