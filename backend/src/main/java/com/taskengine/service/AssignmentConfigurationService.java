package com.taskengine.service;

import com.taskengine.config.AssignmentScoringConfig;
import com.taskengine.dto.AssignmentConfigurationDto;
import com.taskengine.dto.EmployeeCandidateDto;
import com.taskengine.dto.PreviewScoringResponseDto;
import com.taskengine.model.AssignmentConfiguration;
import com.taskengine.model.Employee;
import com.taskengine.model.TaskItem;
import com.taskengine.repository.AssignmentConfigurationRepository;
import com.taskengine.repository.EmployeeRepository;
import com.taskengine.repository.TaskItemRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.PostConstruct;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class AssignmentConfigurationService {

    private final AssignmentConfigurationRepository repository;
    private final AssignmentScoringConfig scoringConfig;
    private final TaskItemRepository taskRepository;
    private final EmployeeRepository employeeRepository;
    private final StreamService streamService;

    public AssignmentConfigurationService(AssignmentConfigurationRepository repository,
                                          AssignmentScoringConfig scoringConfig,
                                          TaskItemRepository taskRepository,
                                          EmployeeRepository employeeRepository,
                                          StreamService streamService) {
        this.repository = repository;
        this.scoringConfig = scoringConfig;
        this.taskRepository = taskRepository;
        this.employeeRepository = employeeRepository;
        this.streamService = streamService;
    }

    @PostConstruct
    public void init() {
        Optional<AssignmentConfiguration> existing = repository.findById(1);
        if (existing.isPresent()) {
            AssignmentConfiguration c = existing.get();
            scoringConfig.setSkillWeight(c.getSkillWeight());
            scoringConfig.setWorkloadWeight(c.getWorkloadWeight());
            scoringConfig.setAvailabilityWeight(c.getAvailabilityWeight());
            scoringConfig.setReliabilityWeight(c.getReliabilityWeight());
            scoringConfig.setAgingThresholdCriticalMinutes(c.getAgingThresholdCriticalMinutes());
            scoringConfig.setAgingThresholdHighHours(c.getAgingThresholdHighHours());
            scoringConfig.setAgingThresholdMediumHours(c.getAgingThresholdMediumHours());
            scoringConfig.setAgingThresholdLowHours(c.getAgingThresholdLowHours());
        } else {
            AssignmentConfiguration initial = new AssignmentConfiguration(
                    1,
                    AssignmentScoringConfig.DEFAULT_SKILL_WEIGHT,
                    AssignmentScoringConfig.DEFAULT_WORKLOAD_WEIGHT,
                    AssignmentScoringConfig.DEFAULT_AVAILABILITY_WEIGHT,
                    AssignmentScoringConfig.DEFAULT_RELIABILITY_WEIGHT,
                    LocalDateTime.now(),
                    "SYSTEM"
            );
            repository.save(initial);
        }
    }

    public AssignmentConfigurationDto getActiveConfiguration() {
        AssignmentConfiguration entity = repository.findById(1).orElse(null);
        AssignmentConfigurationDto dto = new AssignmentConfigurationDto(
                scoringConfig.getSkillWeight(),
                scoringConfig.getWorkloadWeight(),
                scoringConfig.getAvailabilityWeight(),
                scoringConfig.getReliabilityWeight(),
                entity != null ? entity.getAgingThresholdCriticalMinutes() : 15,
                entity != null ? entity.getAgingThresholdHighHours() : 2,
                entity != null ? entity.getAgingThresholdMediumHours() : 24,
                entity != null ? entity.getAgingThresholdLowHours() : 72,
                entity != null ? entity.getPreemptionTimeoutMinutes() : 30,
                entity != null ? entity.getUpdatedAt() : LocalDateTime.now(),
                entity != null ? entity.getUpdatedBy() : "SYSTEM"
        );
        if (entity != null) {
            dto.setDefaultMaxEmployeeWorkload(entity.getDefaultMaxEmployeeWorkload());
            dto.setAllowPriorityPromotion(entity.isAllowPriorityPromotion());
            dto.setMaxAgingScoreCap(entity.getMaxAgingScoreCap());
            dto.setMaxPreemptionProgressPercent(entity.getMaxPreemptionProgressPercent());
            dto.setEmergencyImmediateReassignment(entity.isEmergencyImmediateReassignment());
            dto.setAutoResumeOnAvailability(entity.isAutoResumeOnAvailability());
            dto.setEnableDeadlineAlerts(entity.isEnableDeadlineAlerts());
            dto.setEnableAgingAlerts(entity.isEnableAgingAlerts());
            dto.setUpcomingDeadlineWindowHours(entity.getUpcomingDeadlineWindowHours());
        }
        return dto;
    }

    @Transactional
    public AssignmentConfigurationDto updateConfiguration(AssignmentConfigurationDto dto, String updatedBy) {
        if (!dto.isValid()) {
            throw new IllegalArgumentException("Invalid weights. Component weights must be non-negative and sum to 100% (or 1.00).");
        }

        dto.normalizeToDecimal();

        AssignmentConfiguration entity = repository.findById(1).orElse(new AssignmentConfiguration());
        entity.setId(1);
        entity.setSkillWeight(dto.getSkillWeight());
        entity.setWorkloadWeight(dto.getWorkloadWeight());
        entity.setAvailabilityWeight(dto.getAvailabilityWeight());
        entity.setReliabilityWeight(dto.getReliabilityWeight());
        if (dto.getAgingThresholdCriticalMinutes() > 0) entity.setAgingThresholdCriticalMinutes(dto.getAgingThresholdCriticalMinutes());
        if (dto.getAgingThresholdHighHours() > 0) entity.setAgingThresholdHighHours(dto.getAgingThresholdHighHours());
        if (dto.getAgingThresholdMediumHours() > 0) entity.setAgingThresholdMediumHours(dto.getAgingThresholdMediumHours());
        if (dto.getAgingThresholdLowHours() > 0) entity.setAgingThresholdLowHours(dto.getAgingThresholdLowHours());
        if (dto.getPreemptionTimeoutMinutes() > 0) entity.setPreemptionTimeoutMinutes(dto.getPreemptionTimeoutMinutes());
        if (dto.getDefaultMaxEmployeeWorkload() > 0) entity.setDefaultMaxEmployeeWorkload(dto.getDefaultMaxEmployeeWorkload());
        entity.setAllowPriorityPromotion(dto.isAllowPriorityPromotion());
        if (dto.getMaxAgingScoreCap() >= 10) entity.setMaxAgingScoreCap(dto.getMaxAgingScoreCap());
        if (dto.getMaxPreemptionProgressPercent() >= 10) entity.setMaxPreemptionProgressPercent(dto.getMaxPreemptionProgressPercent());
        entity.setEmergencyImmediateReassignment(dto.isEmergencyImmediateReassignment());
        entity.setAutoResumeOnAvailability(dto.isAutoResumeOnAvailability());
        entity.setEnableDeadlineAlerts(dto.isEnableDeadlineAlerts());
        entity.setEnableAgingAlerts(dto.isEnableAgingAlerts());
        if (dto.getUpcomingDeadlineWindowHours() > 0) entity.setUpcomingDeadlineWindowHours(dto.getUpcomingDeadlineWindowHours());
        entity.setUpdatedAt(LocalDateTime.now());
        entity.setUpdatedBy(updatedBy != null ? updatedBy : "MANAGER");

        AssignmentConfiguration saved = repository.save(entity);

        // Update centralized in-memory config immediately so engine uses it without restart
        scoringConfig.setSkillWeight(saved.getSkillWeight());
        scoringConfig.setWorkloadWeight(saved.getWorkloadWeight());
        scoringConfig.setAvailabilityWeight(saved.getAvailabilityWeight());
        scoringConfig.setReliabilityWeight(saved.getReliabilityWeight());
        scoringConfig.setAgingThresholdCriticalMinutes(saved.getAgingThresholdCriticalMinutes());
        scoringConfig.setAgingThresholdHighHours(saved.getAgingThresholdHighHours());
        scoringConfig.setAgingThresholdMediumHours(saved.getAgingThresholdMediumHours());
        scoringConfig.setAgingThresholdLowHours(saved.getAgingThresholdLowHours());
        scoringConfig.setAllowPriorityPromotion(saved.isAllowPriorityPromotion());
        scoringConfig.setMaxAgingScoreCap(saved.getMaxAgingScoreCap());
        scoringConfig.setMaxPreemptionProgressPercent(saved.getMaxPreemptionProgressPercent());

        // Broadcast to clients
        streamService.broadcastEvent("CONFIG_UPDATED", Map.of(
                "skillWeight", saved.getSkillWeight(),
                "workloadWeight", saved.getWorkloadWeight(),
                "availabilityWeight", saved.getAvailabilityWeight(),
                "reliabilityWeight", saved.getReliabilityWeight()
        ));

        return getActiveConfiguration();
    }

    @Transactional
    public AssignmentConfigurationDto resetToDefaults(String updatedBy) {
        AssignmentConfigurationDto defaultDto = new AssignmentConfigurationDto(
                AssignmentScoringConfig.DEFAULT_SKILL_WEIGHT,
                AssignmentScoringConfig.DEFAULT_WORKLOAD_WEIGHT,
                AssignmentScoringConfig.DEFAULT_AVAILABILITY_WEIGHT,
                AssignmentScoringConfig.DEFAULT_RELIABILITY_WEIGHT,
                LocalDateTime.now(),
                updatedBy != null ? updatedBy : "SYSTEM"
        );
        return updateConfiguration(defaultDto, updatedBy);
    }

    /**
     * Preview candidate scoring under proposed weights WITHOUT altering assignments or database state.
     */
    public List<PreviewScoringResponseDto> previewScoring(AssignmentConfigurationDto proposedWeights) {
        if (!proposedWeights.isValid()) {
            throw new IllegalArgumentException("Invalid weights. Component weights must sum to 100% (or 1.00).");
        }
        proposedWeights.normalizeToDecimal();

        double wSkill = proposedWeights.getSkillWeight();
        double wWorkload = proposedWeights.getWorkloadWeight();
        double wAvail = proposedWeights.getAvailabilityWeight();
        double wRel = proposedWeights.getReliabilityWeight();

        List<TaskItem> allTasks = taskRepository.findAll();
        List<Employee> allEmployees = employeeRepository.findAll();

        List<TaskItem> targetTasks = allTasks.stream()
                .filter(t -> t.getAssignedEmployeeId() == null || "Pending".equalsIgnoreCase(t.getStatus()) || "Unassigned".equalsIgnoreCase(t.getStatus()))
                .limit(5)
                .collect(Collectors.toList());

        if (targetTasks.isEmpty()) {
            // If no pending tasks, take up to 3 active tasks for preview simulation
            targetTasks = allTasks.stream().limit(3).collect(Collectors.toList());
        }

        LocalDate today = LocalDate.now();
        List<PreviewScoringResponseDto> previewList = new ArrayList<>();

        for (TaskItem task : targetTasks) {
            String skill = task.getRequiredSkill() != null ? task.getRequiredSkill().trim() : "";
            int duration = task.getDurationHours();
            LocalDate deadlineDate = parseDate(task.getDeadline());

            int availWorkingHours = Integer.MAX_VALUE;
            if (deadlineDate != null && !deadlineDate.isBefore(today)) {
                long days = Math.max(1, ChronoUnit.DAYS.between(today, deadlineDate));
                availWorkingHours = (int) (days * 8);
            }

            List<EmployeeCandidateDto> candidateDtos = new ArrayList<>();

            for (Employee emp : allEmployees) {
                boolean hasSkill = emp.getSkills() != null && emp.getSkills().stream().anyMatch(s -> s.equalsIgnoreCase(skill));
                boolean available = emp.isAvailable();
                boolean withinCapacity = (emp.getWorkloadHours() + duration) <= emp.getMaxWorkload();
                boolean deadlineFeasible = (deadlineDate == null || (duration <= availWorkingHours && (emp.getWorkloadHours() + duration) <= availWorkingHours));

                if (!hasSkill || !available || !withinCapacity || !deadlineFeasible) {
                    continue; // hard constraint filter
                }

                // Compute scores with proposed weights
                String prof = emp.getProficiencyForSkill(skill);
                double sScore = "Advanced".equalsIgnoreCase(prof) ? 100.0 : ("Beginner".equalsIgnoreCase(prof) ? 50.0 : 75.0);

                double loadRatio = (double) emp.getWorkloadHours() / (double) Math.max(1, emp.getMaxWorkload());
                double wScore = Math.max(0.0, Math.min(100.0, (1.0 - loadRatio) * 100.0));

                int margin = emp.getMaxWorkload() - (emp.getWorkloadHours() + duration);
                double aScore = Math.max(0.0, Math.min(100.0, ((double) margin / (double) Math.max(1, emp.getMaxWorkload())) * 100.0));

                long totalAssigned = allTasks.stream().filter(t -> t.getAssignedEmployeeId() != null && t.getAssignedEmployeeId() == emp.getId()).count();
                long completed = allTasks.stream().filter(t -> t.getAssignedEmployeeId() != null && t.getAssignedEmployeeId() == emp.getId() && "Completed".equalsIgnoreCase(t.getStatus())).count();
                double rScore = totalAssigned > 0 ? Math.min(100.0, 70.0 + (((double) completed / (double) totalAssigned) * 30.0)) : 80.0;

                double totalSuitability = (wSkill * sScore) + (wWorkload * wScore) + (wAvail * aScore) + (wRel * rScore);
                totalSuitability = Math.round(totalSuitability * 10.0) / 10.0;

                EmployeeCandidateDto cd = new EmployeeCandidateDto(emp.getId(), emp.getName(), emp.getWorkloadHours(), emp.getMaxWorkload(), "");
                cd.setSkillProficiency(prof);
                cd.setSkillScore(sScore);
                cd.setWorkloadScore(wScore);
                cd.setAvailabilityScore(aScore);
                cd.setReliabilityScore(rScore);
                cd.setSuitabilityScore(totalSuitability);
                candidateDtos.add(cd);
            }

            // Rank candidates
            candidateDtos.sort((c1, c2) -> {
                int sc = Double.compare(c2.getSuitabilityScore(), c1.getSuitabilityScore());
                if (sc != 0) return sc;
                return Integer.compare(c1.getWorkloadHours(), c2.getWorkloadHours());
            });

            if (!candidateDtos.isEmpty()) {
                candidateDtos.get(0).setSelected(true);
                candidateDtos.get(0).setReason("Top Projected Candidate (Score: " + candidateDtos.get(0).getSuitabilityScore() + "/100)");
            }

            previewList.add(new PreviewScoringResponseDto(
                    task.getId(),
                    task.getTitle(),
                    task.getRequiredSkill(),
                    task.getDurationHours(),
                    task.getPriority(),
                    task.getDeadline(),
                    candidateDtos
            ));
        }

        return previewList;
    }

    private LocalDate parseDate(String str) {
        if (str == null || str.isBlank()) return null;
        try { return LocalDate.parse(str.trim()); } catch (Exception e) { return null; }
    }
}
