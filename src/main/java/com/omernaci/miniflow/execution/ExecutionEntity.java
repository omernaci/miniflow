package com.omernaci.miniflow.execution;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.Instant;
import java.time.LocalDateTime;

@Entity
@Table(name = "executions", indexes = {
        @Index(name = "idx_exec_started", columnList = "started_at"),
        @Index(name = "idx_exec_workflow", columnList = "workflow_id, started_at"),
        @Index(name = "idx_exec_resume", columnList = "status, resume_at"),
        @Index(name = "idx_exec_approval_ready", columnList = "status, approval_ready_at")
})
public class ExecutionEntity {

    @Id
    @Column(length = 36)
    private String id;

    @Column(name = "workflow_id", nullable = false, length = 100)
    private String workflowId;

    @Column(name = "workflow_name")
    private String workflowName;

    @Column(name = "run_mode", nullable = false, length = 20)
    private String runMode;

    @Column(nullable = false, length = 20)
    private String status;

    @Column(name = "started_at", nullable = false)
    private LocalDateTime startedAt;

    @Column(name = "duration_ms", nullable = false)
    private long durationMs;

    @Column(name = "trigger_json", columnDefinition = "text")
    private String triggerJson;

    @Column(name = "steps_json", columnDefinition = "text")
    private String stepsJson;

    @Column(name = "wait_id", length = 36)
    private String waitId;

    @Column(name = "waiting_node_id")
    private String waitingNodeId;

    @Column(name = "resume_at")
    private Instant resumeAt;

    @Column(name = "checkpoint_json", columnDefinition = "text")
    private String checkpointJson;

    @Column(name = "approval_ready_at")
    private Instant approvalReadyAt;

    @Column(name = "approval_expires_at")
    private Instant approvalExpiresAt;

    @Column(name = "approval_decision_json", columnDefinition = "text")
    private String approvalDecisionJson;

    protected ExecutionEntity() {
    }

    ExecutionEntity(Execution execution, String triggerJson, String stepsJson, String checkpointJson) {
        this.id = execution.id();
        this.workflowId = execution.workflowId();
        this.workflowName = execution.workflowName();
        this.runMode = execution.mode();
        this.status = execution.status();
        this.startedAt = execution.startedAt();
        this.durationMs = execution.durationMs();
        this.triggerJson = triggerJson;
        this.stepsJson = stepsJson;
        this.checkpointJson = checkpointJson;
        if (execution.waiting() != null) {
            this.waitId = execution.waiting().id();
            this.waitingNodeId = execution.waiting().nodeId();
            this.resumeAt = execution.waiting().resumeAt();
        }
    }

    public String getId() { return id; }
    public String getWorkflowId() { return workflowId; }
    public String getWorkflowName() { return workflowName; }
    public String getRunMode() { return runMode; }
    public String getStatus() { return status; }
    public LocalDateTime getStartedAt() { return startedAt; }
    public long getDurationMs() { return durationMs; }
    public String getTriggerJson() { return triggerJson; }
    public String getStepsJson() { return stepsJson; }
    public String getWaitId() { return waitId; }
    public String getWaitingNodeId() { return waitingNodeId; }
    public Instant getResumeAt() { return resumeAt; }
    public String getCheckpointJson() { return checkpointJson; }

    Instant getApprovalReadyAt() { return approvalReadyAt; }
    Instant getApprovalExpiresAt() { return approvalExpiresAt; }
    String getApprovalDecisionJson() { return approvalDecisionJson; }

    void scheduleApproval(Instant readyAt, Instant expiresAt) {
        approvalReadyAt = readyAt;
        approvalExpiresAt = expiresAt;
    }

    void markApprovalSent() {
        approvalReadyAt = approvalExpiresAt;
    }
}
