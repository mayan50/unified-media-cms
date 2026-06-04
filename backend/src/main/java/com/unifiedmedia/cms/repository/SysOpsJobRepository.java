package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.SysOpsJob;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public interface SysOpsJobRepository extends JpaRepository<SysOpsJob, UUID> {
}
