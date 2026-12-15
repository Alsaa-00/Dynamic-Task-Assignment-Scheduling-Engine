package com.taskengine.model;

import javax.persistence.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "assignment_configuration")
public class AssignmentConfiguration {

    @Id
    private Integer id = 1;

    @Column(name = "skill_weight", nullable = false)
    private double skillWeight = 0.40;

    @Column(name = "workload_weight", nullable = false)
    private double workloadWeight = 0.30;

    @Column(name = "availability_weight", nullable = false)
    private double availabilityWeight = 0.20;

    @Column(name = "reliability_weight", nullable = false)
    private double reliabilityWeight = 0.10;

    @Column(name = "aging_critical_min")
    private Integer agingThresholdCriticalMinutes = 15;

    @Column(name = "aging_high_hours")
    private Integer agingThresholdHighHours = 2;

    @Column(name = "aging_medium_hours")
    private Integer agingThresholdMediumHours = 24;

    @Column(name = "aging_low_hours")
    private Integer agingThresholdLowHours = 72;

    @Column(name = "preemption_timeout_min")
    private Integer preemptionTimeoutMinutes = 30;

    @Column(name = "default_max_workload")
    private Integer defaultMaxEmployeeWorkload = 40;

    @Column(name = "allow_priority_promotion")
    private Boolean allowPriorityPromotion = false;

    @Column(name = "max_aging_score_cap")
    private Integer maxAgingScoreCap = 100;

    @Column(name = "max_preemption_progress_pct")
    private Integer maxPreemptionProgressPercent = 85;

    @Column(name = "emergency_immediate_reassignment")
    private Boolean emergencyImmediateReassignment = true;

    @Column(name = "auto_resume_on_availability")
    private Boolean autoResumeOnAvailability = true;

    @Column(name = "enable_deadline_alerts")
    private Boolean enableDeadlineAlerts = true;

    @Column(name = "enable_aging_alerts")
    private Boolean enableAgingAlerts = true;

    @Column(name = "upcoming_deadline_window_hours")
    private Integer upcomingDeadlineWindowHours = 24;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @Column(name = "updated_by")
    private String updatedBy;

    public AssignmentConfiguration() {}

    public AssignmentConfiguration(Integer id, double skillWeight, double workloadWeight,
                                   double availabilityWeight, double reliabilityWeight,
                                   LocalDateTime updatedAt, String updatedBy) {
        this.id = id;
        this.skillWeight = skillWeight;
        this.workloadWeight = workloadWeight;
        this.availabilityWeight = availabilityWeight;
        this.reliabilityWeight = reliabilityWeight;
        this.updatedAt = updatedAt;
        this.updatedBy = updatedBy;
    }

    public Integer getId() {
        return id;
    }

    public void setId(Integer id) {
        this.id = id;
    }

    public double getSkillWeight() {
        return skillWeight;
    }

    public void setSkillWeight(double skillWeight) {
        this.skillWeight = skillWeight;
    }

    public double getWorkloadWeight() {
        return workloadWeight;
    }

    public void setWorkloadWeight(double workloadWeight) {
        this.workloadWeight = workloadWeight;
    }

    public double getAvailabilityWeight() {
        return availabilityWeight;
    }

    public void setAvailabilityWeight(double availabilityWeight) {
        this.availabilityWeight = availabilityWeight;
    }

    public double getReliabilityWeight() {
        return reliabilityWeight;
    }

    public void setReliabilityWeight(double reliabilityWeight) {
        this.reliabilityWeight = reliabilityWeight;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }

    public String getUpdatedBy() {
        return updatedBy;
    }

    public void setUpdatedBy(String updatedBy) {
        this.updatedBy = updatedBy;
    }

    public int getAgingThresholdCriticalMinutes() { return agingThresholdCriticalMinutes != null ? agingThresholdCriticalMinutes : 15; }
    public void setAgingThresholdCriticalMinutes(Integer val) { this.agingThresholdCriticalMinutes = val != null ? val : 15; }

    public int getAgingThresholdHighHours() { return agingThresholdHighHours != null ? agingThresholdHighHours : 2; }
    public void setAgingThresholdHighHours(Integer val) { this.agingThresholdHighHours = val != null ? val : 2; }

    public int getAgingThresholdMediumHours() { return agingThresholdMediumHours != null ? agingThresholdMediumHours : 24; }
    public void setAgingThresholdMediumHours(Integer val) { this.agingThresholdMediumHours = val != null ? val : 24; }

    public int getAgingThresholdLowHours() { return agingThresholdLowHours != null ? agingThresholdLowHours : 72; }
    public void setAgingThresholdLowHours(Integer val) { this.agingThresholdLowHours = val != null ? val : 72; }

    public int getPreemptionTimeoutMinutes() { return preemptionTimeoutMinutes != null ? preemptionTimeoutMinutes : 30; }
    public void setPreemptionTimeoutMinutes(Integer val) { this.preemptionTimeoutMinutes = (val != null && val > 0) ? val : 30; }

    public int getDefaultMaxEmployeeWorkload() { return defaultMaxEmployeeWorkload != null ? defaultMaxEmployeeWorkload : 40; }
    public void setDefaultMaxEmployeeWorkload(Integer val) { this.defaultMaxEmployeeWorkload = (val != null && val > 0) ? val : 40; }

    public boolean isAllowPriorityPromotion() { return Boolean.TRUE.equals(allowPriorityPromotion); }
    public void setAllowPriorityPromotion(Boolean val) { this.allowPriorityPromotion = val != null ? val : false; }

    public int getMaxAgingScoreCap() { return maxAgingScoreCap != null ? maxAgingScoreCap : 100; }
    public void setMaxAgingScoreCap(Integer val) { this.maxAgingScoreCap = (val != null && val > 0) ? val : 100; }

    public int getMaxPreemptionProgressPercent() { return maxPreemptionProgressPercent != null ? maxPreemptionProgressPercent : 85; }
    public void setMaxPreemptionProgressPercent(Integer val) { this.maxPreemptionProgressPercent = (val != null && val > 0) ? val : 85; }

    public boolean isEmergencyImmediateReassignment() { return emergencyImmediateReassignment == null || emergencyImmediateReassignment; }
    public void setEmergencyImmediateReassignment(Boolean val) { this.emergencyImmediateReassignment = val != null ? val : true; }

    public boolean isAutoResumeOnAvailability() { return autoResumeOnAvailability == null || autoResumeOnAvailability; }
    public void setAutoResumeOnAvailability(Boolean val) { this.autoResumeOnAvailability = val != null ? val : true; }

    public boolean isEnableDeadlineAlerts() { return enableDeadlineAlerts == null || enableDeadlineAlerts; }
    public void setEnableDeadlineAlerts(Boolean val) { this.enableDeadlineAlerts = val != null ? val : true; }

    public boolean isEnableAgingAlerts() { return enableAgingAlerts == null || enableAgingAlerts; }
    public void setEnableAgingAlerts(Boolean val) { this.enableAgingAlerts = val != null ? val : true; }

    public int getUpcomingDeadlineWindowHours() { return upcomingDeadlineWindowHours != null ? upcomingDeadlineWindowHours : 24; }
    public void setUpcomingDeadlineWindowHours(Integer val) { this.upcomingDeadlineWindowHours = (val != null && val > 0) ? val : 24; }
}
