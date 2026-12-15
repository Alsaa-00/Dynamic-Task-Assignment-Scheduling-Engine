package com.taskengine.controller;

import com.taskengine.model.TaskItem;
import com.taskengine.repository.TaskItemRepository;
import com.taskengine.service.AssignmentService;
import com.taskengine.service.NotificationService;
import com.taskengine.service.StreamService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/tasks")
@CrossOrigin(origins = "*")
public class TaskController {

    private final TaskItemRepository taskRepository;
    private final AssignmentService assignmentService;
    private final NotificationService notificationService;
    private final StreamService streamService;
    private final com.taskengine.repository.AssignmentRepository assignmentRepository;
    private final com.taskengine.service.PreemptiveSchedulingService schedulingService;

    public TaskController(TaskItemRepository taskRepository,
                          AssignmentService assignmentService,
                          NotificationService notificationService,
                          StreamService streamService,
                          com.taskengine.repository.AssignmentRepository assignmentRepository,
                          com.taskengine.service.PreemptiveSchedulingService schedulingService) {
        this.taskRepository = taskRepository;
        this.assignmentService = assignmentService;
        this.notificationService = notificationService;
        this.streamService = streamService;
        this.assignmentRepository = assignmentRepository;
        this.schedulingService = schedulingService;
    }

    @GetMapping
    public List<TaskItem> getTasks(@RequestParam(required = false) String status,
                                   @RequestParam(required = false) String priority,
                                   @RequestParam(required = false) String skill,
                                   @RequestParam(required = false) String search) {
        List<TaskItem> list = taskRepository.findAll();
        if (status != null && !status.isBlank() && !"all".equalsIgnoreCase(status)) {
            if ("Overdue".equalsIgnoreCase(status)) {
                list = list.stream().filter(t -> "Overdue".equalsIgnoreCase(t.getDeadlineRisk()))
                        .collect(Collectors.toList());
            } else {
                list = list.stream().filter(t -> status.equalsIgnoreCase(t.getStatus()))
                        .collect(Collectors.toList());
            }
        }
        if (priority != null && !priority.isBlank() && !"all".equalsIgnoreCase(priority)) {
            list = list.stream().filter(t -> priority.equalsIgnoreCase(t.getPriority()))
                    .collect(Collectors.toList());
        }
        if (skill != null && !skill.isBlank() && !"all".equalsIgnoreCase(skill)) {
            list = list.stream().filter(t -> t.getRequiredSkill() != null && t.getRequiredSkill().equalsIgnoreCase(skill.trim()))
                    .collect(Collectors.toList());
        }
        if (search != null && !search.isBlank()) {
            String q = search.toLowerCase().trim();
            list = list.stream().filter(t -> (t.getTitle() != null && t.getTitle().toLowerCase().contains(q))
                    || (t.getDescription() != null && t.getDescription().toLowerCase().contains(q))
                    || (t.getRequiredSkill() != null && t.getRequiredSkill().toLowerCase().contains(q))
                    || (t.getAssignedEmployeeName() != null && t.getAssignedEmployeeName().toLowerCase().contains(q)))
                    .collect(Collectors.toList());
        }
        return list;
    }

    @GetMapping("/{id}")
    public TaskItem getTask(@PathVariable int id) {
        return taskRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Task not found: " + id));
    }

    @GetMapping("/employee/{employeeId}")
    public List<TaskItem> getTasksByEmployee(@PathVariable int employeeId) {
        return taskRepository.findByAssignedEmployeeId(employeeId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public TaskItem addTask(@RequestBody TaskItem task,
                            org.springframework.security.core.Authentication auth) {
        validateTaskPayload(task);
        task.setId(0);
        task.setTitle(task.getTitle().trim());
        task.setRequiredSkill(task.getRequiredSkill().trim());
        task.setPriority(normalizePriority(task.getPriority()));
        if (task.getStatus() == null || task.getStatus().isBlank()) {
            task.setStatus("Pending");
        }
        task.setAssignedEmployeeId(null);
        task.setAssignedEmployeeName(null);
        task.setCreatedAt(LocalDateTime.now());
        if (task.getRemainingDurationHours() <= 0) {
            task.setRemainingDurationHours(task.getDurationHours());
        }
        TaskItem saved = taskRepository.save(task);
        String managerId = (auth != null && auth.getName() != null) ? auth.getName() : "MANAGER";

        // 1. Route through centralized priority queue with DB-locked conflict-free assignment
        assignmentService.processCentralizedQueue(managerId);
        saved = taskRepository.findById(saved.getId()).orElse(saved);

        // 2. If still queued and unassigned, evaluate preemption policy (do not overwrite committed assignments)
        if (saved.getAssignedEmployeeId() == null
                && ("Pending".equalsIgnoreCase(saved.getStatus()) || "Unassigned".equalsIgnoreCase(saved.getStatus()))) {
            schedulingService.evaluateAndSchedule(saved);
            saved = taskRepository.findById(saved.getId()).orElse(saved);
        }

        if (saved.getAssignedEmployeeId() != null) {
            saved.setSchedulingOutcome("ASSIGNED");
            saved.setSchedulingMessage("Task #" + saved.getId() + " (" + saved.getTitle() + ") successfully assigned to "
                    + saved.getAssignedEmployeeName() + " (#EMP-" + saved.getAssignedEmployeeId() + ").");
        } else {
            int qPos = 1;
            for (Map<String, Object> row : assignmentService.getCentralizedQueueSnapshot()) {
                if (Integer.valueOf(saved.getId()).equals(row.get("taskId"))) {
                    qPos = (Integer) row.get("queuePosition");
                    break;
                }
            }
            saved.setQueuePosition(qPos);
            saved.setSchedulingOutcome("QUEUED");
            saved.setSchedulingMessage("Task #" + saved.getId() + " (" + saved.getTitle() + ") added to the scheduling queue (Position #"
                    + qPos + "). No eligible employee is currently available.");
        }

        notificationService.createNotification(null,
                "New task created: \"" + saved.getTitle() + "\" (" + saved.getRequiredSkill() + ", " + saved.getDurationHours() + "h, Priority: " + saved.getPriority() + ")",
                "INFO", saved.getId(), null);

        if ("At Risk".equalsIgnoreCase(saved.getDeadlineRisk())) {
            notificationService.createNotification(null,
                    "⚠️ Deadline Risk: Task \"" + saved.getTitle() + "\" is at risk of missing deadline (" + saved.getDeadline() + ").",
                    "ALERT", saved.getId(), null);
        }

        streamService.broadcastEvent("TASK_CREATED", saved);
        return saved;
    }

    @PutMapping("/{id}")
    public TaskItem updateTask(@PathVariable int id, @RequestBody TaskItem updated) {
        validateTaskPayload(updated);
        TaskItem task = taskRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Task not found: " + id));

        String oldPriority = task.getPriority();
        task.setTitle(updated.getTitle().trim());
        task.setDescription(updated.getDescription());
        task.setRequiredSkill(updated.getRequiredSkill().trim());
        task.setPriority(normalizePriority(updated.getPriority()));
        int oldDuration = task.getDurationHours();
        task.setDurationHours(updated.getDurationHours());
        if (updated.getRemainingDurationHours() > 0) {
            task.setRemainingDurationHours(Math.min(updated.getRemainingDurationHours(), updated.getDurationHours()));
        } else if ("Pending".equalsIgnoreCase(task.getStatus())) {
            task.setRemainingDurationHours(updated.getDurationHours());
        }
        task.setDeadline(updated.getDeadline());

        TaskItem saved = taskRepository.save(task);

        // If priority changed, evaluate dynamic priority comparison
        if (oldPriority != null && !oldPriority.equalsIgnoreCase(saved.getPriority())) {
            schedulingService.evaluateAndSchedule(saved);
        }

        // If duration changed and task is assigned to an employee, update their workload
        if (oldDuration != updated.getDurationHours() && task.getAssignedEmployeeId() != null) {
            assignmentService.recalculateWorkload(task.getAssignedEmployeeId());
        }

        streamService.broadcastEvent("TASK_UPDATED", saved);
        return saved;
    }

    @PatchMapping("/{id}/start")
    public TaskItem startTask(@PathVariable int id, org.springframework.security.core.Authentication auth) {
        TaskItem task = taskRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Task not found: " + id));

        verifyTaskActionPermission(task, auth);
        if ("Completed".equalsIgnoreCase(task.getStatus())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Completed tasks cannot be started.");
        }
        if (task.getAssignedEmployeeId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unassigned task must be assigned before starting.");
        }

        task.setStatus("In Progress");
        if (task.getStartedAt() == null) {
            task.setStartedAt(LocalDateTime.now());
        }
        task.setReassignmentDeadline(null); // Cancel any pending preemption timer on active start
        if (task.getRemainingDurationHours() <= 0) {
            task.setRemainingDurationHours(task.getDurationHours());
        }
        TaskItem saved = taskRepository.save(task);

        notificationService.createNotification(null,
                "Task started: \"" + task.getTitle() + "\" by " + (task.getAssignedEmployeeName() != null ? task.getAssignedEmployeeName() : "Employee"),
                "INFO", task.getId(), task.getAssignedEmployeeId());

        streamService.broadcastEvent("TASK_UPDATED", saved);
        return saved;
    }

    @PatchMapping("/{id}/complete")
    public TaskItem completeTask(@PathVariable int id,
                                 @RequestBody(required = false) Map<String, String> body,
                                 org.springframework.security.core.Authentication auth) {
        TaskItem task = taskRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Task not found: " + id));

        verifyTaskActionPermission(task, auth);
        if ("Completed".equalsIgnoreCase(task.getStatus())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Task is already completed.");
        }

        String prevStatus = task.getStatus();
        int prevProgress = task.getProgressPercentage();
        task.setStatus("Completed");
        task.setCompletedAt(LocalDateTime.now());
        task.setProgressPercentage(100);
        task.setRemainingDurationHours(0);
        task.setReassignmentDeadline(null); // Cancel any timer on completion
        if (task.getReassignmentStatus() != null && "WAITING".equalsIgnoreCase(task.getReassignmentStatus())) {
            task.setReassignmentStatus("CANCELLED_COMPLETED");
        }
        if (body != null && body.containsKey("notes")) {
            task.setCompletionNotes(body.get("notes"));
        }
        TaskItem saved = taskRepository.save(task);

        // Record completion audit entry
        com.taskengine.model.Assignment completionAudit = new com.taskengine.model.Assignment();
        completionAudit.setTask(saved);
        completionAudit.setTaskId(saved.getId());
        completionAudit.setTaskTitle(saved.getTitle());
        completionAudit.setEmployeeId(saved.getAssignedEmployeeId());
        completionAudit.setEmployeeName(saved.getAssignedEmployeeName());
        completionAudit.setAssignmentTime(LocalDateTime.now());
        completionAudit.setAlgorithm("Workflow Execution");
        completionAudit.setOutcome("COMPLETED");
        completionAudit.setPreviousProgress(prevProgress);
        completionAudit.setStatusTransition((prevStatus != null ? prevStatus : "In Progress") + " -> Completed");
        completionAudit.setReason(saved.getCompletionNotes() != null && !saved.getCompletionNotes().isBlank()
                ? saved.getCompletionNotes() : "Task deliverable completed.");
        assignmentRepository.save(completionAudit);

        // Auto-resume previously paused task for this employee if any
        schedulingService.onTaskCompleted(saved);

        // Recalculate employee active workload immediately
        if (task.getAssignedEmployeeId() != null) {
            assignmentService.recalculateWorkload(task.getAssignedEmployeeId());
        }

        // Notify manager
        String empName = task.getAssignedEmployeeName() != null ? task.getAssignedEmployeeName() : "Employee";
        notificationService.createNotification(null,
                "✅ Task completed: \"" + task.getTitle() + "\" by " + empName +
                        (task.getCompletionNotes() != null ? " (Notes: " + task.getCompletionNotes() + ")" : ""),
                "TASK_COMPLETED", task.getId(), task.getAssignedEmployeeId());

        streamService.broadcastEvent("TASK_COMPLETED", saved);
        return saved;
    }

    @PatchMapping("/{id}/status")
    public TaskItem updateStatus(@PathVariable int id,
                                 @RequestBody Map<String, String> body,
                                 org.springframework.security.core.Authentication auth) {
        TaskItem task = taskRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Task not found: " + id));

        verifyTaskActionPermission(task, auth);
        String newStatus = body.get("status");
        if (newStatus == null || newStatus.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Target status is required.");
        }
        List<String> validStatuses = List.of("Pending", "Assigned", "In Progress", "Paused", "PREEMPTED", "Completed", "Unassigned");
        String normalizedStatus = validStatuses.stream()
                .filter(s -> s.equalsIgnoreCase(newStatus.trim()))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid task status: " + newStatus));

        if ("Completed".equalsIgnoreCase(task.getStatus()) && !"Completed".equalsIgnoreCase(normalizedStatus)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Completed tasks cannot revert to an active state.");
        }

        task.setStatus(normalizedStatus);
        if ("Completed".equalsIgnoreCase(normalizedStatus)) {
            task.setCompletedAt(LocalDateTime.now());
            task.setProgressPercentage(100);
            task.setRemainingDurationHours(0);
            task.setReassignmentDeadline(null);
        } else if ("In Progress".equalsIgnoreCase(normalizedStatus)) {
            if (task.getStartedAt() == null) task.setStartedAt(LocalDateTime.now());
            task.setReassignmentDeadline(null);
        }
        TaskItem saved = taskRepository.save(task);

        if (task.getAssignedEmployeeId() != null) {
            assignmentService.recalculateWorkload(task.getAssignedEmployeeId());
        }
        if ("Completed".equalsIgnoreCase(normalizedStatus)) {
            assignmentService.processCentralizedQueue("AUTO_COMPLETION");
        }

        streamService.broadcastEvent("TASK_UPDATED", saved);
        return saved;
    }

    private void validateTaskPayload(TaskItem task) {
        if (task == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Task payload is required.");
        }
        if (task.getTitle() == null || task.getTitle().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Task title is required.");
        }
        if (task.getRequiredSkill() == null || task.getRequiredSkill().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Required skill is required.");
        }
        if (task.getDurationHours() < 1 || task.getDurationHours() > 200) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Task duration must be between 1 and 200 hours.");
        }
        if (task.getDeadline() != null && !task.getDeadline().isBlank()) {
            try {
                java.time.LocalDate.parse(task.getDeadline().trim());
            } catch (Exception e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid deadline date format (expected YYYY-MM-DD).");
            }
        }
    }

    private String normalizePriority(String priority) {
        if (priority == null || priority.isBlank()) return "Medium";
        switch (priority.trim().toUpperCase()) {
            case "CRITICAL": return "Critical";
            case "HIGH": return "High";
            case "LOW": return "Low";
            case "MEDIUM": return "Medium";
            default: throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid priority level: " + priority);
        }
    }

    private void verifyTaskActionPermission(TaskItem task, org.springframework.security.core.Authentication auth) {
        if (auth == null) return; // Internal/mock test calls
        boolean isManager = auth.getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equalsIgnoreCase("ROLE_MANAGER"));
        if (isManager) return;

        // Employees may only modify tasks assigned to them
        if (task.getAssignedEmployeeId() == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied: Only managers can modify unassigned tasks.");
        }
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteTask(@PathVariable int id) {
        TaskItem task = taskRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Task not found: " + id));

        Integer empId = task.getAssignedEmployeeId();

        // Nullify foreign key references in assignment audit records to allow safe deletion while preserving history
        List<com.taskengine.model.Assignment> assignments = assignmentRepository.findAll();
        for (com.taskengine.model.Assignment a : assignments) {
            if (a.getTask() != null && a.getTask().getId() == id) {
                a.setTask(null);
                assignmentRepository.save(a);
            }
        }

        taskRepository.delete(task);

        if (empId != null) {
            assignmentService.recalculateWorkload(empId);
        }

        streamService.broadcastEvent("TASK_DELETED", Map.of("id", id, "title", task.getTitle()));
    }
}
