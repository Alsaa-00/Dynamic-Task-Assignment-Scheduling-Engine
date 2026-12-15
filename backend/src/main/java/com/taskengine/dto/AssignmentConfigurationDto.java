package com.taskengine.dto;

import java.time.LocalDateTime;

public class AssignmentConfigurationDto {
    private double skillWeight;
    private double workloadWeight;
    private double availabilityWeight;
    private double reliabilityWeight;
    private int agingThresholdCriticalMinutes = 15;
    private int agingThresholdHighHours = 2;
    private int agingThresholdMediumHours = 24;
    private int agingThresholdLowHours = 72;
    private int preemptionTimeoutMinutes = 30;
    private int defaultMaxEmployeeWorkload = 40;
    private boolean allowPriorityPromotion = false;
    private int maxAgingScoreCap = 100;
    private int maxPreemptionProgressPercent = 85;
    private boolean emergencyImmediateReassignment = true;
    private boolean autoResumeOnAvailability = true;
    private boolean enableDeadlineAlerts = true;
    private boolean enableAgingAlerts = true;
    private int upcomingDeadlineWindowHours = 24;
    private LocalDateTime updatedAt;
    private String updatedBy;

    public AssignmentConfigurationDto() {}

    public AssignmentConfigurationDto(double skillWeight, double workloadWeight,
                                    double availabilityWeight, double reliabilityWeight,
                                    LocalDateTime updatedAt, String updatedBy) {
        this.skillWeight = skillWeight;
        this.workloadWeight = workloadWeight;
        this.availabilityWeight = availabilityWeight;
        this.reliabilityWeight = reliabilityWeight;
        this.updatedAt = updatedAt;
        this.updatedBy = updatedBy;
    }

    public AssignmentConfigurationDto(double skillWeight, double workloadWeight,
                                    double availabilityWeight, double reliabilityWeight,
                                    int agingThresholdCriticalMinutes, int agingThresholdHighHours,
                                    int agingThresholdMediumHours, int agingThresholdLowHours,
                                    LocalDateTime updatedAt, String updatedBy) {
        this(skillWeight, workloadWeight, availabilityWeight, reliabilityWeight,
             agingThresholdCriticalMinutes, agingThresholdHighHours,
             agingThresholdMediumHours, agingThresholdLowHours, 30,
             updatedAt, updatedBy);
    }

    public AssignmentConfigurationDto(double skillWeight, double workloadWeight,
                                    double availabilityWeight, double reliabilityWeight,
                                    int agingThresholdCriticalMinutes, int agingThresholdHighHours,
                                    int agingThresholdMediumHours, int agingThresholdLowHours,
                                    int preemptionTimeoutMinutes,
                                    LocalDateTime updatedAt, String updatedBy) {
        this.skillWeight = skillWeight;
        this.workloadWeight = workloadWeight;
        this.availabilityWeight = availabilityWeight;
        this.reliabilityWeight = reliabilityWeight;
        this.agingThresholdCriticalMinutes = agingThresholdCriticalMinutes > 0 ? agingThresholdCriticalMinutes : 15;
        this.agingThresholdHighHours = agingThresholdHighHours > 0 ? agingThresholdHighHours : 2;
        this.agingThresholdMediumHours = agingThresholdMediumHours > 0 ? agingThresholdMediumHours : 24;
        this.agingThresholdLowHours = agingThresholdLowHours > 0 ? agingThresholdLowHours : 72;
        this.preemptionTimeoutMinutes = preemptionTimeoutMinutes > 0 ? preemptionTimeoutMinutes : 30;
        this.updatedAt = updatedAt;
        this.updatedBy = updatedBy;
    }

    public boolean isValid() {
        if (skillWeight < 0 || workloadWeight < 0 || availabilityWeight < 0 || reliabilityWeight < 0) {
            return false;
        }
        double sum = skillWeight + workloadWeight + availabilityWeight + reliabilityWeight;
        // Accept either sum of 1.0 (decimals) or sum of 100.0 (percentages)
        if (!(Math.abs(sum - 1.0) < 0.005 || Math.abs(sum - 100.0) < 0.5)) {
            return false;
        }
        if (agingThresholdCriticalMinutes < 1 || agingThresholdHighHours < 1 || agingThresholdMediumHours < 1 || agingThresholdLowHours < 1) {
            return false;
        }
        if (preemptionTimeoutMinutes < 1 || preemptionTimeoutMinutes > 1440) return false;
        if (defaultMaxEmployeeWorkload < 1 || defaultMaxEmployeeWorkload > 168) return false;
        if (maxAgingScoreCap < 10 || maxAgingScoreCap > 500) return false;
        if (maxPreemptionProgressPercent < 10 || maxPreemptionProgressPercent > 99) return false;
        if (upcomingDeadlineWindowHours < 1 || upcomingDeadlineWindowHours > 168) return false;
        return true;
    }

    public void normalizeToDecimal() {
        double sum = skillWeight + workloadWeight + availabilityWeight + reliabilityWeight;
        if (Math.abs(sum - 100.0) < 0.5) {
            skillWeight = Math.round((skillWeight / 100.0) * 100.0) / 100.0;
            workloadWeight = Math.round((workloadWeight / 100.0) * 100.0) / 100.0;
            availabilityWeight = Math.round((availabilityWeight / 100.0) * 100.0) / 100.0;
            reliabilityWeight = Math.round((reliabilityWeight / 100.0) * 100.0) / 100.0;
        }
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

    public int getDefaultMaxEmployeeWorkload() { return defaultMaxEmployeeWorkload; }
    public void setDefaultMaxEmployeeWorkload(int val) { this.defaultMaxEmployeeWorkload = val; }

    public boolean isAllowPriorityPromotion() { return allowPriorityPromotion; }
    public void setAllowPriorityPromotion(boolean val) { this.allowPriorityPromotion = val; }

    public int getMaxAgingScoreCap() { return maxAgingScoreCap; }
    public void setMaxAgingScoreCap(int val) { this.maxAgingScoreCap = val; }

    public int getMaxPreemptionProgressPercent() { return maxPreemptionProgressPercent; }
    public void setMaxPreemptionProgressPercent(int val) { this.maxPreemptionProgressPercent = val; }

    public boolean isEmergencyImmediateReassignment() { return emergencyImmediateReassignment; }
    public void setEmergencyImmediateReassignment(boolean val) { this.emergencyImmediateReassignment = val; }

    public boolean isAutoResumeOnAvailability() { return autoResumeOnAvailability; }
    public void setAutoResumeOnAvailability(boolean val) { this.autoResumeOnAvailability = val; }

    public boolean isEnableDeadlineAlerts() { return enableDeadlineAlerts; }
    public void setEnableDeadlineAlerts(boolean val) { this.enableDeadlineAlerts = val; }

    public boolean isEnableAgingAlerts() { return enableAgingAlerts; }
    public void setEnableAgingAlerts(boolean val) { this.enableAgingAlerts = val; }

    public int getUpcomingDeadlineWindowHours() { return upcomingDeadlineWindowHours; }
    public void setUpcomingDeadlineWindowHours(int val) { this.upcomingDeadlineWindowHours = val; }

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

    public int getAgingThresholdCriticalMinutes() { return agingThresholdCriticalMinutes; }
    public void setAgingThresholdCriticalMinutes(int val) { this.agingThresholdCriticalMinutes = val; }

    public int getAgingThresholdHighHours() { return agingThresholdHighHours; }
    public void setAgingThresholdHighHours(int val) { this.agingThresholdHighHours = val; }

    public int getAgingThresholdMediumHours() { return agingThresholdMediumHours; }
    public void setAgingThresholdMediumHours(int val) { this.agingThresholdMediumHours = val; }

    public int getAgingThresholdLowHours() { return agingThresholdLowHours; }
    public void setAgingThresholdLowHours(int val) { this.agingThresholdLowHours = val; }

    public int getPreemptionTimeoutMinutes() { return preemptionTimeoutMinutes > 0 ? preemptionTimeoutMinutes : 30; }
    public void setPreemptionTimeoutMinutes(int val) { this.preemptionTimeoutMinutes = val > 0 ? val : 30; }
}
