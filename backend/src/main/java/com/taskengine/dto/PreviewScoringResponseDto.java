package com.taskengine.dto;

import java.util.ArrayList;
import java.util.List;

public class PreviewScoringResponseDto {
    private int taskId;
    private String taskTitle;
    private String requiredSkill;
    private int durationHours;
    private String priority;
    private String deadline;
    private List<EmployeeCandidateDto> candidateRankings = new ArrayList<>();

    public PreviewScoringResponseDto() {}

    public PreviewScoringResponseDto(int taskId, String taskTitle, String requiredSkill,
                                    int durationHours, String priority, String deadline,
                                    List<EmployeeCandidateDto> candidateRankings) {
        this.taskId = taskId;
        this.taskTitle = taskTitle;
        this.requiredSkill = requiredSkill;
        this.durationHours = durationHours;
        this.priority = priority;
        this.deadline = deadline;
        this.candidateRankings = candidateRankings != null ? candidateRankings : new ArrayList<>();
    }

    public int getTaskId() {
        return taskId;
    }

    public void setTaskId(int taskId) {
        this.taskId = taskId;
    }

    public String getTaskTitle() {
        return taskTitle;
    }

    public void setTaskTitle(String taskTitle) {
        this.taskTitle = taskTitle;
    }

    public String getRequiredSkill() {
        return requiredSkill;
    }

    public void setRequiredSkill(String requiredSkill) {
        this.requiredSkill = requiredSkill;
    }

    public int getDurationHours() {
        return durationHours;
    }

    public void setDurationHours(int durationHours) {
        this.durationHours = durationHours;
    }

    public String getPriority() {
        return priority;
    }

    public void setPriority(String priority) {
        this.priority = priority;
    }

    public String getDeadline() {
        return deadline;
    }

    public void setDeadline(String deadline) {
        this.deadline = deadline;
    }

    public List<EmployeeCandidateDto> getCandidateRankings() {
        return candidateRankings;
    }

    public void setCandidateRankings(List<EmployeeCandidateDto> candidateRankings) {
        this.candidateRankings = candidateRankings;
    }
}
