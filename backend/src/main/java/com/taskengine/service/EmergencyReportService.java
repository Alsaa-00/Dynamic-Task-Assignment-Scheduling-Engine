package com.taskengine.service;

import com.taskengine.model.EmergencyReport;
import com.taskengine.model.Employee;
import com.taskengine.model.TaskItem;
import com.taskengine.repository.EmergencyReportRepository;
import com.taskengine.repository.EmployeeRepository;
import com.taskengine.repository.TaskItemRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class EmergencyReportService {

    private final EmergencyReportRepository repository;
    private final NotificationService notificationService;
    private final EmployeeRepository employeeRepository;
    private final TaskItemRepository taskItemRepository;
    private final StreamService streamService;
    private final PreemptiveSchedulingService schedulingService;

    public EmergencyReportService(EmergencyReportRepository repository,
                                  NotificationService notificationService,
                                  EmployeeRepository employeeRepository,
                                  TaskItemRepository taskItemRepository,
                                  StreamService streamService) {
        this(repository, notificationService, employeeRepository, taskItemRepository, streamService, null);
    }

    @Autowired
    public EmergencyReportService(EmergencyReportRepository repository,
                                  NotificationService notificationService,
                                  EmployeeRepository employeeRepository,
                                  TaskItemRepository taskItemRepository,
                                  StreamService streamService,
                                  @Autowired(required = false) @Lazy PreemptiveSchedulingService schedulingService) {
        this.repository = repository;
        this.notificationService = notificationService;
        this.employeeRepository = employeeRepository;
        this.taskItemRepository = taskItemRepository;
        this.streamService = streamService;
        this.schedulingService = schedulingService;
    }

    @Transactional
    public EmergencyReport submitReport(EmergencyReport report) {
        Employee affectedEmp = null;
        if (report.getEmployeeId() > 0) {
            affectedEmp = employeeRepository.findById(report.getEmployeeId()).orElse(null);
            if (affectedEmp != null && (report.getEmployeeName() == null || report.getEmployeeName().isBlank())) {
                report.setEmployeeName(affectedEmp.getName());
            }
        }
        if (report.getTaskId() != null && report.getTaskId() > 0) {
            taskItemRepository.findById(report.getTaskId()).ifPresent(t -> {
                if (report.getTaskTitle() == null || report.getTaskTitle().isBlank()) {
                    report.setTaskTitle(t.getTitle());
                }
            });
        }
        report.setStatus("OPEN");
        report.setCreatedAt(LocalDateTime.now());
        EmergencyReport saved = repository.save(report);

        // Determine policy dynamically from the person's emergency type and expected unavailability
        int graceWaitMinutes = determineGraceWaitMinutes(saved);
        saved.setGraceWaitMinutes(graceWaitMinutes);
        saved.setReassignmentPolicy(graceWaitMinutes > 0 ? "GRACE_WAIT" : "IMMEDIATE");
        saved = repository.save(saved);

        // Automatically mark employee unavailable and apply emergency reassignment policy
        if (affectedEmp != null) {
            affectedEmp.setAvailable(false);
            employeeRepository.save(affectedEmp);

            if (schedulingService != null) {
                String emergencyReason = String.format("Emergency reported (%s): %s", saved.getType(), saved.getDescription());
                schedulingService.onEmployeeUnavailable(affectedEmp, emergencyReason, saved.getTaskId(), graceWaitMinutes);
            }
        }

        // Notify managers that a new emergency was submitted
        String empName = saved.getEmployeeName() != null ? saved.getEmployeeName() : ("Employee #" + saved.getEmployeeId());
        String policyDesc = graceWaitMinutes > 0
                ? String.format("Waiting %dm grace timer before auto-reassignment (%s)", graceWaitMinutes, saved.getType())
                : String.format("Immediate emergency reassignment triggered (%s)", saved.getType());
        String msg = String.format("🚨 Emergency (%s) reported by %s: %s [%s]", saved.getType(), empName, saved.getDescription(), policyDesc);
        notificationService.createNotification(null, msg, "EMERGENCY", saved.getTaskId(), saved.getEmployeeId());

        streamService.broadcastEvent("EMERGENCY_REPORTED", saved);
        return saved;
    }

    /**
     * Determines how long (in minutes) to wait before reassigning tasks depending on the person's emergency type
     * and expected unavailability duration.
     * Returns 0 for immediate reassignment, or > 0 for a grace waiting timer before automatic reassignment.
     */
    public int determineGraceWaitMinutes(EmergencyReport report) {
        String type = report.getType() != null ? report.getType().trim().toLowerCase() : "";
        int configuredTimeout = (schedulingService != null) ? schedulingService.getPreemptionTimeoutMinutes() : 30;

        // Severe / explicit inability to continue -> immediate reassignment (0m wait)
        if (type.contains("medical") || type.contains("unable to continue")) {
            return 0;
        }

        // Check expected unavailability duration if specified by employee
        Integer parsedMinutes = parseUnavailabilityMinutes(report.getExpectedUnavailability());
        if (parsedMinutes != null) {
            // If unavailable for 3+ hours (or days/weeks), don't waste time waiting -> immediate reassignment
            if (parsedMinutes >= 180) {
                return 0;
            }
            if (parsedMinutes > 0) {
                // Short recovery window explicitly stated -> wait up to configured timeout (or stated minutes)
                if (type.contains("technical")) {
                    return Math.max(5, Math.min(parsedMinutes, Math.min(15, configuredTimeout)));
                }
                return Math.max(5, Math.min(parsedMinutes, configuredTimeout));
            }
        }

        // Default waiting period depends on emergency category
        if (type.contains("technical")) {
            return Math.max(5, Math.min(15, configuredTimeout)); // 15m default grace window for VPN/system/power recovery
        }
        if (type.contains("personal") || type.contains("workload") || type.contains("other")) {
            return configuredTimeout; // Configured timeout (default 30m) waiting timer
        }
        return configuredTimeout;
    }

    private Integer parseUnavailabilityMinutes(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String text = raw.trim().toLowerCase();
        if (text.contains("day") || text.contains("week")) {
            return 1440; // Extended unavailability -> triggers immediate reassignment
        }
        Matcher m = Pattern.compile("(\\d+)").matcher(text);
        if (m.find()) {
            try {
                int val = Integer.parseInt(m.group(1));
                if (text.contains("hour") || text.contains("hr") || text.endsWith("h")) {
                    return val * 60;
                }
                if (text.contains("min") || text.endsWith("m")) {
                    return val;
                }
                return val * 60; // Bare number assumed hours
            } catch (NumberFormatException ignored) {}
        }
        return null;
    }

    public List<EmergencyReport> getAll() {
        return repository.findAllByOrderByCreatedAtDesc();
    }

    public List<EmergencyReport> getByStatus(String status) {
        return repository.findByStatusOrderByCreatedAtDesc(status);
    }

    public List<EmergencyReport> getByEmployeeId(int employeeId) {
        return repository.findByEmployeeIdOrderByCreatedAtDesc(employeeId);
    }

    @Transactional
    public EmergencyReport acknowledge(int id) {
        EmergencyReport er = repository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Emergency report not found: " + id));
        er.setStatus("ACKNOWLEDGED");
        er.setAcknowledgedAt(LocalDateTime.now());
        EmergencyReport saved = repository.save(er);

        notificationService.createNotification(er.getEmployeeId(),
                "Your emergency report regarding '" + (er.getTaskTitle() != null ? er.getTaskTitle() : er.getType()) + "' has been acknowledged by the manager.",
                "INFO", er.getTaskId(), er.getEmployeeId());

        streamService.broadcastEvent("EMERGENCY_UPDATED", saved);
        return saved;
    }

    @Transactional
    public EmergencyReport resolve(int id, String managerResponse) {
        EmergencyReport er = repository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Emergency report not found: " + id));
        er.setStatus("RESOLVED");
        er.setResolvedAt(LocalDateTime.now());
        if (managerResponse != null && !managerResponse.isBlank()) {
            er.setManagerResponse(managerResponse);
        }
        EmergencyReport saved = repository.save(er);

        // Restore employee availability if no other OPEN/ACKNOWLEDGED emergencies remain, and resume waiting tasks
        if (er.getEmployeeId() > 0) {
            boolean hasOtherActiveEmergency = repository.findByEmployeeIdOrderByCreatedAtDesc(er.getEmployeeId()).stream()
                    .anyMatch(other -> other.getId() != saved.getId()
                            && ("OPEN".equalsIgnoreCase(other.getStatus()) || "ACKNOWLEDGED".equalsIgnoreCase(other.getStatus())));
            if (!hasOtherActiveEmergency) {
                employeeRepository.findById(er.getEmployeeId()).ifPresent(emp -> {
                    if (!emp.isAvailable()) {
                        emp.setAvailable(true);
                        Employee savedEmp = employeeRepository.save(emp);
                        if (schedulingService != null) {
                            schedulingService.onEmployeeAvailable(savedEmp);
                        }
                    }
                });
            }
        }

        notificationService.createNotification(er.getEmployeeId(),
                "Your emergency report has been resolved by the manager. " + (er.getManagerResponse() != null ? "Response: " + er.getManagerResponse() : ""),
                "INFO", er.getTaskId(), er.getEmployeeId());

        streamService.broadcastEvent("EMERGENCY_UPDATED", saved);
        return saved;
    }
}
