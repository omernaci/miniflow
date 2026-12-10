package com.omernaci.miniflow.execution;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface ExecutionRepository extends JpaRepository<ExecutionEntity, String> {

    List<ExecutionEntity> findAllByOrderByStartedAtDesc(Pageable pageable);

    List<ExecutionEntity> findByWorkflowIdOrderByStartedAtDesc(String workflowId, Pageable pageable);

    long countByStatus(String status);

    @Query("select e from ExecutionEntity e where (:workflowId is null or e.workflowId = :workflowId)"
            + " and (:status is null or e.status = :status) and (:mode is null or e.runMode = :mode)")
    Page<ExecutionEntity> search(@Param("workflowId") String workflowId, @Param("status") String status,
                                 @Param("mode") String mode, Pageable pageable);

    @Query("select e.workflowId, e.workflowName, e.status, e.runMode, e.startedAt, e.durationMs"
            + " from ExecutionEntity e where e.startedAt >= :since and e.status <> 'WAITING'")
    List<Object[]> statsSince(@Param("since") LocalDateTime since);

    List<ExecutionEntity> findByStatusOrderByStartedAtDesc(String status, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from ExecutionEntity e where e.id = :id")
    Optional<ExecutionEntity> lockById(@Param("id") String id);

    interface DueWait {
        String getId();
        String getWaitId();
    }

    @Query("select e.id as id, e.waitId as waitId from ExecutionEntity e"
            + " where e.status = 'WAITING' and e.approvalReadyAt is null and e.resumeAt <= :now"
            + " order by e.resumeAt, e.id")
    List<DueWait> dueWaits(@Param("now") Instant now, Pageable pageable);

    @Query("select e.id from ExecutionEntity e where e.approvalReadyAt <= :now order by e.approvalReadyAt, e.id")
    List<String> readyApprovals(@Param("now") Instant now, Pageable pageable);

    @Transactional
    @Modifying
    @Query("update ExecutionEntity e set e.approvalDecisionJson = :decision, e.approvalReadyAt = :now"
            + " where e.id = :id and e.waitId = :waitId and e.approvalReadyAt is not null"
            + " and e.approvalDecisionJson is null and e.resumeAt > :now")
    int decideApproval(@Param("id") String id, @Param("waitId") String waitId,
                       @Param("decision") String decision, @Param("now") Instant now);

    @Transactional
    @Modifying
    @Query("delete from ExecutionEntity e where e.startedAt < :before and e.status <> 'WAITING'")
    int deleteOlderThan(@Param("before") LocalDateTime before);

    @Transactional
    @Modifying
    @Query("delete from ExecutionEntity e where e.workflowId = :workflowId")
    int deleteByWorkflowId(@Param("workflowId") String workflowId);
}
