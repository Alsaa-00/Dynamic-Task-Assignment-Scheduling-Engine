package com.taskengine.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Centralized Configuration for the Weighted Assignment Heuristic.
 *
 * Scoring Formula:
 * Suitability Score = (skillWeight * Skill Score)
 *                   + (workloadWeight * Workload Score)
 *                   + (availabilityWeight * Availability Score)
 *                   + (reliabilityWeight * Reliability Score)
 *
 * All component scores are strictly normalized between 0.0 and 100.0.
 * Weights sum to 1.00.
 */
@Configuration
@ConfigurationProperties(prefix = "taskflow.assignment.weights")
public class AssignmentScoringConfig {

    public static final double DEFAULT_SKILL_WEIGHT = 0.40;
    public static final double DEFAULT_WORKLOAD_WEIGHT = 0.30;
    public static final double DEFAULT_AVAILABILITY_WEIGHT = 0.20;
    public static final double DEFAULT_RELIABILITY_WEIGHT = 0.10;

    private double skillWeight = DEFAULT_SKILL_WEIGHT;
    private double workloadWeight = DEFAULT_WORKLOAD_WEIGHT;
    private double availabilityWeight = DEFAULT_AVAILABILITY_WEIGHT;
    private double reliabilityWeight = DEFAULT_RELIABILITY_WEIGHT;

    private int agingThresholdCriticalMinutes = 15;
    private int agingThresholdHighHours = 2;
    private int agingThresholdMediumHours = 24;
    private int agingThresholdLowHours = 72;
    private int maxAgingScoreCap = 100;
    private boolean allowPriorityPromotion = false;
    private int maxPreemptionProgressPercent = 85;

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

    public int getAgingThresholdCriticalMinutes() { return agingThresholdCriticalMinutes; }
    public void setAgingThresholdCriticalMinutes(int val) { this.agingThresholdCriticalMinutes = val > 0 ? val : 15; }

    public int getAgingThresholdHighHours() { return agingThresholdHighHours; }
    public void setAgingThresholdHighHours(int val) { this.agingThresholdHighHours = val > 0 ? val : 2; }

    public int getAgingThresholdMediumHours() { return agingThresholdMediumHours; }
    public void setAgingThresholdMediumHours(int val) { this.agingThresholdMediumHours = val > 0 ? val : 24; }

    public int getAgingThresholdLowHours() { return agingThresholdLowHours; }
    public void setAgingThresholdLowHours(int val) { this.agingThresholdLowHours = val > 0 ? val : 72; }

    public int getMaxAgingScoreCap() { return maxAgingScoreCap; }
    public void setMaxAgingScoreCap(int val) { this.maxAgingScoreCap = val >= 10 ? val : 100; }

    public boolean isAllowPriorityPromotion() { return allowPriorityPromotion; }
    public void setAllowPriorityPromotion(boolean val) { this.allowPriorityPromotion = val; }

    public int getMaxPreemptionProgressPercent() { return maxPreemptionProgressPercent; }
    public void setMaxPreemptionProgressPercent(int val) { this.maxPreemptionProgressPercent = (val >= 10 && val <= 99) ? val : 85; }
}
