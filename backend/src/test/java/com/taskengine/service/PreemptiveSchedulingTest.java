package com.taskengine.service;

import com.taskengine.model.Assignment;
import com.taskengine.model.Employee;
import com.taskengine.model.PreemptionRecord;
import com.taskengine.model.TaskItem;
import com.taskengine.repository.AssignmentRepository;
import com.taskengine.repository.EmployeeRepository;
import com.taskengine.repository.PreemptionRecordRepository;
import com.taskengine.repository.TaskItemRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
public class PreemptiveSchedulingTest {

    @Mock
    private TaskItemRepository taskRepository;

    @Mock
    private EmployeeRepository employeeRepository;

    @Mock
    private PreemptionRecordRepository preemptionRepository;

    @Mock
    private AssignmentRepository assignmentRepository;

    @Mock
    private NotificationService notificationService;

    @Mock
    private StreamService streamService;

    private PreemptiveSchedulingService schedulingService;

    @BeforeEach
    void setUp() {
        schedulingService = new PreemptiveSchedulingService(
                taskRepository,
                employeeRepository,
                preemptionRepository,
                assignmentRepository,
                notificationService,
                streamService
        );
    }

    @Test
    @DisplayName("Preemption: Critical task preempts executing Medium task on the same employee")
    void testPreemption_CriticalPreemptsMedium() {
        Employee emp = new Employee(1, "Alsaba", "alsaba@company.com", "Dev", List.of("Java"), true, 40, 4, 1, 5.0);

        TaskItem executingMedium = new TaskItem(201, "Routine Maintenance", "Java", "Medium", 4, LocalDate.now().plusDays(5).toString(), "In Progress");
        executingMedium.setAssignedEmployeeId(1);
        executingMedium.setAssignedEmployeeName("Alsaba");
        executingMedium.setStartedAt(LocalDateTime.now().minusHours(1));
        executingMedium.setRemainingDurationHours(4);

        TaskItem incomingCritical = new TaskItem(202, "CRITICAL Production Hotfix", "Java", "Critical", 2, LocalDate.now().plusDays(2).toString(), "Pending");

        when(employeeRepository.findAll()).thenReturn(List.of(emp));
        when(taskRepository.findAll()).thenReturn(List.of(executingMedium));
        when(taskRepository.findByAssignedEmployeeId(1)).thenReturn(List.of(executingMedium));
        when(taskRepository.save(any(TaskItem.class))).thenAnswer(inv -> inv.getArgument(0));
        when(employeeRepository.save(any(Employee.class))).thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> result = schedulingService.evaluateAndSchedule(incomingCritical);

        assertEquals("PREEMPTED", result.get("action"));

        // Verify executing task was paused and progress preserved
        assertEquals("Paused", executingMedium.getStatus());
        assertTrue(executingMedium.getRemainingDurationHours() > 0);
        assertTrue(executingMedium.getProgressPercentage() >= 0);
        assertEquals(202, (int) executingMedium.getPreemptedByTaskId());

        // Verify incoming critical task is now In Progress
        assertEquals("In Progress", incomingCritical.getStatus());
        assertEquals(1, (int) incomingCritical.getAssignedEmployeeId());

        // Verify audit record was created
        verify(preemptionRepository, times(1)).save(any(PreemptionRecord.class));
    }

    @Test
    @DisplayName("Preemption: Equal priority tasks do NOT preempt each other")
    void testPreemption_EqualPriorityDoesNotPreempt() {
        Employee emp = new Employee(1, "Omkar", "omkar@company.com", "Dev", List.of("Java"), true, 40, 4, 1, 5.0);

        TaskItem executingHigh = new TaskItem(203, "Task A", "Java", "High", 4, LocalDate.now().plusDays(5).toString(), "In Progress");
        executingHigh.setAssignedEmployeeId(1);

        TaskItem incomingHigh = new TaskItem(204, "Task B", "Java", "High", 3, LocalDate.now().plusDays(5).toString(), "Pending");

        when(employeeRepository.findAll()).thenReturn(List.of(emp));
        when(taskRepository.findAll()).thenReturn(List.of(executingHigh));
        when(taskRepository.findByAssignedEmployeeId(1)).thenReturn(List.of(executingHigh));

        Map<String, Object> result = schedulingService.evaluateAndSchedule(incomingHigh);

        // Does NOT preempt; assigns as queued task
        assertNotEquals("PREEMPTED", result.get("action"));
        assertEquals("In Progress", executingHigh.getStatus()); // remains In Progress
    }

    @Test
    @DisplayName("Automatic Resumption: Paused task resumes automatically when urgent task completes")
    void testPreemption_AutoResumeOnCompletion() {
        Employee emp = new Employee(1, "Alsaba", "alsaba@company.com", "Dev", List.of("Java"), true, 40, 6, 1, 5.0);

        TaskItem completedUrgent = new TaskItem(205, "Urgent Hotfix", "Java", "Critical", 2, LocalDate.now().plusDays(1).toString(), "Completed");
        completedUrgent.setAssignedEmployeeId(1);

        TaskItem pausedTask = new TaskItem(206, "Paused Feature", "Java", "Medium", 4, LocalDate.now().plusDays(5).toString(), "Paused");
        pausedTask.setAssignedEmployeeId(1);
        pausedTask.setRemainingDurationHours(3);
        pausedTask.setProgressPercentage(25);
        pausedTask.setPreemptedByTaskId(205);

        when(taskRepository.findByAssignedEmployeeId(1)).thenReturn(List.of(completedUrgent, pausedTask));
        when(employeeRepository.findById(1)).thenReturn(Optional.of(emp));
        when(taskRepository.save(any(TaskItem.class))).thenAnswer(inv -> inv.getArgument(0));
        when(preemptionRepository.findTopByPreemptedTaskIdOrderByPreemptedAtDesc(206))
                .thenReturn(Optional.of(new PreemptionRecord()));

        TaskItem resumed = schedulingService.onTaskCompleted(completedUrgent);

        assertNotNull(resumed);
        assertEquals("In Progress", resumed.getStatus());
        assertEquals(206, resumed.getId());
        assertNotNull(resumed.getResumedAt());
        assertNull(resumed.getPreemptedByTaskId());
        verify(streamService, times(1)).broadcastEvent(eq("TASK_RESUMED"), any());
    }

    @Test
    @DisplayName("Capacity Validity: Employee workload correctly maintained across preemption and completion")
    void testPreemption_WorkloadRemainsAccurate() {
        Employee emp = new Employee(1, "Alex", "alex@company.com", "Dev", List.of("Java"), true, 40, 4, 1, 5.0);

        TaskItem taskA = new TaskItem(207, "Task A", "Java", "Medium", 4, LocalDate.now().plusDays(5).toString(), "In Progress");
        taskA.setAssignedEmployeeId(1);

        TaskItem taskB = new TaskItem(208, "Task B (Critical)", "Java", "Critical", 3, LocalDate.now().plusDays(2).toString(), "Pending");

        when(employeeRepository.findAll()).thenReturn(List.of(emp));
        when(taskRepository.findAll()).thenReturn(List.of(taskA));
        when(taskRepository.findByAssignedEmployeeId(1)).thenReturn(List.of(taskA));
        when(taskRepository.save(any(TaskItem.class))).thenAnswer(inv -> inv.getArgument(0));
        when(employeeRepository.save(any(Employee.class))).thenAnswer(inv -> inv.getArgument(0));

        schedulingService.evaluateAndSchedule(taskB);

        // Initial 4h + 3h = 7h load recorded
        assertEquals(7, emp.getWorkloadHours());
        assertTrue(emp.getWorkloadHours() <= emp.getMaxWorkload());
    }

    @Test
    @DisplayName("Preemption Waiting Timer: Sets 30m deadline, WAITING status, and preserves progress checkpoint")
    void testPreemption_WaitingTimerAndCheckpointInitialized() {
        Employee emp = new Employee(1, "Alsaba", "alsaba@company.com", "Dev", List.of("Java"), true, 40, 4, 1, 5.0);

        TaskItem executingMedium = new TaskItem(210, "Existing Service Task", "Java", "Medium", 4, LocalDate.now().plusDays(5).toString(), "In Progress");
        executingMedium.setAssignedEmployeeId(1);
        executingMedium.setAssignedEmployeeName("Alsaba");
        executingMedium.setStartedAt(LocalDateTime.now().minusHours(1));

        TaskItem incomingCritical = new TaskItem(211, "Urgent Production Issue", "Java", "Critical", 2, LocalDate.now().plusDays(2).toString(), "Pending");

        when(employeeRepository.findAll()).thenReturn(List.of(emp));
        when(taskRepository.findAll()).thenReturn(List.of(executingMedium));
        when(taskRepository.findByAssignedEmployeeId(1)).thenReturn(List.of(executingMedium));
        when(taskRepository.save(any(TaskItem.class))).thenAnswer(inv -> inv.getArgument(0));
        when(employeeRepository.save(any(Employee.class))).thenAnswer(inv -> inv.getArgument(0));

        schedulingService.evaluateAndSchedule(incomingCritical);

        assertEquals("Paused", executingMedium.getStatus());
        assertEquals("WAITING", executingMedium.getReassignmentStatus());
        assertNotNull(executingMedium.getReassignmentDeadline());
        assertTrue(executingMedium.getReassignmentDeadline().isAfter(LocalDateTime.now()));
        assertEquals(1, (int) executingMedium.getOriginalEmployeeId());
        assertEquals("Alsaba", executingMedium.getOriginalEmployeeName());
        assertTrue(executingMedium.getProgressPercentage() > 0);
        assertTrue(executingMedium.getRemainingDurationHours() > 0);
    }

    @Test
    @DisplayName("Automatic Reassignment: Reassigns to replacement employee when timer expires and original is occupied")
    void testPreemption_TimeoutReassignsToEligibleReplacement() {
        Employee origEmp = new Employee(1, "Alsaba", "alsaba@company.com", "Dev", List.of("Java"), true, 40, 6, 1, 5.0);
        Employee backupEmp = new Employee(2, "Alex", "alex@company.com", "Dev", List.of("Java"), true, 40, 0, 1, 5.0);

        TaskItem pausedTask = new TaskItem(212, "Paused Backend Service", "Java", "Medium", 4, LocalDate.now().plusDays(5).toString(), "Paused");
        pausedTask.setAssignedEmployeeId(1);
        pausedTask.setAssignedEmployeeName("Alsaba");
        pausedTask.setOriginalEmployeeId(1);
        pausedTask.setOriginalEmployeeName("Alsaba");
        pausedTask.setRemainingDurationHours(3);
        pausedTask.setProgressPercentage(25);
        pausedTask.setReassignmentStatus("WAITING");
        pausedTask.setReassignmentDeadline(LocalDateTime.now().minusMinutes(1)); // Expired

        // Original employee is occupied with another In Progress task
        TaskItem otherActiveTask = new TaskItem(213, "Critical Incident", "Java", "Critical", 2, LocalDate.now().plusDays(2).toString(), "In Progress");
        otherActiveTask.setAssignedEmployeeId(1);

        when(employeeRepository.findById(1)).thenReturn(Optional.of(origEmp));
        when(employeeRepository.findAll()).thenReturn(List.of(origEmp, backupEmp));
        when(taskRepository.findAll()).thenReturn(List.of(pausedTask, otherActiveTask));
        when(taskRepository.findByAssignedEmployeeId(1)).thenReturn(List.of(otherActiveTask));
        when(taskRepository.save(any(TaskItem.class))).thenAnswer(inv -> inv.getArgument(0));
        when(employeeRepository.save(any(Employee.class))).thenAnswer(inv -> inv.getArgument(0));

        schedulingService.handlePreemptionTimeout(pausedTask, LocalDateTime.now());

        // Verify task was reassigned to backupEmp
        assertEquals("In Progress", pausedTask.getStatus());
        assertEquals(2, (int) pausedTask.getAssignedEmployeeId());
        assertEquals("Alex", pausedTask.getAssignedEmployeeName());
        assertEquals("REASSIGNED", pausedTask.getReassignmentStatus());
        assertEquals(2, (int) pausedTask.getReplacementEmployeeId());
        assertEquals("Alex", pausedTask.getReplacementEmployeeName());
        // Progress checkpoint preserved
        assertEquals(25, pausedTask.getProgressPercentage());
        assertEquals(3, pausedTask.getRemainingDurationHours());
        // Verify assignment history was recorded
        verify(assignmentRepository, atLeastOnce()).save(any(Assignment.class));
    }

    @Test
    @DisplayName("Emergency Immediate Reassignment: Triggers immediate transfer without waiting for timer")
    void testPreemption_EmergencyImmediateReassignment() {
        Employee emergencyEmp = new Employee(1, "Harsh", "harsh@company.com", "DevOps", List.of("DevOps"), false, 40, 4, 1, 5.0);
        Employee backupEmp = new Employee(2, "Rakshita", "rakshita@company.com", "DevOps", List.of("DevOps"), true, 40, 0, 1, 5.0);

        TaskItem preemptedTask = new TaskItem(214, "Docker Infra Deploy", "DevOps", "High", 4, LocalDate.now().plusDays(5).toString(), "Paused");
        preemptedTask.setAssignedEmployeeId(1);
        preemptedTask.setAssignedEmployeeName("Harsh");
        preemptedTask.setOriginalEmployeeId(1);
        preemptedTask.setOriginalEmployeeName("Harsh");
        preemptedTask.setRemainingDurationHours(2);
        preemptedTask.setProgressPercentage(50);
        preemptedTask.setReassignmentStatus("WAITING");
        preemptedTask.setReassignmentDeadline(LocalDateTime.now().plusMinutes(25)); // 25 mins still left on timer!

        when(taskRepository.findByAssignedEmployeeId(1)).thenReturn(List.of(preemptedTask));
        when(employeeRepository.findById(1)).thenReturn(Optional.of(emergencyEmp));
        when(employeeRepository.findAll()).thenReturn(List.of(emergencyEmp, backupEmp));
        when(taskRepository.findAll()).thenReturn(List.of(preemptedTask));
        when(taskRepository.save(any(TaskItem.class))).thenAnswer(inv -> inv.getArgument(0));
        when(employeeRepository.save(any(Employee.class))).thenAnswer(inv -> inv.getArgument(0));

        // When emergency occurs, employee is unavailable and immediate reassignment is called
        schedulingService.onEmployeeUnavailable(emergencyEmp, "Medical Emergency");

        // Immediately reassigned to backup employee despite timer having 25m remaining
        assertEquals("In Progress", preemptedTask.getStatus());
        assertEquals(2, (int) preemptedTask.getAssignedEmployeeId());
        assertEquals("Rakshita", preemptedTask.getAssignedEmployeeName());
        assertEquals("REASSIGNED", preemptedTask.getReassignmentStatus());
        assertEquals("EMERGENCY", preemptedTask.getReassignmentReason());
        assertEquals(50, preemptedTask.getProgressPercentage());
        assertEquals(2, preemptedTask.getRemainingDurationHours());
    }

    @Test
    @DisplayName("Emergency Grace Wait: Temporary emergency pauses task with timer then reassigns on timeout")
    void testPreemption_EmergencyGraceWaitThenTimeoutReassign() {
        Employee techIssueEmp = new Employee(1, "Alsaba", "alsaba@company.com", "Dev", List.of("Java"), false, 40, 4, 1, 5.0);
        Employee backupEmp = new Employee(2, "Alex", "alex@company.com", "Dev", List.of("Java"), true, 40, 0, 1, 5.0);

        TaskItem activeTask = new TaskItem(215, "Auth Service Patch", "Java", "High", 4, LocalDate.now().plusDays(5).toString(), "In Progress");
        activeTask.setAssignedEmployeeId(1);
        activeTask.setAssignedEmployeeName("Alsaba");
        activeTask.setStartedAt(LocalDateTime.now().minusHours(1));

        when(taskRepository.findByAssignedEmployeeId(1)).thenReturn(List.of(activeTask));
        when(taskRepository.save(any(TaskItem.class))).thenAnswer(inv -> inv.getArgument(0));

        // Report Technical issue -> 15m grace wait
        schedulingService.onEmployeeUnavailable(techIssueEmp, "Emergency reported (Technical issue)", 215, 15);

        assertEquals("Paused", activeTask.getStatus());
        assertEquals("WAITING", activeTask.getReassignmentStatus());
        assertEquals("EMERGENCY", activeTask.getReassignmentReason());
        assertNotNull(activeTask.getReassignmentDeadline());
        verify(preemptionRepository, times(1)).save(any(PreemptionRecord.class));

        // Simulate grace wait expiration while Alsaba is still unavailable
        activeTask.setReassignmentDeadline(LocalDateTime.now().minusMinutes(1));
        when(employeeRepository.findById(1)).thenReturn(Optional.of(techIssueEmp));
        when(employeeRepository.findAll()).thenReturn(List.of(techIssueEmp, backupEmp));
        when(taskRepository.findAll()).thenReturn(List.of(activeTask));
        when(employeeRepository.save(any(Employee.class))).thenAnswer(inv -> inv.getArgument(0));

        schedulingService.handlePreemptionTimeout(activeTask, LocalDateTime.now());

        assertEquals("In Progress", activeTask.getStatus());
        assertEquals(2, (int) activeTask.getAssignedEmployeeId());
        assertEquals("Alex", activeTask.getAssignedEmployeeName());
        assertEquals("REASSIGNED", activeTask.getReassignmentStatus());
        assertEquals("EMERGENCY", activeTask.getReassignmentReason());
    }
}
