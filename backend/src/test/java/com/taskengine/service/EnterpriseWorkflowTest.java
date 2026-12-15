package com.taskengine.service;

import com.taskengine.config.AssignmentScoringConfig;
import com.taskengine.dto.AssignmentConfigurationDto;
import com.taskengine.model.AssignmentConfiguration;
import com.taskengine.model.AssignmentResult;
import com.taskengine.model.Employee;
import com.taskengine.model.TaskItem;
import com.taskengine.repository.AssignmentConfigurationRepository;
import com.taskengine.repository.AssignmentRepository;
import com.taskengine.repository.EmployeeRepository;
import com.taskengine.repository.PreemptionRecordRepository;
import com.taskengine.repository.TaskItemRepository;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class EnterpriseWorkflowTest {

    @Test
    void equalSuitabilityScoresUseDeterministicTieBreakers() {
        EmployeeRepository empRepo = mock(EmployeeRepository.class);
        TaskItemRepository taskRepo = mock(TaskItemRepository.class);
        AssignmentRepository assignRepo = mock(AssignmentRepository.class);
        NotificationService notifService = mock(NotificationService.class);
        StreamService streamService = mock(StreamService.class);
        AssignmentScoringConfig scoringConfig = new AssignmentScoringConfig();

        LocalDateTime now = LocalDateTime.now();

        // Both have identical skill/workload/availability/reliability -> equal suitability score!
        // Emp 1 was assigned more recently; Emp 2 was assigned earlier (should win via earliest lastAssignedAt).
        Employee e1 = new Employee(1, "Alice", "alice@co.com", "Dev", List.of("Java"), true, 40, 0, 1, 5.0);
        e1.setSkillProficiencies(Map.of("Java", "Advanced"));
        e1.setLastAssignedAt(now.minusHours(1));
        e1.setAvailableSince(now.minusDays(2));

        Employee e2 = new Employee(2, "Bob", "bob@co.com", "Dev", List.of("Java"), true, 40, 0, 1, 5.0);
        e2.setSkillProficiencies(Map.of("Java", "Advanced"));
        e2.setLastAssignedAt(now.minusHours(5));
        e2.setAvailableSince(now.minusDays(1));

        TaskItem task = new TaskItem(100, "Tie-Break Task", "Java", "High", 4, LocalDate.now().plusDays(5).toString(), "Pending");

        when(empRepo.findAll()).thenReturn(List.of(e1, e2));
        when(taskRepo.findAll()).thenReturn(List.of(task));
        when(empRepo.save(any(Employee.class))).thenAnswer(inv -> inv.getArgument(0));
        when(taskRepo.save(any(TaskItem.class))).thenAnswer(inv -> inv.getArgument(0));
        when(assignRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        AssignmentService service = new AssignmentService(empRepo, taskRepo, assignRepo, notifService, streamService, scoringConfig);
        List<AssignmentResult> results = service.runAssignment();

        assertEquals(1, results.size());
        assertEquals("Assigned", results.get(0).getStatus());
        assertEquals(2, results.get(0).getEmployeeId(), "Earliest lastAssignedAt candidate (Bob #2) must win equal-score tie-break");
    }

    @Test
    void equalScoresWithNoLastAssignedUseFcfsAvailableSince() {
        EmployeeRepository empRepo = mock(EmployeeRepository.class);
        TaskItemRepository taskRepo = mock(TaskItemRepository.class);
        AssignmentRepository assignRepo = mock(AssignmentRepository.class);
        NotificationService notifService = mock(NotificationService.class);
        StreamService streamService = mock(StreamService.class);
        AssignmentScoringConfig scoringConfig = new AssignmentScoringConfig();

        LocalDateTime now = LocalDateTime.now();

        Employee e1 = new Employee(1, "Alice", "alice@co.com", "Dev", List.of("Python"), true, 40, 0, 1, 5.0);
        e1.setSkillProficiencies(Map.of("Python", "Intermediate"));
        e1.setAvailableSince(now.minusHours(2));

        Employee e2 = new Employee(2, "Bob", "bob@co.com", "Dev", List.of("Python"), true, 40, 0, 1, 5.0);
        e2.setSkillProficiencies(Map.of("Python", "Intermediate"));
        e2.setAvailableSince(now.minusHours(10)); // Waiting longer (FCFS)

        TaskItem task = new TaskItem(101, "FCFS Task", "Python", "Medium", 4, LocalDate.now().plusDays(5).toString(), "Pending");

        when(empRepo.findAll()).thenReturn(List.of(e1, e2));
        when(taskRepo.findAll()).thenReturn(List.of(task));
        when(empRepo.save(any(Employee.class))).thenAnswer(inv -> inv.getArgument(0));
        when(taskRepo.save(any(TaskItem.class))).thenAnswer(inv -> inv.getArgument(0));
        when(assignRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        AssignmentService service = new AssignmentService(empRepo, taskRepo, assignRepo, notifService, streamService, scoringConfig);
        List<AssignmentResult> results = service.runAssignment();

        assertEquals(1, results.size());
        assertEquals(2, results.get(0).getEmployeeId(), "Longest waiting available candidate (FCFS) must win tie-break");
    }

    @Test
    void nonInterruptibleAndProtectedStageTasksAreNotPreempted() {
        TaskItemRepository taskRepo = mock(TaskItemRepository.class);
        EmployeeRepository empRepo = mock(EmployeeRepository.class);
        PreemptionRecordRepository preemptionRepo = mock(PreemptionRecordRepository.class);
        AssignmentRepository assignRepo = mock(AssignmentRepository.class);
        NotificationService notifService = mock(NotificationService.class);
        StreamService streamService = mock(StreamService.class);
        AssignmentConfigurationRepository cfgRepo = mock(AssignmentConfigurationRepository.class);

        AssignmentConfiguration cfg = new AssignmentConfiguration();
        cfg.setMaxPreemptionProgressPercent(85);
        when(cfgRepo.findById(1)).thenReturn(Optional.of(cfg));

        Employee emp = new Employee(10, "Charlie", "charlie@co.com", "Dev", List.of("Java"), true, 40, 8, 1, 5.0);

        TaskItem running = new TaskItem(200, "Almost Done Task", "Java", "Low", 8, LocalDate.now().plusDays(5).toString(), "In Progress");
        running.setAssignedEmployeeId(10);
        running.setAssignedEmployeeName("Charlie");
        running.setProgressPercentage(90); // Protected stage >= 85%
        running.setInterruptible(true);

        TaskItem criticalIncoming = new TaskItem(201, "Urgent Bugfix", "Java", "Critical", 4, LocalDate.now().plusDays(2).toString(), "Pending");

        when(empRepo.findAll()).thenReturn(List.of(emp));
        when(taskRepo.findAll()).thenReturn(List.of(running, criticalIncoming));
        when(taskRepo.findByAssignedEmployeeId(10)).thenReturn(List.of(running));
        when(empRepo.save(any(Employee.class))).thenAnswer(inv -> inv.getArgument(0));
        when(taskRepo.save(any(TaskItem.class))).thenAnswer(inv -> inv.getArgument(0));
        when(assignRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        PreemptiveSchedulingService service = new PreemptiveSchedulingService(
                taskRepo, empRepo, preemptionRepo, assignRepo, notifService, streamService, cfgRepo, null);

        Map<String, Object> result = service.evaluateAndSchedule(criticalIncoming);
        assertEquals("PENDING", result.get("action"), "Protected stage (>=85%) task must NOT be preempted; incoming task should stay queued");
        assertEquals("In Progress", running.getStatus());
        verify(preemptionRepo, never()).save(any());
    }

    @Test
    void configurationValidationRejectsInvalidSettingsAndSyncsValidOnes() {
        AssignmentConfigurationRepository cfgRepo = mock(AssignmentConfigurationRepository.class);
        AssignmentScoringConfig scoringConfig = new AssignmentScoringConfig();
        TaskItemRepository taskRepo = mock(TaskItemRepository.class);
        EmployeeRepository empRepo = mock(EmployeeRepository.class);
        StreamService streamService = mock(StreamService.class);

        when(cfgRepo.findById(1)).thenReturn(Optional.of(new AssignmentConfiguration()));
        when(cfgRepo.save(any(AssignmentConfiguration.class))).thenAnswer(inv -> inv.getArgument(0));

        AssignmentConfigurationService cfgService = new AssignmentConfigurationService(
                cfgRepo, scoringConfig, taskRepo, empRepo, streamService);

        AssignmentConfigurationDto invalid = new AssignmentConfigurationDto(0.4, 0.3, 0.2, 0.1, LocalDateTime.now(), "mgr");
        invalid.setMaxPreemptionProgressPercent(5); // Out of valid 10..99 range
        assertThrows(IllegalArgumentException.class, () -> cfgService.updateConfiguration(invalid, "manager"));

        AssignmentConfigurationDto valid = new AssignmentConfigurationDto(0.4, 0.3, 0.2, 0.1, LocalDateTime.now(), "mgr");
        valid.setMaxPreemptionProgressPercent(80);
        valid.setAllowPriorityPromotion(true);
        valid.setMaxAgingScoreCap(150);
        valid.setDefaultMaxEmployeeWorkload(45);
        AssignmentConfigurationDto saved = cfgService.updateConfiguration(valid, "manager");

        assertEquals(80, saved.getMaxPreemptionProgressPercent());
        assertTrue(saved.isAllowPriorityPromotion());
        assertEquals(150, saved.getMaxAgingScoreCap());
        assertEquals(45, saved.getDefaultMaxEmployeeWorkload());
        assertEquals(80, scoringConfig.getMaxPreemptionProgressPercent());
        assertTrue(scoringConfig.isAllowPriorityPromotion());
    }

    @Test
    void centralizedPriorityQueueAssignsCriticalBeforeHighWhenSingleEmployeeAvailable() {
        EmployeeRepository empRepo = mock(EmployeeRepository.class);
        TaskItemRepository taskRepo = mock(TaskItemRepository.class);
        AssignmentRepository assignRepo = mock(AssignmentRepository.class);
        NotificationService notifService = mock(NotificationService.class);
        StreamService streamService = mock(StreamService.class);
        AssignmentScoringConfig scoringConfig = new AssignmentScoringConfig();

        // Only EMP-05 is available with capacity 8h
        Employee emp05 = new Employee(5, "EMP-05", "emp05@co.com", "Dev", List.of("Java"), true, 8, 0, 1, 5.0);
        emp05.setSkillProficiencies(Map.of("Java", "Advanced"));

        // Manager A submitted T101 (High) first, Manager B submitted T102 (Critical) second
        TaskItem t101High = new TaskItem(101, "T101 High Task", "Java", "High", 6, LocalDate.now().plusDays(5).toString(), "Pending");
        t101High.setCreatedAt(LocalDateTime.now().minusSeconds(2));
        TaskItem t102Critical = new TaskItem(102, "T102 Critical Task", "Java", "Critical", 6, LocalDate.now().plusDays(5).toString(), "Pending");
        t102Critical.setCreatedAt(LocalDateTime.now().minusSeconds(1));

        when(empRepo.findAll()).thenReturn(List.of(emp05));
        when(taskRepo.findAll()).thenReturn(List.of(t101High, t102Critical));
        when(empRepo.save(any(Employee.class))).thenAnswer(inv -> inv.getArgument(0));
        when(taskRepo.save(any(TaskItem.class))).thenAnswer(inv -> inv.getArgument(0));
        when(assignRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        AssignmentService service = new AssignmentService(empRepo, taskRepo, assignRepo, notifService, streamService, scoringConfig);
        List<AssignmentResult> results = service.processCentralizedQueue("managerA");

        assertEquals(2, results.size());
        assertEquals(102, results.get(0).getTaskId(), "Critical task T102 must be processed before High task T101");
        assertEquals("Assigned", results.get(0).getStatus());
        assertEquals(5, results.get(0).getEmployeeId());

        assertEquals(101, results.get(1).getTaskId());
        assertEquals("Unassigned", results.get(1).getStatus(), "T101 must remain unassigned when EMP-05 capacity is exhausted");
        assertEquals(6, emp05.getWorkloadHours());
        assertTrue(emp05.getWorkloadHours() <= emp05.getMaxWorkload());
    }
}
