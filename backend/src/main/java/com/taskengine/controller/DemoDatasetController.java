package com.taskengine.controller;

import com.taskengine.model.TaskItem;
import com.taskengine.repository.EmployeeRepository;
import com.taskengine.repository.TaskItemRepository;
import com.taskengine.service.DemoDatasetService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/demo")
@CrossOrigin(origins = "*")
public class DemoDatasetController {

    private final DemoDatasetService demoDatasetService;
    private final EmployeeRepository employeeRepository;
    private final TaskItemRepository taskRepository;

    public DemoDatasetController(DemoDatasetService demoDatasetService,
                                 EmployeeRepository employeeRepository,
                                 TaskItemRepository taskRepository) {
        this.demoDatasetService = demoDatasetService;
        this.employeeRepository = employeeRepository;
        this.taskRepository = taskRepository;
    }

    @PostMapping("/seed")
    public ResponseEntity<Map<String, Object>> seedDataset(@RequestParam(defaultValue = "false") boolean force) {
        Map<String, Object> result = demoDatasetService.seedRealisticDataset(force);
        return ResponseEntity.ok(result);
    }

    @PostMapping("/reset")
    public ResponseEntity<Map<String, Object>> resetDataset() {
        Map<String, Object> result = demoDatasetService.seedRealisticDataset(true);
        return ResponseEntity.ok(result);
    }

    @GetMapping("/status")
    public ResponseEntity<Map<String, Object>> getDatasetStatus() {
        long totalEmployees = employeeRepository.count();
        List<TaskItem> allTasks = taskRepository.findAll();
        long activeTasks = allTasks.stream().filter(t -> !"Completed".equalsIgnoreCase(t.getStatus())).count();
        long pending = allTasks.stream().filter(t -> "Pending".equalsIgnoreCase(t.getStatus())).count();
        long assigned = allTasks.stream().filter(t -> "Assigned".equalsIgnoreCase(t.getStatus())).count();
        long inProgress = allTasks.stream().filter(t -> "In Progress".equalsIgnoreCase(t.getStatus())).count();
        long paused = allTasks.stream().filter(t -> "Paused".equalsIgnoreCase(t.getStatus())).count();
        long completed = allTasks.stream().filter(t -> "Completed".equalsIgnoreCase(t.getStatus())).count();

        return ResponseEntity.ok(Map.of(
                "totalEmployees", totalEmployees,
                "activeTasks", activeTasks,
                "pendingTasks", pending,
                "assignedTasks", assigned,
                "inProgressTasks", inProgress,
                "pausedTasks", paused,
                "completedTasks", completed,
                "datasetReady", totalEmployees >= 50 && activeTasks >= 100
        ));
    }
}
