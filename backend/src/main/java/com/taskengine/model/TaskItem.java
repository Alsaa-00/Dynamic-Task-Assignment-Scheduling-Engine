package com.taskengine.model;

import javax.persistence.Column;
import javax.persistence.Entity;
import javax.persistence.GeneratedValue;
import javax.persistence.GenerationType;
import javax.persistence.Id;
import javax.persistence.Table;
import javax.persistence.Transient;
import javax.persistence.Version;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

@Entity
@Table(name = "tasks")
public class TaskItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private int id;

    @Column(nullable = false)
    private String title;

    @Column(length = 2000)
    private String description;

    @Column(name = "required_skill", nullable = false)
    private String requiredSkill;

    private String priority = "Medium";

    @Column(name = "duration_hours", nullable = false)
    private Integer durationHours = 2;

    @Column(name = "remaining_duration_hours")
    private Integer remainingDurationHours;

    @Column(name = "progress_percentage")
    private Integer progressPercentage = 0;

    private String deadline;

    @Column(nullable = false)
    private String status = "Pending";

    @Column(name = "assigned_employee_id")
    private Integer assignedEmployeeId;

    @Column(name = "assigned_employee_name")
    private String assignedEmployeeName;

    @Column(name = "completion_notes", length = 2000)
    private String completionNotes;

    @Column(name = "created_at")
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "started_at")
    private LocalDateTime startedAt;

    @Column(name = "completed_at")
    private LocalDateTime completedAt;

    @Column(name = "paused_at")
    private LocalDateTime pausedAt;

    @Column(name = "resumed_at")
    private LocalDateTime resumedAt;

    @Column(name = "preempted_by_task_id")
    private Integer preemptedByTaskId;

    @Column(name = "preempted_by_task_title")
    private String preemptedByTaskTitle;

    @Column(name = "preemption_message", length = 1000)
    private String preemptionMessage;

    @Column(name = "preemption_count")
    private Integer preemptionCount = 0;

    @Column(name = "preempted_at")
    private LocalDateTime preemptedAt;

    @Column(name = "reassignment_deadline")
    private LocalDateTime reassignmentDeadline;

    @Column(name = "original_employee_id")
    private Integer originalEmployeeId;

    @Column(name = "original_employee_name")
    private String originalEmployeeName;

    @Column(name = "reassignment_reason")
    private String reassignmentReason; // TIMEOUT, EMERGENCY, MANUAL

    @Column(name = "reassignment_status")
    private String reassignmentStatus; // WAITING, REASSIGNED, RESUMED_ORIGINAL, NO_REPLACEMENT

    @Column(name = "is_interruptible")
    private Boolean interruptible = true;

    @Column(name = "last_action_at")
    private LocalDateTime lastActionAt = LocalDateTime.now();

    @Column(name = "replacement_employee_id")
    private Integer replacementEmployeeId;

    @Column(name = "replacement_employee_name")
    private String replacementEmployeeName;

    @Version
    private Long version = 0L;

    public TaskItem() {}

    public TaskItem(int id, String title, String requiredSkill,
                    String priority, int durationHours,
                    String deadline, String status) {
        this.id = id;
        this.title = title;
        this.requiredSkill = requiredSkill;
        this.priority = priority;
        this.durationHours = durationHours;
        this.remainingDurationHours = durationHours;
        this.deadline = deadline;
        this.status = status;
        this.createdAt = LocalDateTime.now();
    }

    public int getId() { return id; }
    public void setId(int id) { this.id = id; }

    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }

    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }

    public String getRequiredSkill() { return requiredSkill; }
    public void setRequiredSkill(String requiredSkill) {
        this.requiredSkill = requiredSkill;
    }

    public String getPriority() { return priority; }
    public void setPriority(String priority) { this.priority = priority; }

    public int getDurationHours() { return durationHours != null ? durationHours : 2; }
    public void setDurationHours(Integer durationHours) {
        this.durationHours = (durationHours != null) ? durationHours : 2;
        if (this.remainingDurationHours == null) {
            this.remainingDurationHours = this.durationHours;
        }
    }

    public int getRemainingDurationHours() {
        return remainingDurationHours != null ? remainingDurationHours : getDurationHours();
    }
    public void setRemainingDurationHours(Integer remainingDurationHours) {
        this.remainingDurationHours = remainingDurationHours;
    }

    public int getProgressPercentage() {
        return progressPercentage != null ? progressPercentage : 0;
    }
    public void setProgressPercentage(Integer progressPercentage) {
        this.progressPercentage = (progressPercentage != null) ? progressPercentage : 0;
    }

    public String getDeadline() { return deadline; }
    public void setDeadline(String deadline) { this.deadline = deadline; }

    public void setDeadline(LocalDate deadlineDate) {
        this.deadline = (deadlineDate != null) ? deadlineDate.toString() : null;
    }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public Integer getAssignedEmployeeId() { return assignedEmployeeId; }
    public void setAssignedEmployeeId(Integer assignedEmployeeId) {
        this.assignedEmployeeId = assignedEmployeeId;
    }

    public String getAssignedEmployeeName() { return assignedEmployeeName; }
    public void setAssignedEmployeeName(String assignedEmployeeName) {
        this.assignedEmployeeName = assignedEmployeeName;
    }

    public String getCompletionNotes() { return completionNotes; }
    public void setCompletionNotes(String completionNotes) { this.completionNotes = completionNotes; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }

    public LocalDateTime getStartedAt() { return startedAt; }
    public void setStartedAt(LocalDateTime startedAt) { this.startedAt = startedAt; }

    public LocalDateTime getCompletedAt() { return completedAt; }
    public void setCompletedAt(LocalDateTime completedAt) { this.completedAt = completedAt; }

    public LocalDateTime getPausedAt() { return pausedAt; }
    public void setPausedAt(LocalDateTime pausedAt) { this.pausedAt = pausedAt; }

    public LocalDateTime getResumedAt() { return resumedAt; }
    public void setResumedAt(LocalDateTime resumedAt) { this.resumedAt = resumedAt; }

    public Integer getPreemptedByTaskId() { return preemptedByTaskId; }
    public void setPreemptedByTaskId(Integer preemptedByTaskId) { this.preemptedByTaskId = preemptedByTaskId; }

    public String getPreemptedByTaskTitle() { return preemptedByTaskTitle; }
    public void setPreemptedByTaskTitle(String preemptedByTaskTitle) { this.preemptedByTaskTitle = preemptedByTaskTitle; }

    public String getPreemptionMessage() { return preemptionMessage; }
    public void setPreemptionMessage(String preemptionMessage) { this.preemptionMessage = preemptionMessage; }

    public int getPreemptionCount() { return preemptionCount != null ? preemptionCount : 0; }
    public void setPreemptionCount(Integer preemptionCount) { this.preemptionCount = preemptionCount != null ? preemptionCount : 0; }

    @Transient
    public String getDeadlineRisk() {
        if ("Completed".equalsIgnoreCase(status)) {
            return "On Track";
        }
        if (deadline == null || deadline.isBlank()) {
            return "On Track";
        }
        try {
            LocalDate dl = LocalDate.parse(deadline.trim());
            LocalDate today = LocalDate.now();
            if (dl.isBefore(today)) {
                return "Overdue";
            }
            long days = ChronoUnit.DAYS.between(today, dl);
            long workingHoursAvailable = Math.max(1, days) * 8;
            int remaining = (remainingDurationHours != null && remainingDurationHours > 0)
                    ? remainingDurationHours : (durationHours != null ? durationHours : 2);
            if (remaining > workingHoursAvailable || (days <= 1 && remaining > 4)) {
                return "At Risk";
            }
            return "On Track";
        } catch (Exception e) {
            return "On Track";
        }
    }

    @Transient
    public long getWaitingDurationMinutes() {
        if (!"Pending".equalsIgnoreCase(status) && !"Unassigned".equalsIgnoreCase(status)) {
            return 0L;
        }
        LocalDateTime start = (createdAt != null) ? createdAt : LocalDateTime.now();
        long mins = ChronoUnit.MINUTES.between(start, LocalDateTime.now());
        return Math.max(0L, mins);
    }

    @Transient
    public String getWaitingDurationFormatted() {
        if (!"Pending".equalsIgnoreCase(status) && !"Unassigned".equalsIgnoreCase(status)) {
            return "-";
        }
        long mins = getWaitingDurationMinutes();
        if (mins < 60) {
            return mins + "m";
        }
        long hours = mins / 60;
        long remMins = mins % 60;
        if (hours < 24) {
            return hours + "h " + remMins + "m";
        }
        long days = hours / 24;
        long remHours = hours % 24;
        return days + "d " + remHours + "h";
    }

    @Transient
    public String getAgingStatus() {
        return computeAgingStatus(15, 2, 24, 72);
    }

    @Transient
    public String computeAgingStatus(int critMin, int highHr, int medHr, int lowHr) {
        if (!"Pending".equalsIgnoreCase(status) && !"Unassigned".equalsIgnoreCase(status)) {
            return "Normal";
        }
        long mins = getWaitingDurationMinutes();
        String prio = (priority != null) ? priority.trim().toUpperCase() : "MEDIUM";
        long slaMins;
        switch (prio) {
            case "CRITICAL": slaMins = Math.max(1, critMin); break;
            case "HIGH": slaMins = Math.max(1, highHr) * 60L; break;
            case "LOW": slaMins = Math.max(1, lowHr) * 60L; break;
            case "MEDIUM":
            default: slaMins = Math.max(1, medHr) * 60L; break;
        }
        if (mins >= slaMins * 2) return "Critical Aging";
        if (mins >= slaMins) return "Attention Required";
        if (mins >= Math.max(1L, slaMins / 2)) return "Aging";
        return "Normal";
    }

    @Transient
    public double getAgingScore() {
        return computeAgingScore(15, 2, 24, 72);
    }

    @Transient
    public double computeAgingScore(int critMin, int highHr, int medHr, int lowHr) {
        if (!"Pending".equalsIgnoreCase(status) && !"Unassigned".equalsIgnoreCase(status)) {
            return 0.0;
        }
        String prio = (priority != null) ? priority.trim().toUpperCase() : "MEDIUM";
        double basePrioScore;
        double slaMinutes;
        switch (prio) {
            case "CRITICAL": basePrioScore = 100.0; slaMinutes = Math.max(1, critMin); break;
            case "HIGH": basePrioScore = 75.0; slaMinutes = Math.max(1, highHr) * 60.0; break;
            case "LOW": basePrioScore = 25.0; slaMinutes = Math.max(1, lowHr) * 60.0; break;
            case "MEDIUM": default: basePrioScore = 50.0; slaMinutes = Math.max(1, medHr) * 60.0; break;
        }

        long mins = getWaitingDurationMinutes();
        double waitFactor = Math.min(40.0, (mins / slaMinutes) * 20.0);

        double proximityFactor = 0.0;
        if (deadline != null && !deadline.isBlank()) {
            try {
                LocalDate dl = LocalDate.parse(deadline.trim());
                long days = ChronoUnit.DAYS.between(LocalDate.now(), dl);
                if (days <= 0) proximityFactor = 20.0;
                else if (days <= 7) proximityFactor = (7 - days) * 2.5;
            } catch (Exception ignored) {}
        }

        double total = basePrioScore + waitFactor + proximityFactor;
        return Math.round(Math.min(160.0, total) * 10.0) / 10.0;
    }

    @Transient
    public String getAgingWarning() {
        String aging = getAgingStatus();
        if ("Critical Aging".equalsIgnoreCase(aging)) {
            return "Severe SLA breach: Pending waiting duration exceeded 2x SLA limit.";
        }
        if ("Attention Required".equalsIgnoreCase(aging)) {
            return "SLA threshold exceeded: Task requires prompt allocation.";
        }
        if ("Aging".equalsIgnoreCase(aging)) {
            return "Approaching SLA limit: 50%+ of threshold elapsed.";
        }
        return "Within normal SLA parameters.";
    }

    public LocalDateTime getPreemptedAt() { return preemptedAt; }
    public void setPreemptedAt(LocalDateTime preemptedAt) { this.preemptedAt = preemptedAt; }

    public LocalDateTime getReassignmentDeadline() { return reassignmentDeadline; }
    public void setReassignmentDeadline(LocalDateTime reassignmentDeadline) { this.reassignmentDeadline = reassignmentDeadline; }

    public Integer getOriginalEmployeeId() { return originalEmployeeId; }
    public void setOriginalEmployeeId(Integer originalEmployeeId) { this.originalEmployeeId = originalEmployeeId; }

    public String getOriginalEmployeeName() { return originalEmployeeName; }
    public void setOriginalEmployeeName(String originalEmployeeName) { this.originalEmployeeName = originalEmployeeName; }

    public String getReassignmentReason() { return reassignmentReason; }
    public void setReassignmentReason(String reassignmentReason) { this.reassignmentReason = reassignmentReason; }

    public String getReassignmentStatus() { return reassignmentStatus; }
    public void setReassignmentStatus(String reassignmentStatus) { this.reassignmentStatus = reassignmentStatus; }

    public Integer getReplacementEmployeeId() { return replacementEmployeeId; }
    public void setReplacementEmployeeId(Integer replacementEmployeeId) { this.replacementEmployeeId = replacementEmployeeId; }

    public String getReplacementEmployeeName() { return replacementEmployeeName; }
    public void setReplacementEmployeeName(String replacementEmployeeName) { this.replacementEmployeeName = replacementEmployeeName; }

    @Transient
    public long getReassignmentCountdownSeconds() {
        if (!"Paused".equalsIgnoreCase(status) && !"PREEMPTED".equalsIgnoreCase(status)) {
            return 0L;
        }
        if (reassignmentDeadline == null) {
            return 0L;
        }
        long secs = ChronoUnit.SECONDS.between(LocalDateTime.now(), reassignmentDeadline);
        return Math.max(0L, secs);
    }

    @Transient
    public String getReassignmentCountdownFormatted() {
        if (!"Paused".equalsIgnoreCase(status) && !"PREEMPTED".equalsIgnoreCase(status)) {
            return "-";
        }
        if (reassignmentDeadline == null) {
            return "-";
        }
        long secs = ChronoUnit.SECONDS.between(LocalDateTime.now(), reassignmentDeadline);
        if (secs <= 0) {
            return "Expired (Reassigning)";
        }
        long mins = secs / 60;
        long remSecs = secs % 60;
        if (mins < 60) {
            return String.format("%02dm %02ds", mins, remSecs);
        }
        long hours = mins / 60;
        long remMins = mins % 60;
        return String.format("%02dh %02dm", hours, remMins);
    }

    @Transient
    public long getPreemptionWaitingMinutes() {
        if (!"Paused".equalsIgnoreCase(status) && !"PREEMPTED".equalsIgnoreCase(status)) {
            return 0L;
        }
        LocalDateTime start = (preemptedAt != null) ? preemptedAt : pausedAt;
        if (start == null) return 0L;
        return Math.max(0L, ChronoUnit.MINUTES.between(start, LocalDateTime.now()));
    }

    @Transient
    public String getPreemptionWaitingFormatted() {
        if (!"Paused".equalsIgnoreCase(status) && !"PREEMPTED".equalsIgnoreCase(status)) {
            return "-";
        }
        long mins = getPreemptionWaitingMinutes();
        if (mins < 60) {
            return mins + "m";
        }
        long hours = mins / 60;
        long remMins = mins % 60;
        return hours + "h " + remMins + "m";
    }

    public Long getVersion() { return version; }
    public void setVersion(Long version) { this.version = version; }

    public boolean isInterruptible() { return interruptible == null || interruptible; }
    public void setInterruptible(Boolean interruptible) { this.interruptible = (interruptible != null) ? interruptible : true; }

    public LocalDateTime getLastActionAt() { return lastActionAt != null ? lastActionAt : createdAt; }
    public void setLastActionAt(LocalDateTime lastActionAt) { this.lastActionAt = lastActionAt; }

    @Transient
    private Integer queuePosition;

    @Transient
    private String schedulingOutcome;

    @Transient
    private String schedulingMessage;

    public Integer getQueuePosition() { return queuePosition; }
    public void setQueuePosition(Integer queuePosition) { this.queuePosition = queuePosition; }

    public String getSchedulingOutcome() { return schedulingOutcome; }
    public void setSchedulingOutcome(String schedulingOutcome) { this.schedulingOutcome = schedulingOutcome; }

    public String getSchedulingMessage() { return schedulingMessage; }
    public void setSchedulingMessage(String schedulingMessage) { this.schedulingMessage = schedulingMessage; }

    @Transient
    public String getEffectivePriority() {
        String orig = priority != null ? priority : "Medium";
        if (!"Pending".equalsIgnoreCase(status)) return orig;
        String aging = getAgingStatus();
        if ("Critical Aging".equals(aging)) {
            if ("Low".equalsIgnoreCase(orig)) return "Medium";
            if ("Medium".equalsIgnoreCase(orig)) return "High";
            return "Critical";
        }
        return orig;
    }

    @Transient
    public boolean isPreempted() {
        return "Paused".equalsIgnoreCase(status) || "PREEMPTED".equalsIgnoreCase(status);
    }

    @Transient
    public String getPreemptionDisplayStatus() {
        String r = reassignmentStatus != null ? reassignmentStatus.trim().toUpperCase() : "";
        if ("REASSIGNED".equals(r)) return "Reassigned";
        if ("RESUMED_ORIGINAL".equals(r)) return "Resumed";
        if ("REASSIGNING".equals(r)) return "Reassignment in Progress";
        if ("NO_REPLACEMENT".equals(r)) return "Awaiting Reassignment";
        if ("WAITING".equals(r)) {
            if (preemptedByTaskId != null && !"EMERGENCY".equalsIgnoreCase(reassignmentReason)) {
                return "Waiting to Resume";
            }
            return "Awaiting Reassignment";
        }
        return isPreempted() ? "Waiting to Resume" : status;
    }
}
