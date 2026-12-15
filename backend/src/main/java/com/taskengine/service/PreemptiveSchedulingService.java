package com.taskengine.service;

import com.taskengine.model.Assignment;
import com.taskengine.model.AssignmentConfiguration;
import com.taskengine.model.Employee;
import com.taskengine.model.PreemptionRecord;
import com.taskengine.model.TaskItem;
import com.taskengine.repository.AssignmentConfigurationRepository;
import com.taskengine.repository.AssignmentRepository;
import com.taskengine.repository.EmployeeRepository;
import com.taskengine.repository.PreemptionRecordRepository;
import com.taskengine.repository.TaskItemRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class PreemptiveSchedulingService {

    private final TaskItemRepository taskRepository;
    private final EmployeeRepository employeeRepository;
    private final PreemptionRecordRepository preemptionRepository;
    private final AssignmentRepository assignmentRepository;
    private final NotificationService notificationService;
    private final StreamService streamService;
    private final AssignmentConfigurationRepository configRepository;
    private final AssignmentService assignmentService;
    private final Set<String> sentMonitoringAlerts = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Object schedulingLock = new Object();

    public PreemptiveSchedulingService(TaskItemRepository taskRepository,
                                       EmployeeRepository employeeRepository,
                                       PreemptionRecordRepository preemptionRepository,
                                       AssignmentRepository assignmentRepository,
                                       NotificationService notificationService,
                                       StreamService streamService) {
        this(taskRepository, employeeRepository, preemptionRepository, assignmentRepository, notificationService, streamService, null, null);
    }

    @Autowired
    public PreemptiveSchedulingService(TaskItemRepository taskRepository,
                                       EmployeeRepository employeeRepository,
                                       PreemptionRecordRepository preemptionRepository,
                                       AssignmentRepository assignmentRepository,
                                       NotificationService notificationService,
                                       StreamService streamService,
                                       @Autowired(required = false) AssignmentConfigurationRepository configRepository,
                                       @Autowired(required = false) @Lazy AssignmentService assignmentService) {
        this.taskRepository = taskRepository;
        this.employeeRepository = employeeRepository;
        this.preemptionRepository = preemptionRepository;
        this.assignmentRepository = assignmentRepository;
        this.notificationService = notificationService;
        this.streamService = streamService;
        this.configRepository = configRepository;
        this.assignmentService = assignmentService;
    }

    public int getPreemptionTimeoutMinutes() {
        if (configRepository != null) {
            try {
                Optional<AssignmentConfiguration> opt = configRepository.findById(1);
                if (opt.isPresent()) {
                    return opt.get().getPreemptionTimeoutMinutes();
                }
            } catch (Exception ignored) {}
        }
        return 30; // Default 30 minutes
    }

    /**
     * Priority Hierarchy:
     * Critical (0) > High (1) > Medium (2) > Low (3)
     */
    public int priorityRank(String priority) {
        if (priority == null) return 2; // Default Medium
        switch (priority.trim().toUpperCase()) {
            case "CRITICAL": return 0;
            case "HIGH": return 1;
            case "MEDIUM": return 2;
            case "LOW": return 3;
            default: return 4;
        }
    }

    public boolean isHigherPriority(String p1, String p2) {
        return priorityRank(p1) < priorityRank(p2);
    }

    /**
     * Evaluates a new or pending task for Priority-Based Preemptive Scheduling.
     * 1. Checks all eligibility constraints (Skill, Availability, Workload Capacity, Deadline Feasibility).
     * 2. Selects best employee using Greedy Minimum Workload.
     * 3. If employee is executing a lower-priority task, pauses it (preserving progress & remaining time)
     *    and starts the higher-priority task immediately.
     * 4. If current task has equal or higher priority, does not interrupt (queues task as Assigned).
     * 5. If no employee is eligible, retains task as Pending/Unassigned and notifies manager.
     */
    @Transactional
    public Map<String, Object> evaluateAndSchedule(TaskItem task) {
        Map<String, Object> result = new HashMap<>();
        List<Employee> allEmployees = employeeRepository.findAll();
        List<TaskItem> allTasks = taskRepository.findAll();

        String requiredSkill = task.getRequiredSkill() != null ? task.getRequiredSkill().trim() : "";
        int duration = task.getDurationHours();
        LocalDate deadlineDate = parseLocalDate(task.getDeadline());
        LocalDate today = LocalDate.now();

        // 1. Check deadline validity
        boolean isDeadlineExpired = (deadlineDate != null && deadlineDate.isBefore(today));
        int availableWorkingHours = Integer.MAX_VALUE;
        if (deadlineDate != null && !isDeadlineExpired) {
            long daysRemaining = ChronoUnit.DAYS.between(today, deadlineDate);
            availableWorkingHours = (int) (Math.max(1, daysRemaining) * 8);
        }

        if (isDeadlineExpired) {
            task.setStatus("Unassigned");
            taskRepository.save(task);
            String failMsg = "Deadline cannot be met: Task deadline has expired on " + deadlineDate;
            notificationService.createNotification(null,
                    "⚠️ Unassigned Task Alert: " + task.getPriority() + " task \"" + task.getTitle() + "\" expired on " + deadlineDate,
                    "ALERT", task.getId(), null);
            result.put("action", "UNASSIGNED");
            result.put("message", failMsg);
            result.put("task", task);
            return result;
        }

        // 2. Filter eligible employees based on:
        //    A. Required Skill Matching
        //    B. Employee Availability
        //    C. Workload Capacity
        //    D. Deadline Feasibility
        List<Employee> eligible = new ArrayList<>();
        for (Employee emp : allEmployees) {
            boolean hasSkill = emp.getSkills() != null && emp.getSkills().stream()
                    .anyMatch(s -> s.equalsIgnoreCase(requiredSkill));
            boolean available = emp.isAvailable();
            boolean withinCapacity = (emp.getWorkloadHours() + duration) <= emp.getMaxWorkload();

            boolean deadlineFeasible = true;
            if (deadlineDate != null) {
                if (duration > availableWorkingHours || (emp.getWorkloadHours() + duration) > availableWorkingHours) {
                    deadlineFeasible = false;
                }
            }

            if (hasSkill && available && withinCapacity && deadlineFeasible) {
                eligible.add(emp);
            }
        }

        // 3. No eligible employee scenario
        if (eligible.isEmpty()) {
            task.setStatus("Unassigned");
            task.setAssignedEmployeeId(null);
            task.setAssignedEmployeeName(null);
            taskRepository.save(task);

            String reason;
            boolean anySkill = allEmployees.stream().anyMatch(e -> e.getSkills() != null && e.getSkills().stream().anyMatch(s -> s.equalsIgnoreCase(requiredSkill)));
            if (!anySkill) {
                reason = "No employee with the required skill [" + requiredSkill + "]";
            } else {
                boolean anyAvail = allEmployees.stream().filter(e -> e.getSkills() != null && e.getSkills().stream().anyMatch(s -> s.equalsIgnoreCase(requiredSkill))).anyMatch(Employee::isAvailable);
                if (!anyAvail) {
                    reason = "Employee unavailable: skilled employees are currently marked unavailable";
                } else {
                    reason = "Insufficient workload capacity or deadline infeasibility";
                }
            }

            notificationService.createNotification(null,
                    "⚠️ Unassigned Task Alert: " + task.getPriority() + " task \"" + task.getTitle() + "\" could not be assigned: " + reason,
                    "ALERT", task.getId(), null);

            streamService.broadcastEvent("TASK_UNASSIGNED", Map.of(
                    "taskId", task.getId(),
                    "title", task.getTitle(),
                    "priority", task.getPriority(),
                    "reason", reason
            ));

            result.put("action", "UNASSIGNED");
            result.put("message", reason);
            result.put("task", task);
            return result;
        }

        // 4. Check if any eligible employee is currently executing a lower-priority task to preempt
        List<Employee> preemptionCandidates = new ArrayList<>();
        Map<Integer, TaskItem> executingTaskMap = new HashMap<>();

        int maxPreemptProgress = 85;
        if (configRepository != null) {
            try {
                maxPreemptProgress = configRepository.findById(1)
                        .map(AssignmentConfiguration::getMaxPreemptionProgressPercent)
                        .orElse(85);
            } catch (Exception ignored) {}
        }

        for (Employee emp : eligible) {
            TaskItem executing = taskRepository.findByAssignedEmployeeId(emp.getId()).stream()
                    .filter(t -> "In Progress".equalsIgnoreCase(t.getStatus()))
                    .findFirst()
                    .orElse(null);
            if (executing != null
                    && executing.isInterruptible()
                    && executing.getProgressPercentage() < maxPreemptProgress
                    && isHigherPriority(task.getPriority(), executing.getPriority())) {
                preemptionCandidates.add(emp);
                executingTaskMap.put(emp.getId(), executing);
            }
        }

        if (!preemptionCandidates.isEmpty()) {
            // Select candidate with minimum workload and deterministic tie-breakers
            preemptionCandidates.sort((a, b) -> compareCandidates(a, b, allTasks));
            Employee selected = preemptionCandidates.get(0);
            TaskItem currentExecuting = executingTaskMap.get(selected.getId());

            int workloadBefore = selected.getWorkloadHours();
            int workloadAfter = workloadBefore + duration;
            selected.setWorkloadHours(workloadAfter);
            employeeRepository.save(selected);

            // PREEMPTION OCCURS: High/Critical preempts Medium/Low
            pauseExecutingTask(currentExecuting, task);

            // Assign and immediately start the higher priority task
            task.setAssignedEmployeeId(selected.getId());
            task.setAssignedEmployeeName(selected.getName());
            task.setStatus("In Progress");
            task.setStartedAt(LocalDateTime.now());
            task.setRemainingDurationHours(duration);
            task.setProgressPercentage(0);
            TaskItem savedNewTask = taskRepository.save(task);

            String preemptionMsg = String.format("%s-priority task assigned. %s-priority task paused and will resume after completion.",
                    task.getPriority(), currentExecuting.getPriority());

            // Save Preemption Audit Record
            PreemptionRecord pr = new PreemptionRecord(
                    savedNewTask.getId(), savedNewTask.getTitle(), savedNewTask.getPriority(),
                    currentExecuting.getId(), currentExecuting.getTitle(), currentExecuting.getPriority(),
                    selected.getId(), selected.getName(),
                    currentExecuting.getRemainingDurationHours(),
                    currentExecuting.getProgressPercentage(),
                    preemptionMsg
            );
            pr.setReassignmentDeadline(currentExecuting.getReassignmentDeadline());
            pr.setReassignmentReason("TIMEOUT");
            pr.setReassignmentStatus("WAITING");
            preemptionRepository.save(pr);

            // Record in Assignment History
            Assignment assignment = new Assignment();
            assignment.setTask(savedNewTask);
            assignment.setEmployee(selected);
            assignment.setTaskId(savedNewTask.getId());
            assignment.setTaskTitle(savedNewTask.getTitle());
            assignment.setEmployeeId(selected.getId());
            assignment.setEmployeeName(selected.getName());
            assignment.setAssignmentTime(LocalDateTime.now());
            assignment.setAlgorithm("Priority-Based Preemptive Scheduling");
            assignment.setWorkloadBefore(workloadBefore);
            assignment.setWorkloadAfter(workloadAfter);
            assignment.setOutcome("PREEMPTED");
            assignment.setPreviousEmployeeId(selected.getId());
            assignment.setPreviousEmployeeName(selected.getName());
            assignment.setPreviousProgress(currentExecuting.getProgressPercentage());
            assignment.setStatusTransition("In Progress -> PREEMPTED (Queued " + savedNewTask.getPriority() + ")");
            assignment.setReason("Preempted lower-priority task #" + currentExecuting.getId() + " (\"" + currentExecuting.getTitle() + "\", " + currentExecuting.getPriority() + "). " + preemptionMsg);
            assignmentRepository.save(assignment);

            // Notify Employee
            notificationService.createNotification(selected.getId(),
                    "⚠️ Task \"" + currentExecuting.getTitle() + "\" (" + currentExecuting.getPriority() + ") has been PAUSED. Preempted by " + savedNewTask.getPriority() + " task \"" + savedNewTask.getTitle() + "\".",
                    "TASK_PAUSED", currentExecuting.getId(), selected.getId());

            notificationService.createNotification(selected.getId(),
                    "🚀 High-priority task \"" + savedNewTask.getTitle() + "\" (" + savedNewTask.getPriority() + ") assigned and started immediately.",
                    "TASK_ASSIGNED", savedNewTask.getId(), selected.getId());

            // Notify Manager
            notificationService.createNotification(null,
                    "⚡ Preemption Alert: " + preemptionMsg + " (Employee: " + selected.getName() + ")",
                    "INFO", savedNewTask.getId(), selected.getId());

            streamService.broadcastEvent("TASK_PREEMPTED", Map.of(
                    "preemptingTaskId", savedNewTask.getId(),
                    "preemptingTitle", savedNewTask.getTitle(),
                    "preemptedTaskId", currentExecuting.getId(),
                    "preemptedTitle", currentExecuting.getTitle(),
                    "employeeName", selected.getName(),
                    "message", preemptionMsg
            ));

            result.put("action", "PREEMPTED");
            result.put("preemptedTask", currentExecuting);
            result.put("preemptingTask", savedNewTask);
            result.put("message", preemptionMsg);
            result.put("employee", selected);
            return result;

        } else {
            // NO PREEMPTION OCCURS:
            // No eligible employee is currently executing a lower-priority task.
            // Task remains Pending in the backlog for Greedy Heuristic Assignment.
            result.put("action", "PENDING");
            result.put("message", "No executing lower-priority task to preempt; task remains Pending for heuristic assignment.");
            result.put("task", task);
            return result;
        }
    }

    /**
     * Pauses an executing task, calculating and preserving its progress and remaining hours.
     */
    private void pauseExecutingTask(TaskItem task, TaskItem preemptingTask) {
        int initialDuration = task.getDurationHours();
        int remaining = task.getRemainingDurationHours();

        // Calculate progress from startedAt to now if available
        if (task.getStartedAt() != null) {
            long minutesElapsed = Math.max(1, Duration.between(task.getStartedAt(), LocalDateTime.now()).toMinutes());
            double hoursElapsed = minutesElapsed / 60.0;
            if (hoursElapsed > initialDuration * 0.9) {
                hoursElapsed = initialDuration * 0.5; // Cap at 50% to ensure task remaining work is preserved
            }
            int calculatedRemaining = (int) Math.max(1, Math.round(initialDuration - hoursElapsed));
            remaining = Math.min(remaining, calculatedRemaining);
        } else {
            remaining = Math.max(1, initialDuration / 2);
        }

        int progress = (int) Math.min(90, Math.round(((double) (initialDuration - remaining) / initialDuration) * 100));

        LocalDateTime now = LocalDateTime.now();
        int timeoutMins = getPreemptionTimeoutMinutes();

        task.setRemainingDurationHours(remaining);
        task.setProgressPercentage(progress);
        task.setStatus("Paused");
        task.setPausedAt(now);
        task.setPreemptedAt(now);
        task.setReassignmentDeadline(now.plusMinutes(timeoutMins));
        if (task.getOriginalEmployeeId() == null && task.getAssignedEmployeeId() != null) {
            task.setOriginalEmployeeId(task.getAssignedEmployeeId());
            task.setOriginalEmployeeName(task.getAssignedEmployeeName());
        }
        task.setReassignmentReason("TIMEOUT");
        task.setReassignmentStatus("WAITING");
        task.setReplacementEmployeeId(null);
        task.setReplacementEmployeeName(null);
        task.setPreemptedByTaskId(preemptingTask.getId());
        task.setPreemptedByTaskTitle(preemptingTask.getTitle());
        task.setPreemptionCount(task.getPreemptionCount() + 1);
        task.setPreemptionMessage("High-priority task assigned. " + task.getPriority() + "-priority task paused. Reassignment timer active (" + timeoutMins + "m).");
        taskRepository.save(task);
    }

    /**
     * Handles task completion: Automatically resumes the highest-priority paused task for that employee.
     */
    @Transactional
    public TaskItem onTaskCompleted(TaskItem completedTask) {
        Integer empId = completedTask.getAssignedEmployeeId();
        if (empId == null) return null;

        Employee employee = employeeRepository.findById(empId).orElse(null);
        if (employee == null) return null;

        // Find paused tasks for this employee
        List<TaskItem> pausedTasks = taskRepository.findByAssignedEmployeeId(empId).stream()
                .filter(t -> "Paused".equalsIgnoreCase(t.getStatus()))
                .collect(Collectors.toList());

        if (!pausedTasks.isEmpty()) {
            // Sort by Priority Queue: Priority (Critical > High > Medium > Low), then earliest deadline, then ID
            pausedTasks.sort(Comparator
                    .comparingInt((TaskItem t) -> priorityRank(t.getPriority()))
                    .thenComparing(t -> parseLocalDate(t.getDeadline()), Comparator.nullsLast(Comparator.naturalOrder()))
                    .thenComparingInt(TaskItem::getId));

            TaskItem taskToResume = pausedTasks.get(0);
            taskToResume.setStatus("In Progress");
            taskToResume.setResumedAt(LocalDateTime.now());
            taskToResume.setReassignmentDeadline(null); // Cancel reassignment timer
            taskToResume.setReassignmentStatus("RESUMED_ORIGINAL");
            taskToResume.setPreemptedByTaskId(null);
            taskToResume.setPreemptedByTaskTitle(null);
            taskToResume.setPreemptionMessage(null);
            TaskItem savedResumed = taskRepository.save(taskToResume);

            // Update preemption record
            Optional<PreemptionRecord> prOpt = preemptionRepository.findTopByPreemptedTaskIdOrderByPreemptedAtDesc(taskToResume.getId());
            if (prOpt.isPresent()) {
                PreemptionRecord pr = prOpt.get();
                pr.setStatus("RESUMED");
                pr.setReassignmentStatus("RESUMED_ORIGINAL");
                pr.setResumedAt(LocalDateTime.now());
                preemptionRepository.save(pr);
            }

            // Notifications
            notificationService.createNotification(empId,
                    "▶️ Resumed Task: \"" + savedResumed.getTitle() + "\" (" + savedResumed.getPriority() + ") has been resumed from saved progress (" + savedResumed.getProgressPercentage() + "% complete, " + savedResumed.getRemainingDurationHours() + "h remaining).",
                    "TASK_RESUMED", savedResumed.getId(), empId);

            notificationService.createNotification(null,
                    "▶️ Task Resumed: \"" + savedResumed.getTitle() + "\" resumed on " + employee.getName() + " following completion of \"" + completedTask.getTitle() + "\".",
                    "INFO", savedResumed.getId(), empId);

            streamService.broadcastEvent("TASK_RESUMED", savedResumed);
            return savedResumed;

        } else {
            // No paused tasks. Check if employee has pending Assigned tasks to promote
            List<TaskItem> assignedQueue = taskRepository.findByAssignedEmployeeId(empId).stream()
                    .filter(t -> "Assigned".equalsIgnoreCase(t.getStatus()))
                    .sorted(Comparator
                            .comparingInt((TaskItem t) -> priorityRank(t.getPriority()))
                            .thenComparing(t -> parseLocalDate(t.getDeadline()), Comparator.nullsLast(Comparator.naturalOrder()))
                            .thenComparingInt(TaskItem::getId))
                    .collect(Collectors.toList());

            if (!assignedQueue.isEmpty()) {
                TaskItem nextTask = assignedQueue.get(0);
                nextTask.setStatus("In Progress");
                nextTask.setStartedAt(LocalDateTime.now());
                TaskItem savedNext = taskRepository.save(nextTask);

                notificationService.createNotification(empId,
                        "🚀 Starting next queued task: \"" + savedNext.getTitle() + "\" (" + savedNext.getPriority() + ")",
                        "TASK_STARTED", savedNext.getId(), empId);

                streamService.broadcastEvent("TASK_STARTED", savedNext);
                return savedNext;
            }
        }
        return null;
    }

    /**
     * Re-evaluates tasks when employee availability changes or emergency is resolved.
     */
    @Transactional
    public void onEmployeeAvailable(Employee emp) {
        if (!emp.isAvailable()) return;
        LocalDateTime now = LocalDateTime.now();

        // Check if employee has any Paused/Waiting tasks (e.g., from emergency grace wait or preemption) to resume first
        List<TaskItem> empTasks = taskRepository.findByAssignedEmployeeId(emp.getId());
        boolean alreadyExecuting = empTasks.stream().anyMatch(t -> "In Progress".equalsIgnoreCase(t.getStatus()));
        if (!alreadyExecuting) {
            List<TaskItem> waitingPaused = empTasks.stream()
                    .filter(t -> "Paused".equalsIgnoreCase(t.getStatus())
                            && ("WAITING".equalsIgnoreCase(t.getReassignmentStatus()) || "NO_REPLACEMENT".equalsIgnoreCase(t.getReassignmentStatus())))
                    .sorted(Comparator
                            .comparingInt((TaskItem t) -> priorityRank(t.getPriority()))
                            .thenComparing(t -> parseLocalDate(t.getDeadline()), Comparator.nullsLast(Comparator.naturalOrder()))
                            .thenComparingInt(TaskItem::getId))
                    .collect(Collectors.toList());

            if (!waitingPaused.isEmpty()) {
                resumePreemptedTaskWithOriginal(waitingPaused.get(0), emp, now);
                return;
            }
        }

        // Fetch pending/unassigned tasks ordered by Priority Queue
        List<TaskItem> pending = taskRepository.findAll().stream()
                .filter(t -> t.getAssignedEmployeeId() == null || "Pending".equalsIgnoreCase(t.getStatus()) || "Unassigned".equalsIgnoreCase(t.getStatus()))
                .sorted(Comparator
                        .comparingInt((TaskItem t) -> priorityRank(t.getPriority()))
                        .thenComparing(t -> parseLocalDate(t.getDeadline()), Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparingInt(TaskItem::getId))
                .collect(Collectors.toList());

        for (TaskItem t : pending) {
            Map<String, Object> scheduleRes = evaluateAndSchedule(t);
            if ("ASSIGNED".equals(scheduleRes.get("action")) || "PREEMPTED".equals(scheduleRes.get("action"))) {
                break; // assigned task to newly available employee
            }
        }
    }

    /**
     * Automatic Preemption Reassignment Background Worker:
     * Scans every 5 seconds for paused tasks whose waiting timers have expired.
     */
    @Scheduled(fixedDelay = 5000)
    @Transactional
    public void processExpiredPreemptedTasks() {
        synchronized (schedulingLock) {
            LocalDateTime now = LocalDateTime.now();
            List<TaskItem> expired = taskRepository.findAll().stream()
                    .filter(t -> ("Paused".equalsIgnoreCase(t.getStatus()) || "PREEMPTED".equalsIgnoreCase(t.getStatus()))
                            && "WAITING".equalsIgnoreCase(t.getReassignmentStatus())
                            && t.getReassignmentDeadline() != null
                            && !t.getReassignmentDeadline().isAfter(now))
                    .collect(Collectors.toList());

            for (TaskItem task : expired) {
                handlePreemptionTimeout(task, now);
            }
        }
    }

    /**
     * Background SLA, Priority Aging, and Deadline Risk Monitor (runs every 60 seconds).
     * Automatically emits deduplicated alerts for upcoming deadlines (<= 24h), overdue tasks, and critical aging.
     */
    @Scheduled(fixedDelay = 60000, initialDelay = 15000)
    @Transactional
    public void checkAgingAndDeadlineAlerts() {
        LocalDate today = LocalDate.now();
        int critMin = 15, highHr = 2, medHr = 24, lowHr = 72, upcomingWindowHours = 24;
        boolean enableDeadlineAlerts = true;
        boolean enableAgingAlerts = true;
        if (configRepository != null) {
            try {
                AssignmentConfiguration cfg = configRepository.findById(1).orElse(null);
                if (cfg != null) {
                    critMin = cfg.getAgingThresholdCriticalMinutes();
                    highHr = cfg.getAgingThresholdHighHours();
                    medHr = cfg.getAgingThresholdMediumHours();
                    lowHr = cfg.getAgingThresholdLowHours();
                    enableDeadlineAlerts = cfg.isEnableDeadlineAlerts();
                    enableAgingAlerts = cfg.isEnableAgingAlerts();
                    upcomingWindowHours = cfg.getUpcomingDeadlineWindowHours();
                }
            } catch (Exception ignored) {}
        }

        List<TaskItem> allTasks = taskRepository.findAll();
        boolean agingEscalated = false;
        long upcomingDays = Math.max(1, (long) Math.ceil(upcomingWindowHours / 24.0));

        for (TaskItem t : allTasks) {
            if ("Completed".equalsIgnoreCase(t.getStatus())) continue;

            // Check Deadline Risks (Overdue / Upcoming within configured window)
            if (enableDeadlineAlerts) {
                LocalDate dl = parseLocalDate(t.getDeadline());
                if (dl != null) {
                    if (dl.isBefore(today) && sentMonitoringAlerts.add(t.getId() + ":OVERDUE:" + today)) {
                        notificationService.createNotification(t.getAssignedEmployeeId(),
                                "🚨 Overdue Task: #" + t.getId() + " \"" + t.getTitle() + "\" passed its deadline (" + dl + ").",
                                "OVERDUE_TASK", t.getId(), t.getAssignedEmployeeId());
                    } else if (!dl.isBefore(today) && !dl.isAfter(today.plusDays(upcomingDays)) && sentMonitoringAlerts.add(t.getId() + ":UPCOMING:" + today)) {
                        notificationService.createNotification(t.getAssignedEmployeeId(),
                                "⏳ Upcoming Deadline: #" + t.getId() + " \"" + t.getTitle() + "\" is due on " + dl + ".",
                                "UPCOMING_DEADLINE", t.getId(), t.getAssignedEmployeeId());
                    }
                }
            }

            // Check Pending Priority Aging escalations
            if (enableAgingAlerts && ("Pending".equalsIgnoreCase(t.getStatus()) || "Unassigned".equalsIgnoreCase(t.getStatus()))) {
                String aging = t.computeAgingStatus(critMin, highHr, medHr, lowHr);
                if ("Critical Aging".equalsIgnoreCase(aging) && sentMonitoringAlerts.add(t.getId() + ":CRITICAL_AGING:" + today)) {
                    agingEscalated = true;
                    notificationService.createNotification(null,
                            "🔥 Priority Aging Escalation: Pending task #" + t.getId() + " \"" + t.getTitle() + "\" (" + t.getPriority() + ") has entered Critical Aging.",
                            "AGING_ALERT", t.getId(), null);
                }
            }
        }

        if (agingEscalated) {
            streamService.broadcastEvent("AGING_UPDATED", Map.of("timestamp", LocalDateTime.now().toString()));
        }
    }

    /**
     * Handles timeout expiration for a preempted task:
     * 1. Checks if original employee is available and has capacity to resume.
     * 2. If available & capacity exists, resumes task with original employee.
     * 3. If unavailable/busy, initiates automatic reassignment using the assignment engine.
     */
    @Transactional
    public void handlePreemptionTimeout(TaskItem task, LocalDateTime now) {
        Integer origId = task.getOriginalEmployeeId() != null ? task.getOriginalEmployeeId() : task.getAssignedEmployeeId();
        Employee origEmp = (origId != null) ? employeeRepository.findById(origId).orElse(null) : null;

        int remWork = task.getRemainingDurationHours() > 0 ? task.getRemainingDurationHours() : task.getDurationHours();
        boolean alreadyCountedInWorkload = (task.getAssignedEmployeeId() != null && task.getAssignedEmployeeId().equals(origId));

        if (origEmp != null && origEmp.isAvailable()) {
            boolean occupied = taskRepository.findByAssignedEmployeeId(origId).stream()
                    .anyMatch(t -> "In Progress".equalsIgnoreCase(t.getStatus()) && t.getId() != task.getId());
            int effectiveLoad = alreadyCountedInWorkload ? origEmp.getWorkloadHours() : (origEmp.getWorkloadHours() + remWork);
            boolean withinCapacity = effectiveLoad <= origEmp.getMaxWorkload();

            if (!occupied && withinCapacity) {
                // Resume task with original employee
                resumePreemptedTaskWithOriginal(task, origEmp, now);
                return;
            }
        }

        // Original employee is occupied, unavailable, or over capacity -> trigger automatic reassignment
        String triggerReason = "EMERGENCY".equalsIgnoreCase(task.getReassignmentReason()) ? "EMERGENCY" : "TIMEOUT";
        executeReassignment(task, triggerReason, false);
    }

    /**
     * Resumes a preempted task with its original employee once waiting timer completes check.
     */
    @Transactional
    public void resumePreemptedTaskWithOriginal(TaskItem task, Employee origEmp, LocalDateTime now) {
        task.setStatus("In Progress");
        task.setResumedAt(now);
        task.setLastActionAt(now);
        task.setReassignmentDeadline(null);
        task.setReassignmentStatus("RESUMED_ORIGINAL");
        task.setPreemptedByTaskId(null);
        task.setPreemptedByTaskTitle(null);
        task.setPreemptionMessage("Resumed with original employee " + origEmp.getName() + " upon timer check.");
        TaskItem savedResumed = taskRepository.save(task);

        Optional<PreemptionRecord> prOpt = preemptionRepository.findTopByPreemptedTaskIdOrderByPreemptedAtDesc(task.getId());
        if (prOpt.isPresent()) {
            PreemptionRecord pr = prOpt.get();
            pr.setStatus("RESUMED");
            pr.setReassignmentStatus("RESUMED_ORIGINAL");
            pr.setResumedAt(now);
            preemptionRepository.save(pr);
        }

        notificationService.createNotification(origEmp.getId(),
                "▶️ Resumed Task: \"" + savedResumed.getTitle() + "\" (" + savedResumed.getPriority() + ") resumed on your queue with saved progress (" + savedResumed.getProgressPercentage() + "% complete).",
                "TASK_RESUMED", savedResumed.getId(), origEmp.getId());

        notificationService.createNotification(null,
                "▶️ Task Resumed: \"" + savedResumed.getTitle() + "\" resumed on " + origEmp.getName() + " after preemption waiting timer check.",
                "INFO", savedResumed.getId(), origEmp.getId());

        streamService.broadcastEvent("TASK_RESUMED", savedResumed);
    }

    /**
     * Executes automatic or emergency reassignment for a task:
     * - Hard-constraint filtering: Skill match, Availability, Capacity, Deadline Feasibility.
     * - Weighted suitability scoring & greedy selection.
     * - Preserves progress checkpoint and remaining hours.
     * - Updates audit trail and broadcasts notifications.
     */
    @Transactional
    public Map<String, Object> executeReassignment(TaskItem task, String reason, boolean force) {
        Map<String, Object> result = new HashMap<>();
        LocalDateTime now = LocalDateTime.now();

        if ("Completed".equalsIgnoreCase(task.getStatus())) {
            result.put("success", false);
            result.put("message", "Task is already completed.");
            return result;
        }
        if ("REASSIGNING".equalsIgnoreCase(task.getReassignmentStatus())
                || ("REASSIGNED".equalsIgnoreCase(task.getReassignmentStatus()) && !"Paused".equalsIgnoreCase(task.getStatus()) && !"PREEMPTED".equalsIgnoreCase(task.getStatus()) && !force)) {
            result.put("success", false);
            result.put("message", "Task reassignment has already been processed.");
            return result;
        }

        String prevStatus = task.getStatus();
        int prevProgress = task.getProgressPercentage();
        task.setReassignmentStatus("REASSIGNING");

        Integer origId = task.getOriginalEmployeeId() != null ? task.getOriginalEmployeeId() : task.getAssignedEmployeeId();
        String origName = task.getOriginalEmployeeName() != null ? task.getOriginalEmployeeName() : task.getAssignedEmployeeName();

        int remWork = task.getRemainingDurationHours() > 0 ? task.getRemainingDurationHours() : task.getDurationHours();
        String reqSkill = task.getRequiredSkill() != null ? task.getRequiredSkill().trim() : "";

        List<Employee> allEmployees = employeeRepository.findAll();
        List<TaskItem> allTasks = taskRepository.findAll();

        LocalDate deadlineDate = parseLocalDate(task.getDeadline());
        LocalDate today = LocalDate.now();
        int availableWorkingHours = Integer.MAX_VALUE;
        if (deadlineDate != null && !deadlineDate.isBefore(today)) {
            long daysRemaining = Math.max(1, ChronoUnit.DAYS.between(today, deadlineDate));
            availableWorkingHours = (int) (daysRemaining * 8);
        }

        List<Employee> eligible = new ArrayList<>();
        if (deadlineDate == null || !deadlineDate.isBefore(today)) {
            for (Employee emp : allEmployees) {
                // Hard constraint: Exclude original/incapacitated employee
                if (origId != null && emp.getId() == origId) continue;
                // Hard constraint: Employee must be available
                if (!emp.isAvailable()) continue;
                // Hard constraint: Required skill match
                boolean hasSkill = emp.getSkills() != null && emp.getSkills().stream().anyMatch(s -> s.equalsIgnoreCase(reqSkill));
                if (!hasSkill) continue;
                // Hard constraint: Workload capacity
                if ((emp.getWorkloadHours() + remWork) > emp.getMaxWorkload()) continue;
                // Hard constraint: Deadline feasibility
                if (deadlineDate != null) {
                    if (remWork > availableWorkingHours || (emp.getWorkloadHours() + remWork) > availableWorkingHours) {
                        continue;
                    }
                }
                eligible.add(emp);
            }
        }

        if (eligible.isEmpty()) {
            task.setReassignmentStatus("NO_REPLACEMENT");
            task.setReassignmentReason(reason);
            taskRepository.save(task);

            Optional<PreemptionRecord> prOpt = preemptionRepository.findTopByPreemptedTaskIdOrderByPreemptedAtDesc(task.getId());
            if (prOpt.isPresent()) {
                PreemptionRecord pr = prOpt.get();
                pr.setReassignmentStatus("NO_REPLACEMENT");
                pr.setReassignmentReason(reason);
                preemptionRepository.save(pr);
            }

            String alertMsg = String.format("⚠️ Preemption Reassignment Alert: Task #%d (\"%s\", %s) could not find an eligible replacement employee (%s). Retained in queue.",
                    task.getId(), task.getTitle(), task.getPriority(), reason);
            notificationService.createNotification(null, alertMsg, "ALERT", task.getId(), null);

            streamService.broadcastEvent("PREEMPTION_REASSIGNMENT_FAILED", Map.of(
                    "taskId", task.getId(),
                    "title", task.getTitle(),
                    "priority", task.getPriority(),
                    "reason", reason
            ));

            result.put("success", false);
            result.put("message", "No eligible replacement employee found.");
            result.put("task", task);
            return result;
        }

        // Soft suitability scoring & greedy selection
        if (assignmentService != null) {
            List<Employee> scoredCandidates = new ArrayList<>();
            List<AssignmentService.CandidateScoringProfile> profiles = new ArrayList<>();
            for (Employee e : eligible) {
                profiles.add(assignmentService.computeScoringProfile(e, reqSkill, remWork, allTasks));
            }
            profiles.sort((p1, p2) -> {
                int sc = Double.compare(p2.getTotalSuitabilityScore(), p1.getTotalSuitabilityScore());
                if (sc != 0) return sc;
                int wc = Integer.compare(p1.getEmployee().getWorkloadHours(), p2.getEmployee().getWorkloadHours());
                if (wc != 0) return wc;
                return Integer.compare(p1.getEmployee().getId(), p2.getEmployee().getId());
            });
            for (AssignmentService.CandidateScoringProfile p : profiles) {
                scoredCandidates.add(p.getEmployee());
            }
            eligible = scoredCandidates;
        } else {
            eligible.sort((a, b) -> compareCandidates(a, b, allTasks));
        }

        Employee selected = eligible.get(0);

        // Adjust workloads
        if (origId != null) {
            employeeRepository.findById(origId).ifPresent(oldEmp -> {
                oldEmp.setWorkloadHours(Math.max(0, oldEmp.getWorkloadHours() - remWork));
                employeeRepository.save(oldEmp);
            });
        }
        int prevWorkload = selected.getWorkloadHours();
        selected.setWorkloadHours(prevWorkload + remWork);
        employeeRepository.save(selected);

        // Update task preserving progress checkpoint and duration
        task.setAssignedEmployeeId(selected.getId());
        task.setAssignedEmployeeName(selected.getName());
        task.setStatus("In Progress");
        task.setStartedAt(now);
        task.setReassignmentDeadline(null); // Cancel timer
        task.setReassignmentStatus("REASSIGNED");
        task.setReassignmentReason(reason);
        task.setReplacementEmployeeId(selected.getId());
        task.setReplacementEmployeeName(selected.getName());
        task.setPreemptedByTaskId(null);
        task.setPreemptedByTaskTitle(null);
        task.setPreemptionMessage("Reassigned from " + (origName != null ? origName : "Unknown") + " to " + selected.getName() + " (" + reason + ")");
        TaskItem savedTask = taskRepository.save(task);

        // Update preemption record
        Optional<PreemptionRecord> prOpt = preemptionRepository.findTopByPreemptedTaskIdOrderByPreemptedAtDesc(task.getId());
        if (prOpt.isPresent()) {
            PreemptionRecord pr = prOpt.get();
            pr.setStatus("REASSIGNED");
            pr.setReassignmentStatus("REASSIGNED");
            pr.setReplacementEmployeeId(selected.getId());
            pr.setReplacementEmployeeName(selected.getName());
            pr.setReassignmentReason(reason);
            pr.setReassignedAt(now);
            pr.setResumedAt(now);
            preemptionRepository.save(pr);
        }

        // Persist in Assignment History
        Assignment assignment = new Assignment();
        assignment.setTask(savedTask);
        assignment.setEmployee(selected);
        assignment.setTaskId(savedTask.getId());
        assignment.setTaskTitle(savedTask.getTitle());
        assignment.setEmployeeId(selected.getId());
        assignment.setEmployeeName(selected.getName());
        assignment.setAssignmentTime(now);
        assignment.setAlgorithm("Automatic Preemption Reassignment (" + reason + ")");
        assignment.setWorkloadBefore(prevWorkload);
        assignment.setWorkloadAfter(prevWorkload + remWork);
        assignment.setOutcome("REASSIGNED");
        assignment.setReassigned(true);
        assignment.setPreviousEmployeeId(origId);
        assignment.setPreviousEmployeeName(origName);
        assignment.setPreviousProgress(prevProgress);
        assignment.setStatusTransition((prevStatus != null ? prevStatus : "Paused") + " -> In Progress (Reassigned)");
        assignment.setReason(String.format("Automatic reassignment (%s): Transferred from %s to %s with saved checkpoint (%d%% progress, %dh remaining).",
                reason, (origName != null ? origName : "Unknown"), selected.getName(), savedTask.getProgressPercentage(), remWork));
        assignmentRepository.save(assignment);

        // Generate notifications
        notificationService.createNotification(selected.getId(),
                String.format("🚀 Task \"%s\" reassigned to you from %s (Resumed with %d%% progress, %dh remaining).",
                        savedTask.getTitle(), (origName != null ? origName : "staff"), savedTask.getProgressPercentage(), remWork),
                "TASK_ASSIGNED", savedTask.getId(), selected.getId());

        if (origId != null) {
            notificationService.createNotification(origId,
                    String.format("ℹ️ Preempted task \"%s\" has been reassigned to %s (%s).",
                            savedTask.getTitle(), selected.getName(), reason),
                    "INFO", savedTask.getId(), origId);
        }

        notificationService.createNotification(null,
                String.format("🔄 Automatic Reassignment (%s): Task #%d (\"%s\") transferred from %s to %s.",
                        reason, savedTask.getId(), savedTask.getTitle(), (origName != null ? origName : "Unknown"), selected.getName()),
                "INFO", savedTask.getId(), selected.getId());

        streamService.broadcastEvent("TASK_REASSIGNED", savedTask);

        result.put("success", true);
        result.put("task", savedTask);
        result.put("replacement", selected);
        result.put("message", "Task successfully reassigned to " + selected.getName());
        return result;
    }

    /**
     * Emergency Handler (Immediate): When an employee becomes unavailable due to a severe emergency,
     * immediately identifies their active and preempted tasks and triggers immediate reassignment.
     */
    @Transactional
    public void onEmployeeUnavailable(Employee emp, String reason) {
        onEmployeeUnavailable(emp, reason, null, 0);
    }

    /**
     * Emergency Handler (Policy-Aware):
     * - If graceWaitMinutes <= 0: immediately preserves progress and reassigns active/preempted tasks.
     * - If graceWaitMinutes > 0: pauses affected task(s), sets an emergency grace countdown timer,
     *   and lets the automatic scheduler reassign if the employee hasn't recovered before expiry.
     */
    @Transactional
    public void onEmployeeUnavailable(Employee emp, String reason, Integer specificTaskId, int graceWaitMinutes) {
        if (emp == null) return;
        LocalDateTime now = LocalDateTime.now();

        List<TaskItem> empTasks = taskRepository.findByAssignedEmployeeId(emp.getId());

        for (TaskItem task : empTasks) {
            boolean isActiveOrPaused = "In Progress".equalsIgnoreCase(task.getStatus())
                    || "Paused".equalsIgnoreCase(task.getStatus())
                    || "Assigned".equalsIgnoreCase(task.getStatus());
            if (!isActiveOrPaused) continue;

            // Preserve checkpoint if task was In Progress
            if ("In Progress".equalsIgnoreCase(task.getStatus())) {
                int initialDuration = task.getDurationHours();
                int remaining = task.getRemainingDurationHours() > 0 ? task.getRemainingDurationHours() : initialDuration;
                if (task.getStartedAt() != null) {
                    long minutesElapsed = Math.max(1, Duration.between(task.getStartedAt(), now).toMinutes());
                    double hoursElapsed = minutesElapsed / 60.0;
                    if (hoursElapsed > initialDuration * 0.9) {
                        hoursElapsed = initialDuration * 0.5;
                    }
                    int calculatedRemaining = (int) Math.max(1, Math.round(initialDuration - hoursElapsed));
                    remaining = Math.min(remaining, calculatedRemaining);
                }
                int progress = (int) Math.min(90, Math.round(((double) (initialDuration - remaining) / initialDuration) * 100));
                task.setRemainingDurationHours(remaining);
                task.setProgressPercentage(progress);
            }

            if (task.getOriginalEmployeeId() == null) {
                task.setOriginalEmployeeId(emp.getId());
                task.setOriginalEmployeeName(emp.getName());
            }
            task.setReassignmentReason("EMERGENCY");

            boolean applyGraceWait = (graceWaitMinutes > 0)
                    && (specificTaskId == null || specificTaskId == task.getId());

            if (applyGraceWait) {
                // Place task on Emergency Waiting Timer so employee has a grace window before reassignment
                task.setStatus("Paused");
                if (task.getPausedAt() == null) task.setPausedAt(now);
                if (task.getPreemptedAt() == null) task.setPreemptedAt(now);
                task.setReassignmentDeadline(now.plusMinutes(graceWaitMinutes));
                task.setReassignmentStatus("WAITING");
                task.setPreemptionMessage(String.format("%s — Waiting %dm grace period before automatic reassignment.",
                        (reason != null ? reason : "Emergency reported"), graceWaitMinutes));
                TaskItem savedTask = taskRepository.save(task);

                PreemptionRecord pr = new PreemptionRecord(
                        savedTask.getId(), savedTask.getTitle(), savedTask.getPriority(),
                        savedTask.getId(), savedTask.getTitle(), savedTask.getPriority(),
                        emp.getId(), emp.getName(),
                        savedTask.getRemainingDurationHours(),
                        savedTask.getProgressPercentage(),
                        savedTask.getPreemptionMessage()
                );
                pr.setReassignmentDeadline(savedTask.getReassignmentDeadline());
                pr.setReassignmentReason("EMERGENCY");
                pr.setReassignmentStatus("WAITING");
                preemptionRepository.save(pr);

                notificationService.createNotification(null,
                        String.format("⏱️ Emergency Grace Wait (%dm): Task #%d (\"%s\") paused for %s. Will auto-reassign at %s if unresolved.",
                                graceWaitMinutes, savedTask.getId(), savedTask.getTitle(), emp.getName(),
                                savedTask.getReassignmentDeadline().toLocalTime().withNano(0)),
                        "ALERT", savedTask.getId(), emp.getId());

                streamService.broadcastEvent("TASK_PAUSED", savedTask);
            } else {
                // Immediate emergency reassignment without waiting for timer
                task.setStatus("Paused");
                if (task.getPausedAt() == null) task.setPausedAt(now);
                if (task.getPreemptedAt() == null) task.setPreemptedAt(now);
                task.setReassignmentStatus("WAITING");
                task.setPreemptionMessage((reason != null ? reason : "Employee unavailable due to emergency") + ". Immediate reassignment triggered.");
                taskRepository.save(task);

                executeReassignment(task, "EMERGENCY", true);
            }
        }
    }

    /**
     * Returns full preemption status for manager and employee dashboards.
     */
    public Map<String, Object> getSchedulingStatus() {
        List<TaskItem> allTasks = taskRepository.findAll();
        List<Employee> allEmployees = employeeRepository.findAll();

        List<TaskItem> executing = allTasks.stream()
                .filter(t -> "In Progress".equalsIgnoreCase(t.getStatus()))
                .collect(Collectors.toList());

        List<TaskItem> paused = allTasks.stream()
                .filter(t -> "Paused".equalsIgnoreCase(t.getStatus()))
                .sorted(Comparator
                        .comparingInt((TaskItem t) -> priorityRank(t.getPriority()))
                        .thenComparing(t -> t.getReassignmentDeadline() != null ? t.getReassignmentDeadline() : LocalDateTime.MAX)
                        .thenComparingInt(TaskItem::getId))
                .collect(Collectors.toList());

        List<TaskItem> assignedQueue = allTasks.stream()
                .filter(t -> "Assigned".equalsIgnoreCase(t.getStatus()))
                .collect(Collectors.toList());

        List<PreemptionRecord> history = preemptionRepository.findAllByOrderByPreemptedAtDesc();

        Map<String, Long> priorityDistribution = allTasks.stream()
                .filter(t -> !"Completed".equalsIgnoreCase(t.getStatus()))
                .collect(Collectors.groupingBy(
                        t -> t.getPriority() != null ? t.getPriority() : "Medium",
                        Collectors.counting()
                ));

        long activePreemptedCount = paused.stream()
                .filter(t -> "WAITING".equalsIgnoreCase(t.getReassignmentStatus()))
                .count();

        Map<String, Object> response = new HashMap<>();
        response.put("executingTasks", executing);
        response.put("pausedTasks", paused);
        response.put("preemptedQueue", paused);
        response.put("activePreemptedCount", activePreemptedCount);
        response.put("preemptionTimeoutMinutes", getPreemptionTimeoutMinutes());
        response.put("assignedQueue", assignedQueue);
        response.put("preemptionHistory", history);
        response.put("totalPreemptions", history.size());
        response.put("priorityDistribution", priorityDistribution);
        response.put("activeEmployeesCount", (long) allEmployees.size());
        return response;
    }

    private int compareCandidates(Employee a, Employee b, List<TaskItem> allTasks) {
        int cmp = Integer.compare(a.getWorkloadHours(), b.getWorkloadHours());
        if (cmp != 0) return cmp;

        int aCommitments = (int) allTasks.stream().filter(t -> t.getAssignedEmployeeId() != null && t.getAssignedEmployeeId() == a.getId() && isActive(t.getStatus())).count();
        int bCommitments = (int) allTasks.stream().filter(t -> t.getAssignedEmployeeId() != null && t.getAssignedEmployeeId() == b.getId() && isActive(t.getStatus())).count();
        cmp = Integer.compare(aCommitments, bCommitments);
        if (cmp != 0) return cmp;

        cmp = Integer.compare(b.getPriority(), a.getPriority());
        if (cmp != 0) return cmp;

        cmp = Double.compare(b.getPerformance(), a.getPerformance());
        if (cmp != 0) return cmp;

        return Integer.compare(a.getId(), b.getId());
    }

    private boolean isActive(String status) {
        if (status == null) return false;
        return "In Progress".equalsIgnoreCase(status)
                || "Assigned".equalsIgnoreCase(status)
                || "Paused".equalsIgnoreCase(status)
                || "Emergency".equalsIgnoreCase(status);
    }

    private LocalDate parseLocalDate(String str) {
        if (str == null || str.isBlank()) return null;
        try {
            return LocalDate.parse(str.trim());
        } catch (Exception e) {
            return null;
        }
    }
}
