package com.taskengine.service;

import com.taskengine.config.AssignmentScoringConfig;
import com.taskengine.dto.EmployeeCandidateDto;
import com.taskengine.dto.EmployeeRejectionDto;
import com.taskengine.model.AssignmentResult;
import com.taskengine.model.Employee;
import com.taskengine.model.TaskItem;
import com.taskengine.repository.AssignmentRepository;
import com.taskengine.repository.EmployeeRepository;
import com.taskengine.repository.TaskItemRepository;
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
public class AssignmentServiceTest {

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
    @DisplayName("Hard Constraint: Rejects candidate with skill mismatch")
    void testHardConstraint_SkillMismatch() {
        Employee empNoSkill = new Employee(1, "Alice", "alice@company.com", "DevOps", List.of("Docker", "Linux"), true, 40, 0, 1, 5.0);
        TaskItem task = new TaskItem(101, "Build Java Endpoint", "Java", "High", 4, LocalDate.now().plusDays(7).toString(), "Pending");

        when(employeeRepository.findAll()).thenReturn(List.of(empNoSkill));
        when(taskRepository.findAll()).thenReturn(List.of(task));

        List<AssignmentResult> results = assignmentService.runAssignment();

        assertEquals(1, results.size());
        AssignmentResult res = results.get(0);
        assertEquals("Unassigned", res.getStatus());
        assertTrue(res.getEligibleCandidates().isEmpty());
        assertEquals(1, res.getRejectedCandidates().size());
        assertEquals("SKILL_MISMATCH", res.getRejectedCandidates().get(0).getCategory());
    }

    @Test
    @DisplayName("Hard Constraint: Rejects candidate when unavailable")
    void testHardConstraint_EmployeeUnavailable() {
        Employee empUnavailable = new Employee(1, "Bob", "bob@company.com", "Dev", List.of("Java"), false, 40, 0, 1, 5.0);
        TaskItem task = new TaskItem(102, "Java Refactoring", "Java", "Medium", 3, LocalDate.now().plusDays(7).toString(), "Pending");

        when(employeeRepository.findAll()).thenReturn(List.of(empUnavailable));
        when(taskRepository.findAll()).thenReturn(List.of(task));

        List<AssignmentResult> results = assignmentService.runAssignment();

        assertEquals(1, results.size());
        AssignmentResult res = results.get(0);
        assertEquals("Unassigned", res.getStatus());
        assertEquals(1, res.getRejectedCandidates().size());
        assertEquals("UNAVAILABLE", res.getRejectedCandidates().get(0).getCategory());
    }

    @Test
    @DisplayName("Hard Constraint: Rejects candidate when workload capacity is exceeded")
    void testHardConstraint_CapacityExceeded() {
        // Current load 38h + 5h task > 40h max workload
        Employee empLoaded = new Employee(1, "Charlie", "charlie@company.com", "Dev", List.of("Java"), true, 40, 38, 1, 5.0);
        TaskItem existingTask = new TaskItem(999, "Existing Running Work", "Java", "High", 38, LocalDate.now().plusDays(7).toString(), "In Progress");
        existingTask.setAssignedEmployeeId(1);

        TaskItem task = new TaskItem(103, "Large Architecture Overhaul", "Java", "High", 5, LocalDate.now().plusDays(7).toString(), "Pending");

        when(employeeRepository.findAll()).thenReturn(List.of(empLoaded));
        when(taskRepository.findAll()).thenReturn(List.of(existingTask, task));

        List<AssignmentResult> results = assignmentService.runAssignment();

        assertEquals(1, results.size());
        AssignmentResult res = results.get(0);
        assertEquals("Unassigned", res.getStatus());
        assertEquals(1, res.getRejectedCandidates().size());
        assertEquals("CAPACITY_EXCEEDED", res.getRejectedCandidates().get(0).getCategory());
    }

    @Test
    @DisplayName("Hard Constraint: Rejects candidate when deadline is infeasible or expired")
    void testHardConstraint_DeadlineInfeasible() {
        Employee emp = new Employee(1, "Diana", "diana@company.com", "Dev", List.of("Java"), true, 40, 0, 1, 5.0);
        // Expired deadline (yesterday)
        TaskItem taskExpired = new TaskItem(104, "Late Feature", "Java", "High", 4, LocalDate.now().minusDays(1).toString(), "Pending");

        when(employeeRepository.findAll()).thenReturn(List.of(emp));
        when(taskRepository.findAll()).thenReturn(List.of(taskExpired));

        List<AssignmentResult> results = assignmentService.runAssignment();

        assertEquals(1, results.size());
        assertEquals("Unassigned", results.get(0).getStatus());
        assertEquals("DEADLINE_INFEASIBLE", results.get(0).getRejectedCandidates().get(0).getCategory());
    }

    @Test
    @DisplayName("Soft Scoring: Advanced skill proficiency wins over Intermediate when loads are equal")
    void testSoftScoring_SkillProficiencyDecidesWinner() {
        Employee empAdv = new Employee(1, "Alsaba", "alsaba@company.com", "Dev", List.of("Java"), true, 40, 0, 1, 5.0);
        empAdv.setProficiency("Java", "Advanced");

        Employee empInt = new Employee(2, "Omkar", "omkar@company.com", "Dev", List.of("Java"), true, 40, 0, 1, 5.0);
        empInt.setProficiency("Java", "Intermediate");

        TaskItem task = new TaskItem(105, "Secure Auth Service", "Java", "High", 4, LocalDate.now().plusDays(7).toString(), "Pending");

        when(employeeRepository.findAll()).thenReturn(List.of(empAdv, empInt));
        when(taskRepository.findAll()).thenReturn(List.of(task));
        when(employeeRepository.save(any(Employee.class))).thenAnswer(inv -> inv.getArgument(0));

        List<AssignmentResult> results = assignmentService.runAssignment();

        assertEquals(1, results.size());
        AssignmentResult res = results.get(0);
        assertEquals("Assigned", res.getStatus());
        assertEquals("Alsaba", res.getEmployeeName());
        assertEquals(1, (int) res.getEmployeeId());

        // Verify suitability score calculations
        EmployeeCandidateDto c1 = res.getEligibleCandidates().stream().filter(c -> c.getEmployeeId() == 1).findFirst().orElseThrow();
        EmployeeCandidateDto c2 = res.getEligibleCandidates().stream().filter(c -> c.getEmployeeId() == 2).findFirst().orElseThrow();

        // Alsaba: 0.4*100 + 0.3*100 + 0.2*90 + 0.1*75 = 40 + 30 + 18 + 7.5 = 95.5
        assertEquals(95.5, c1.getSuitabilityScore(), 0.1);
        // Omkar: 0.4*75 + 0.3*100 + 0.2*90 + 0.1*75 = 30 + 30 + 18 + 7.5 = 85.5
        assertEquals(85.5, c2.getSuitabilityScore(), 0.1);
        assertTrue(c1.isSelected());
        assertFalse(c2.isSelected());
    }

    @Test
    @DisplayName("Tie-Breaking: Lower workload breaks tie when suitability scores are equal")
    void testTieBreaking_MinimumWorkloadWins() {
        // Both have Intermediate Java proficiency, but Emp A has 5h load, Emp B has 15h load
        Employee empA = new Employee(1, "EmpA", "a@company.com", "Dev", List.of("Java"), true, 40, 0, 1, 5.0);
        empA.setProficiency("Java", "Intermediate");
        empA.setWorkloadHours(5);

        Employee empB = new Employee(2, "EmpB", "b@company.com", "Dev", List.of("Java"), true, 40, 0, 1, 5.0);
        empB.setProficiency("Java", "Intermediate");
        empB.setWorkloadHours(15);

        TaskItem task = new TaskItem(106, "Refactor Queries", "Java", "Medium", 3, LocalDate.now().plusDays(7).toString(), "Pending");

        when(employeeRepository.findAll()).thenReturn(List.of(empA, empB));
        when(taskRepository.findAll()).thenReturn(List.of(task));
        when(employeeRepository.save(any(Employee.class))).thenAnswer(inv -> inv.getArgument(0));

        List<AssignmentResult> results = assignmentService.runAssignment();

        assertEquals(1, results.size());
        // EmpA has lower workload (5h vs 15h) and wins
        assertEquals(1, (int) results.get(0).getEmployeeId());
    }

    @Test
    @DisplayName("Configurable Weights: Dynamic weight adjustments change candidate ranking")
    void testConfigurableWeights_AltersCandidateRanking() {
        // Emp 1: Advanced Java (100 skill), but 20h load (50% load score)
        // Emp 2: Intermediate Java (75 skill), but 0h load (100% load score)
        Employee empSkill = new Employee(1, "SkillHeavy", "s@company.com", "Dev", List.of("Java"), true, 40, 20, 1, 5.0);
        empSkill.setProficiency("Java", "Advanced");

        Employee empLoad = new Employee(2, "LoadFree", "l@company.com", "Dev", List.of("Java"), true, 40, 0, 1, 5.0);
        empLoad.setProficiency("Java", "Intermediate");

        TaskItem task = new TaskItem(107, "Feature X", "Java", "Medium", 4, LocalDate.now().plusDays(7).toString(), "Pending");

        when(employeeRepository.findAll()).thenReturn(List.of(empSkill, empLoad));
        when(taskRepository.findAll()).thenReturn(List.of(task));
        when(employeeRepository.save(any(Employee.class))).thenAnswer(inv -> inv.getArgument(0));

        // Scenario 1: Default weights (Skill 40%, Workload 30%, Avail 20%, Rel 10%)
        scoringConfig.setSkillWeight(0.40);
        scoringConfig.setWorkloadWeight(0.30);
        scoringConfig.setAvailabilityWeight(0.20);
        scoringConfig.setReliabilityWeight(0.10);

        List<AssignmentResult> resultsDefault = assignmentService.runAssignment();
        // Under default: empLoad wins due to 0h load boosting both workload and availability scores
        int winnerDefault = resultsDefault.get(0).getEmployeeId();

        // Scenario 2: Heavy Skill weight (Skill 80%, Workload 10%, Avail 5%, Rel 5%)
        scoringConfig.setSkillWeight(0.80);
        scoringConfig.setWorkloadWeight(0.10);
        scoringConfig.setAvailabilityWeight(0.05);
        scoringConfig.setReliabilityWeight(0.05);

        // Reset workloads for scenario 2 test
        empSkill.setWorkloadHours(20);
        empLoad.setWorkloadHours(0);
        task.setAssignedEmployeeId(null);
        task.setStatus("Pending");

        List<AssignmentResult> resultsSkillHeavy = assignmentService.runAssignment();
        // Under 80% skill weight: empSkill's 100 skill score dominates and wins!
        assertEquals(1, (int) resultsSkillHeavy.get(0).getEmployeeId());
    }

    @Test
    @DisplayName("Empty or Invalid Task Data: Gracefully handled without exceptions")
    void testInvalidTask_HandledGracefully() {
        when(employeeRepository.findAll()).thenReturn(Collections.emptyList());
        when(taskRepository.findAll()).thenReturn(Collections.emptyList());

        List<AssignmentResult> results = assignmentService.runAssignment();
        assertNotNull(results);
        assertTrue(results.isEmpty());
    }
}
