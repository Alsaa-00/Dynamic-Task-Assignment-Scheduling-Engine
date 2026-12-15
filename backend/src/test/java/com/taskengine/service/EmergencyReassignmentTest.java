package com.taskengine.service;

import com.taskengine.config.AssignmentScoringConfig;
import com.taskengine.model.Assignment;
import com.taskengine.model.EmergencyReport;
import com.taskengine.model.Employee;
import com.taskengine.model.TaskItem;
import com.taskengine.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
public class EmergencyReassignmentTest {

    @Mock
    private TaskItemRepository taskRepository;

    @Mock
    private EmployeeRepository employeeRepository;

    @Mock
    private AssignmentRepository assignmentRepository;

    @Mock
    private NotificationService notificationService;

    @Mock
    private StreamService streamService;

    private AssignmentScoringConfig scoringConfig;
    private AssignmentService assignmentService;

    @BeforeEach
    void setUp() {
        scoringConfig = new AssignmentScoringConfig();
        assignmentService = new AssignmentService(
                employeeRepository,
                taskRepository,
                assignmentRepository,
                notificationService,
                streamService,
                scoringConfig
        );
    }

    @Test
    @DisplayName("Emergency Isolation: Affected worker reporting emergency is isolated and excluded from replacement list")
    void testEmergency_IncapacitatedEmployeeExcluded() {
        int affectedEmpId = 1;
        Employee affectedEmp = new Employee(affectedEmpId, "Omkar", "omkar@company.com", "Dev", List.of("Java"), false, 40, 4, 1, 5.0);
        Employee backupEmp = new Employee(2, "Alsaba", "alsaba@company.com", "Dev", List.of("Java"), true, 40, 0, 1, 5.0);

        TaskItem affectedTask = new TaskItem(301, "Critical Java Service", "Java", "High", 4, LocalDate.now().plusDays(5).toString(), "Assigned");
        affectedTask.setAssignedEmployeeId(affectedEmpId);
        affectedTask.setAssignedEmployeeName("Omkar");

        when(taskRepository.findById(301)).thenReturn(Optional.of(affectedTask));
        when(employeeRepository.findAll()).thenReturn(List.of(affectedEmp, backupEmp));
        when(taskRepository.findAll()).thenReturn(List.of(affectedTask));

        Map<String, Object> response = assignmentService.findReassignCandidates(301);

        assertNotNull(response);
        @SuppressWarnings("unchecked")
        List<Employee> candidates = (List<Employee>) response.get("candidates");

        // The affected employee must NOT be in the candidate list
        assertFalse(candidates.stream().anyMatch(e -> e.getId() == affectedEmpId));
        // The backup employee must be recommended
        assertEquals(1, candidates.size());
        assertEquals(2, candidates.get(0).getId());

        Employee recommended = (Employee) response.get("recommended");
        assertNotNull(recommended);
        assertEquals(2, recommended.getId());
    }

    @Test
    @DisplayName("Reassignment Execution: Workloads dynamically recalculated and assignment history persisted")
    void testEmergency_ReassignmentExecutionRecalculatesWorkloads() {
        int oldEmpId = 1;
        int newEmpId = 2;

        Employee oldEmp = new Employee(oldEmpId, "Omkar", "omkar@company.com", "Dev", List.of("Java"), false, 40, 4, 1, 5.0);
        Employee newEmp = new Employee(newEmpId, "Alsaba", "alsaba@company.com", "Dev", List.of("Java"), true, 40, 0, 1, 5.0);

        TaskItem task = new TaskItem(302, "Java API Gateway", "Java", "High", 4, LocalDate.now().plusDays(5).toString(), "Assigned");
        task.setAssignedEmployeeId(oldEmpId);
        task.setAssignedEmployeeName("Omkar");

        when(taskRepository.findById(302)).thenReturn(Optional.of(task));
        when(employeeRepository.findById(oldEmpId)).thenReturn(Optional.of(oldEmp));
        when(employeeRepository.findById(newEmpId)).thenReturn(Optional.of(newEmp));
        when(taskRepository.save(any(TaskItem.class))).thenAnswer(inv -> inv.getArgument(0));

        // When recalculating workloads: old employee has 0 remaining tasks, new employee has task 302 (4h)
        when(taskRepository.findByAssignedEmployeeId(oldEmpId)).thenReturn(Collections.emptyList());
        when(taskRepository.findByAssignedEmployeeId(newEmpId)).thenReturn(List.of(task));

        TaskItem reassigned = assignmentService.reassignTask(302, newEmpId, "Medical emergency");

        assertEquals(newEmpId, (int) reassigned.getAssignedEmployeeId());
        assertEquals("Alsaba", reassigned.getAssignedEmployeeName());

        // Verify history logged with reassignment metadata
        verify(assignmentRepository, times(1)).save(any(Assignment.class));
        verify(streamService, times(1)).broadcastEvent(eq("TASK_REASSIGNED"), any());
    }

    @Test
    @DisplayName("No Replacement Available: Cleanly diagnoses when all other candidates lack required skill")
    void testEmergency_NoReplacementAvailableDiagnosed() {
        int affectedEmpId = 1;
        Employee affectedEmp = new Employee(affectedEmpId, "Harsh", "h@company.com", "DevOps", List.of("Docker"), false, 40, 4, 1, 5.0);
        Employee otherEmp = new Employee(2, "Sakshi", "s@company.com", "Frontend", List.of("React"), true, 40, 0, 1, 5.0);

        TaskItem dockerTask = new TaskItem(303, "Docker Compose Infra", "Docker", "Medium", 3, LocalDate.now().plusDays(5).toString(), "Assigned");
        dockerTask.setAssignedEmployeeId(affectedEmpId);

        when(taskRepository.findById(303)).thenReturn(Optional.of(dockerTask));
        when(employeeRepository.findAll()).thenReturn(List.of(affectedEmp, otherEmp));
        when(taskRepository.findAll()).thenReturn(List.of(dockerTask));

        Map<String, Object> response = assignmentService.findReassignCandidates(303);

        @SuppressWarnings("unchecked")
        List<Employee> candidates = (List<Employee>) response.get("candidates");
        assertTrue(candidates.isEmpty());
        assertNull(response.get("recommended"));
        assertTrue(response.get("failureReason").toString().contains("skill"));
    }

    @Test
    @DisplayName("Emergency Policy: Reassignment timing depends on employee emergency type & unavailability")
    void testEmergency_PolicyDependsOnEmergencyType() {
        EmergencyReportRepository erRepo = mock(EmergencyReportRepository.class);
        EmergencyReportService erService = new EmergencyReportService(erRepo, notificationService, employeeRepository, taskRepository, streamService);

        EmergencyReport medical = new EmergencyReport(1, "Medical emergency", "Sudden hospitalization");
        assertEquals(0, erService.determineGraceWaitMinutes(medical));

        EmergencyReport unable = new EmergencyReport(1, "Unable to continue assigned task", "Power outage all day");
        assertEquals(0, erService.determineGraceWaitMinutes(unable));

        EmergencyReport techIssue = new EmergencyReport(1, "Technical issue", "VPN restart required");
        assertEquals(15, erService.determineGraceWaitMinutes(techIssue));

        EmergencyReport personalShort = new EmergencyReport(1, "Personal emergency", "Urgent family call");
        personalShort.setExpectedUnavailability("20 mins");
        assertEquals(20, erService.determineGraceWaitMinutes(personalShort));

        EmergencyReport personalLong = new EmergencyReport(1, "Personal emergency", "Family travel");
        personalLong.setExpectedUnavailability("2 days");
        assertEquals(0, erService.determineGraceWaitMinutes(personalLong));
    }
}
