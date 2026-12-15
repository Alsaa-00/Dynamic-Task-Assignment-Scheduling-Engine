package com.taskengine.service;

import com.taskengine.model.*;
import com.taskengine.repository.*;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class PdfReportService {

    private final TaskItemRepository taskRepository;
    private final EmployeeRepository employeeRepository;
    private final AssignmentRepository assignmentRepository;
    private final EmergencyReportRepository emergencyRepository;
    private final PreemptionRecordRepository preemptionRepository;

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm");
    private static final DateTimeFormatter SHORT_DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    public PdfReportService(TaskItemRepository taskRepository,
                            EmployeeRepository employeeRepository,
                            AssignmentRepository assignmentRepository,
                            EmergencyReportRepository emergencyRepository,
                            PreemptionRecordRepository preemptionRepository) {
        this.taskRepository = taskRepository;
        this.employeeRepository = employeeRepository;
        this.assignmentRepository = assignmentRepository;
        this.emergencyRepository = emergencyRepository;
        this.preemptionRepository = preemptionRepository;
    }

    public byte[] generatePdfReport(String type, String status, String priority, Integer employeeId, String startDate, String endDate) {
        String reportType = (type != null && !type.isBlank()) ? type.toUpperCase() : "SUMMARY";
        PdfDocument doc = new PdfDocument();

        switch (reportType) {
            case "WORKFORCE":
            case "WORKLOAD":
                buildWorkforceReport(doc, employeeId);
                break;
            case "HISTORY":
                buildHistoryReport(doc, status, priority, employeeId, startDate, endDate, false);
                break;
            case "REASSIGNMENT":
                buildHistoryReport(doc, status, priority, employeeId, startDate, endDate, true);
                break;
            case "PREEMPTION":
                buildPreemptionOnlyReport(doc, priority, employeeId, startDate, endDate);
                break;
            case "INCIDENTS":
                buildIncidentsReport(doc, employeeId);
                break;
            case "COMPLETION":
                buildSummaryReport(doc, "Completed", priority, employeeId, startDate, endDate, "TASK COMPLETION REPORT");
                break;
            case "PENDING":
                buildSummaryReport(doc, "Pending", priority, employeeId, startDate, endDate, "PENDING TASK & PRIORITY AGING REPORT");
                break;
            case "OVERDUE":
                buildSummaryReport(doc, "OVERDUE_RISK", priority, employeeId, startDate, endDate, "OVERDUE & AT-RISK TASKS REPORT");
                break;
            case "PRIORITY":
                buildSummaryReport(doc, status, priority, employeeId, startDate, endDate, "PRIORITY-WISE TASK DISTRIBUTION REPORT");
                break;
            case "SUMMARY":
            default:
                buildSummaryReport(doc, status, priority, employeeId, startDate, endDate, "EXECUTIVE TASK ALLOCATION & STATUS REPORT");
                break;
        }

        return doc.build();
    }

    public Map<String, Object> getReportData(String type, String status, String priority, Integer employeeId, String startDate, String endDate) {
        String reportType = (type != null && !type.isBlank()) ? type.toUpperCase() : "HISTORY";
        Map<String, Object> data = new HashMap<>();
        data.put("reportType", reportType);
        data.put("generatedAt", LocalDateTime.now().format(DATE_FMT));

        List<TaskItem> allTasks = taskRepository.findAll();
        List<Employee> allEmployees = employeeRepository.findAll();
        List<Assignment> allHistory = assignmentRepository.findAllByOrderByAssignmentTimeDesc();
        List<EmergencyReport> allEmergencies = emergencyRepository.findAllByOrderByCreatedAtDesc();
        List<PreemptionRecord> allPreemptions = preemptionRepository.findAllByOrderByPreemptedAtDesc();

        Map<Integer, TaskItem> taskMap = new HashMap<>();
        for (TaskItem t : allTasks) taskMap.put(t.getId(), t);

        Map<String, Object> metrics = new HashMap<>();
        List<Map<String, Object>> records = new ArrayList<>();
        String reportTitle = "Operations Report";

        LocalDate startLd = (startDate != null && !startDate.isBlank()) ? parseDate(startDate) : null;
        LocalDate endLd = (endDate != null && !endDate.isBlank()) ? parseDate(endDate) : null;

        int totalLoad = allEmployees.stream().mapToInt(Employee::getWorkloadHours).sum();
        int totalCap = allEmployees.stream().mapToInt(Employee::getMaxWorkload).sum();
        int overallUtil = totalCap > 0 ? Math.round(((float) totalLoad / totalCap) * 100) : 0;

        switch (reportType) {
            case "WORKFORCE":
            case "WORKLOAD":
                reportTitle = "WORKLOAD".equals(reportType)
                        ? "Workforce Workload & Capacity Utilization Report"
                        : "Employee-Wise Task Allocation & Capacity Report";
                List<Employee> filteredEmps = allEmployees.stream()
                        .filter(e -> employeeId == null || employeeId <= 0 || e.getId() == employeeId)
                        .filter(e -> status == null || "all".equalsIgnoreCase(status) || (status.equalsIgnoreCase("Available") ? e.isAvailable() : !e.isAvailable()))
                        .collect(Collectors.toList());

                long availCount = filteredEmps.stream().filter(Employee::isAvailable).count();
                int fLoad = filteredEmps.stream().mapToInt(Employee::getWorkloadHours).sum();
                int fCap = filteredEmps.stream().mapToInt(Employee::getMaxWorkload).sum();
                int fUtil = fCap > 0 ? Math.round(((float) fLoad / fCap) * 100) : 0;

                metrics.put("totalEmployees", filteredEmps.size());
                metrics.put("totalAssignments", allHistory.size());
                metrics.put("successRate", filteredEmps.isEmpty() ? null : Math.round(((float) availCount / filteredEmps.size()) * 100));
                metrics.put("reassignments", fLoad);
                metrics.put("workforceUtilization", fUtil);

                for (Employee e : filteredEmps) {
                    Map<String, Object> r = new HashMap<>();
                    r.put("id", e.getId());
                    r.put("name", e.getName());
                    r.put("role", e.getRole() != null ? e.getRole() : "Developer");
                    r.put("status", e.isAvailable() ? "Available" : "Unavailable");
                    r.put("workloadHours", e.getWorkloadHours());
                    r.put("maxWorkload", e.getMaxWorkload());
                    int u = e.getMaxWorkload() > 0 ? Math.min(100, Math.round(((float) e.getWorkloadHours() / e.getMaxWorkload()) * 100)) : 0;
                    r.put("utilization", u);
                    r.put("skills", String.join(", ", e.getSkills()));
                    records.add(r);
                }
                break;

            case "INCIDENTS":
                reportTitle = "Emergency Incidents & Reassignments Timeline";
                List<EmergencyReport> filteredEm = allEmergencies.stream()
                        .filter(er -> employeeId == null || employeeId <= 0 || er.getEmployeeId() == employeeId)
                        .filter(er -> status == null || "all".equalsIgnoreCase(status) || er.getStatus().equalsIgnoreCase(status))
                        .collect(Collectors.toList());

                long resolved = filteredEm.stream().filter(e -> "RESOLVED".equalsIgnoreCase(e.getStatus())).count();
                metrics.put("totalTasks", filteredEm.size());
                metrics.put("totalAssignments", allHistory.size());
                metrics.put("incidentCount", filteredEm.size());
                metrics.put("successRate", filteredEm.isEmpty() ? null : Math.round(((float) resolved / filteredEm.size()) * 100));
                metrics.put("reassignments", allPreemptions.size());
                metrics.put("workforceUtilization", overallUtil);

                for (EmergencyReport er : filteredEm) {
                    Map<String, Object> r = new HashMap<>();
                    r.put("id", er.getId());
                    r.put("timestamp", er.getCreatedAt() != null ? er.getCreatedAt().toString() : LocalDateTime.now().toString());
                    r.put("employee", er.getEmployeeName() != null ? er.getEmployeeName() : "Employee #" + er.getEmployeeId());
                    r.put("type", er.getType() != null ? er.getType() : "Emergency");
                    r.put("affectedTask", er.getTaskTitle() != null ? er.getTaskTitle() : "-");
                    r.put("expectedDuration", er.getExpectedUnavailability() != null ? er.getExpectedUnavailability() : "24h");
                    r.put("status", er.getStatus());
                    records.add(r);
                }
                break;

            case "COMPLETION":
            case "PENDING":
            case "OVERDUE":
            case "PRIORITY":
            case "SUMMARY": {
                final String effStatus;
                if ("COMPLETION".equals(reportType)) {
                    reportTitle = "Task Completion Deliverable Report";
                    effStatus = "Completed";
                } else if ("PENDING".equals(reportType)) {
                    reportTitle = "Pending Task Queue & Priority Aging Report";
                    effStatus = "Pending";
                } else if ("OVERDUE".equals(reportType)) {
                    reportTitle = "Overdue Tasks Escalation Report";
                    effStatus = "OVERDUE_RISK";
                } else if ("PRIORITY".equals(reportType)) {
                    reportTitle = "Priority-Wise Task Distribution Report";
                    effStatus = status;
                } else {
                    reportTitle = "Executive Summary & Backlog Status Report";
                    effStatus = status;
                }

                List<TaskItem> filteredTasks = filterTasks(allTasks, effStatus, priority, employeeId, startLd, endLd);
                if ("PRIORITY".equals(reportType)) {
                    filteredTasks.sort(Comparator.comparingInt((TaskItem t) -> {
                        String p = t.getPriority() != null ? t.getPriority().toUpperCase() : "MEDIUM";
                        if ("CRITICAL".equals(p)) return 0;
                        if ("HIGH".equals(p)) return 1;
                        if ("MEDIUM".equals(p)) return 2;
                        return 3;
                    }).thenComparingInt(TaskItem::getId));
                }

                long assignedOrDone = filteredTasks.stream().filter(t -> !"Pending".equalsIgnoreCase(t.getStatus()) && !"Unassigned".equalsIgnoreCase(t.getStatus())).count();
                metrics.put("totalTasks", filteredTasks.size());
                metrics.put("totalAssignments", filteredTasks.size());
                metrics.put("successRate", filteredTasks.isEmpty() ? null : Math.round(((float) assignedOrDone / filteredTasks.size()) * 100));
                metrics.put("reassignments", allEmergencies.size());
                metrics.put("workforceUtilization", overallUtil);

                for (TaskItem t : filteredTasks) {
                    Map<String, Object> r = new HashMap<>();
                    r.put("id", t.getId());
                    r.put("timestamp", t.getCreatedAt() != null ? t.getCreatedAt().toString() : LocalDateTime.now().toString());
                    r.put("taskTitle", t.getTitle());
                    r.put("employee", t.getAssignedEmployeeName() != null ? t.getAssignedEmployeeName() : "Unassigned");
                    r.put("workloadDelta", t.getDurationHours() + "h (" + t.getPriority() + ")");
                    r.put("algorithm", t.getRequiredSkill());
                    r.put("outcome", t.getStatus());
                    r.put("reason", "Deadline: " + (t.getDeadline() != null ? t.getDeadline() : "None")
                            + " | Risk: " + t.getDeadlineRisk()
                            + ("Pending".equalsIgnoreCase(t.getStatus()) ? " | Aging: " + t.getAgingStatus() : ""));
                    records.add(r);
                }
                break;
            }

            case "PREEMPTION": {
                reportTitle = "Preemption & Automatic Resumption History";
                List<PreemptionRecord> filteredPreemptions = allPreemptions.stream()
                        .filter(pr -> employeeId == null || employeeId <= 0 || pr.getEmployeeId() == employeeId || (pr.getReplacementEmployeeId() != null && pr.getReplacementEmployeeId().equals(employeeId)))
                        .filter(pr -> priority == null || "all".equalsIgnoreCase(priority) || priority.equalsIgnoreCase(pr.getPreemptedTaskPriority()))
                        .filter(pr -> {
                            if (startLd != null && pr.getPreemptedAt() != null && pr.getPreemptedAt().toLocalDate().isBefore(startLd)) return false;
                            if (endLd != null && pr.getPreemptedAt() != null && pr.getPreemptedAt().toLocalDate().isAfter(endLd)) return false;
                            return true;
                        })
                        .collect(Collectors.toList());

                long resumedCount = filteredPreemptions.stream().filter(p -> "RESUMED".equalsIgnoreCase(p.getStatus()) || "RESUMED_ORIGINAL".equalsIgnoreCase(p.getReassignmentStatus())).count();
                long reassignedPrCount = filteredPreemptions.stream().filter(p -> "REASSIGNED".equalsIgnoreCase(p.getReassignmentStatus())).count();
                metrics.put("totalTasks", filteredPreemptions.size());
                metrics.put("totalAssignments", filteredPreemptions.size());
                metrics.put("successRate", filteredPreemptions.isEmpty() ? null : Math.round(((float) (resumedCount + reassignedPrCount) / filteredPreemptions.size()) * 100));
                metrics.put("reassignments", reassignedPrCount);
                metrics.put("workforceUtilization", overallUtil);

                for (PreemptionRecord pr : filteredPreemptions) {
                    Map<String, Object> r = new HashMap<>();
                    r.put("id", pr.getId());
                    r.put("timestamp", pr.getPreemptedAt() != null ? pr.getPreemptedAt().toString() : LocalDateTime.now().toString());
                    r.put("taskTitle", "#" + pr.getPreemptedTaskId() + " " + pr.getPreemptedTaskTitle());
                    r.put("employee", pr.getEmployeeName() + (pr.getReplacementEmployeeName() != null ? " -> " + pr.getReplacementEmployeeName() : ""));
                    r.put("workloadDelta", pr.getSavedProgressPercentage() + "% saved / " + pr.getSavedRemainingHours() + "h rem");
                    r.put("algorithm", pr.getReassignmentReason() != null ? pr.getReassignmentReason() : "TIMEOUT");
                    r.put("outcome", pr.getReassignmentStatus() != null ? pr.getReassignmentStatus() : pr.getStatus());
                    r.put("reason", pr.getMessage() != null ? pr.getMessage() : "Preempted by " + pr.getPreemptingTaskTitle());
                    records.add(r);
                }
                break;
            }

            case "REASSIGNMENT":
            case "HISTORY":
            default: {
                final boolean onlyReassignments = "REASSIGNMENT".equals(reportType);
                reportTitle = onlyReassignments
                        ? "Automatic & Manual Reassignment Audit History"
                        : "Assignment Engine Audit & Dispatch Log";
                List<Assignment> filteredHistory = allHistory.stream()
                        .filter(a -> !onlyReassignments || a.isReassigned() || "REASSIGNED".equalsIgnoreCase(a.getOutcome()) || "PREEMPTED".equalsIgnoreCase(a.getOutcome()))
                        .filter(a -> {
                            if (employeeId != null && employeeId > 0 && (a.getEmployeeId() == null || !a.getEmployeeId().equals(employeeId))) {
                                return false;
                            }
                            if (status != null && !"all".equalsIgnoreCase(status)) {
                                if ("Assigned".equalsIgnoreCase(status) || "SUCCESS".equalsIgnoreCase(status)) {
                                    if (!"SUCCESS".equalsIgnoreCase(a.getOutcome()) && !"Assigned".equalsIgnoreCase(a.getOutcome())) return false;
                                } else if ("Unassigned".equalsIgnoreCase(status) || "FAILED".equalsIgnoreCase(status)) {
                                    if (!"FAILED".equalsIgnoreCase(a.getOutcome())) return false;
                                } else if ("Paused".equalsIgnoreCase(status) || "PREEMPTED".equalsIgnoreCase(status)) {
                                    if (!"PREEMPTED".equalsIgnoreCase(a.getOutcome()) && !a.isReassigned()) return false;
                                } else if ("Completed".equalsIgnoreCase(status)) {
                                    TaskItem t = taskMap.get(a.getTaskId());
                                    if (t == null || !"Completed".equalsIgnoreCase(t.getStatus())) return false;
                                } else {
                                    if (!status.equalsIgnoreCase(a.getOutcome())) return false;
                                }
                            }
                            if (priority != null && !"all".equalsIgnoreCase(priority)) {
                                TaskItem t = a.getTask() != null ? a.getTask() : taskMap.get(a.getTaskId());
                                if (t != null && !priority.equalsIgnoreCase(t.getPriority())) return false;
                            }
                            if (startLd != null && a.getAssignmentTime() != null && a.getAssignmentTime().toLocalDate().isBefore(startLd)) return false;
                            if (endLd != null && a.getAssignmentTime() != null && a.getAssignmentTime().toLocalDate().isAfter(endLd)) return false;
                            return true;
                        })
                        .collect(Collectors.toList());

                long succCount = filteredHistory.stream().filter(a -> "SUCCESS".equalsIgnoreCase(a.getOutcome()) || "Assigned".equalsIgnoreCase(a.getOutcome()) || "REASSIGNED".equalsIgnoreCase(a.getOutcome())).count();
                long reassignCount = filteredHistory.stream().filter(a -> a.isReassigned() || "PREEMPTED".equalsIgnoreCase(a.getOutcome()) || "REASSIGNED".equalsIgnoreCase(a.getOutcome())).count();

                metrics.put("totalAssignments", filteredHistory.size());
                metrics.put("totalTasks", filteredHistory.size());
                metrics.put("successRate", filteredHistory.isEmpty() ? null : Math.round(((float) succCount / filteredHistory.size()) * 100));
                metrics.put("reassignments", reassignCount);
                metrics.put("workforceUtilization", overallUtil);

                for (Assignment a : filteredHistory) {
                    Map<String, Object> r = new HashMap<>();
                    r.put("id", a.getId());
                    r.put("timestamp", a.getAssignmentTime() != null ? a.getAssignmentTime().toString() : LocalDateTime.now().toString());
                    r.put("taskTitle", a.getTaskTitle() != null ? a.getTaskTitle() : "Task #" + a.getTaskId());
                    String empDisp = a.getPreviousEmployeeName() != null && a.isReassigned()
                            ? (a.getPreviousEmployeeName() + " -> " + (a.getEmployeeName() != null ? a.getEmployeeName() : "Unassigned"))
                            : (a.getEmployeeName() != null ? a.getEmployeeName() : "Unassigned");
                    r.put("employee", empDisp);
                    String wl = (a.getWorkloadBefore() != null ? a.getWorkloadBefore() : 0) + "h -> " + (a.getWorkloadAfter() != null ? a.getWorkloadAfter() : 0) + "h";
                    r.put("workloadDelta", wl);
                    r.put("algorithm", a.getAlgorithm() != null ? a.getAlgorithm() : "Weighted Heuristic");
                    r.put("outcome", a.getOutcome());
                    r.put("reason", a.getReason() != null ? a.getReason() : "-");
                    records.add(r);
                }
                break;
            }
        }

        data.put("reportTitle", reportTitle);
        data.put("totalRecords", records.size());
        data.put("metrics", metrics);
        data.put("records", records);

        return data;
    }

    private LocalDate parseDate(String dateStr) {
        try {
            return LocalDate.parse(dateStr.trim());
        } catch (Exception e) {
            return null;
        }
    }

    private List<TaskItem> filterTasks(List<TaskItem> allTasks, String status, String priority, Integer employeeId, LocalDate startLd, LocalDate endLd) {
        return allTasks.stream()
                .filter(t -> {
                    if (status == null || "all".equalsIgnoreCase(status)) return true;
                    if ("OVERDUE_RISK".equalsIgnoreCase(status) || "Overdue".equalsIgnoreCase(status)) {
                        return !"Completed".equalsIgnoreCase(t.getStatus()) && "Overdue".equalsIgnoreCase(t.getDeadlineRisk());
                    }
                    if ("Paused".equalsIgnoreCase(status) || "PREEMPTED".equalsIgnoreCase(status)) {
                        return "Paused".equalsIgnoreCase(t.getStatus()) || "PREEMPTED".equalsIgnoreCase(t.getStatus());
                    }
                    return status.equalsIgnoreCase(t.getStatus());
                })
                .filter(t -> priority == null || "all".equalsIgnoreCase(priority) || (t.getPriority() != null && t.getPriority().equalsIgnoreCase(priority)))
                .filter(t -> employeeId == null || employeeId <= 0 || (t.getAssignedEmployeeId() != null && t.getAssignedEmployeeId().equals(employeeId)))
                .filter(t -> {
                    if (startLd != null && t.getCreatedAt() != null && t.getCreatedAt().toLocalDate().isBefore(startLd)) return false;
                    if (endLd != null && t.getCreatedAt() != null && t.getCreatedAt().toLocalDate().isAfter(endLd)) return false;
                    return true;
                })
                .collect(Collectors.toList());
    }

    // =========================================================================
    // REPORT BUILDERS
    // =========================================================================

    private void buildSummaryReport(PdfDocument doc, String status, String priority, Integer employeeId, String startDate, String endDate, String headerTitle) {
        LocalDate startLd = (startDate != null && !startDate.isBlank()) ? parseDate(startDate) : null;
        LocalDate endLd = (endDate != null && !endDate.isBlank()) ? parseDate(endDate) : null;
        List<TaskItem> tasks = filterTasks(taskRepository.findAll(), status, priority, employeeId, startLd, endLd);

        long pending = tasks.stream().filter(t -> "Pending".equalsIgnoreCase(t.getStatus()) || "Unassigned".equalsIgnoreCase(t.getStatus())).count();
        long inProgress = tasks.stream().filter(t -> "In Progress".equalsIgnoreCase(t.getStatus())).count();
        long completed = tasks.stream().filter(t -> "Completed".equalsIgnoreCase(t.getStatus())).count();
        long overdue = tasks.stream().filter(t -> !"Completed".equalsIgnoreCase(t.getStatus()) && "Overdue".equalsIgnoreCase(t.getDeadlineRisk())).count();

        doc.addHeader(headerTitle != null ? headerTitle : "EXECUTIVE TASK ALLOCATION & STATUS REPORT");
        doc.addMetadata("Scope: Filtered Workspace Allocation", "Generated: " + LocalDateTime.now().format(DATE_FMT));

        // KPI Metric Cards
        doc.addKpiRow(new String[][]{
                {"TOTAL TASKS", String.valueOf(tasks.size())},
                {"PENDING", String.valueOf(pending)},
                {"IN PROGRESS", String.valueOf(inProgress)},
                {"COMPLETED", String.valueOf(completed)},
                {"OVERDUE", String.valueOf(overdue)}
        });

        // Table
        String[] headers = {"ID", "TASK TITLE", "SKILL", "PRIORITY", "DUR", "ASSIGNEE", "STATUS", "RISK"};
        float[] widths = {36f, 160f, 65f, 52f, 32f, 85f, 60f, 50f};

        List<String[]> rows = new ArrayList<>();
        for (TaskItem t : tasks) {
            rows.add(new String[]{
                    "#" + t.getId(),
                    t.getTitle(),
                    t.getRequiredSkill() != null ? t.getRequiredSkill() : "-",
                    t.getPriority() != null ? t.getPriority() : "Medium",
                    t.getDurationHours() + "h",
                    t.getAssignedEmployeeName() != null ? t.getAssignedEmployeeName() : "Unassigned",
                    t.getStatus(),
                    t.getDeadlineRisk() != null ? t.getDeadlineRisk() : "On Track"
            });
        }

        doc.addTable(headers, widths, rows);
    }

    private void buildWorkforceReport(PdfDocument doc, Integer employeeId) {
        List<Employee> employees = employeeRepository.findAll().stream()
                .filter(e -> employeeId == null || employeeId <= 0 || e.getId() == employeeId)
                .collect(Collectors.toList());
        List<TaskItem> allTasks = taskRepository.findAll();

        long availableCount = employees.stream().filter(Employee::isAvailable).count();
        int totalLoad = employees.stream().mapToInt(Employee::getWorkloadHours).sum();
        int totalCap = employees.stream().mapToInt(Employee::getMaxWorkload).sum();
        int avgUtil = totalCap > 0 ? Math.round(((float) totalLoad / totalCap) * 100) : 0;

        doc.addHeader("WORKFORCE CAPACITY & UTILIZATION REPORT");
        doc.addMetadata("Scope: Operational Personnel Roster", "Generated: " + LocalDateTime.now().format(DATE_FMT));

        doc.addKpiRow(new String[][]{
                {"TOTAL EMPLOYEES", String.valueOf(employees.size())},
                {"AVAILABLE", String.valueOf(availableCount)},
                {"TOTAL WORKLOAD", totalLoad + "h"},
                {"TOTAL CAPACITY", totalCap + "h"},
                {"AVG UTILIZATION", avgUtil + "%"}
        });

        String[] headers = {"ID", "NAME", "ROLE", "SKILLS & PROFICIENCY", "ACTIVE", "LOAD", "MAX", "UTIL%"};
        float[] widths = {36f, 100f, 85f, 175f, 40f, 36f, 36f, 32f};

        List<String[]> rows = new ArrayList<>();
        for (Employee e : employees) {
            long activeTasks = allTasks.stream()
                    .filter(t -> t.getAssignedEmployeeId() != null && t.getAssignedEmployeeId() == e.getId() && !"Completed".equalsIgnoreCase(t.getStatus()))
                    .count();

            StringBuilder skillsSb = new StringBuilder();
            if (e.getSkills() != null) {
                for (String s : e.getSkills()) {
                    if (skillsSb.length() > 0) skillsSb.append(", ");
                    String p = e.getProficiencyForSkill(s);
                    skillsSb.append(s).append("(").append(p.charAt(0)).append(")");
                }
            }

            int load = e.getWorkloadHours();
            int max = Math.max(1, e.getMaxWorkload());
            int util = Math.min(100, Math.round(((float) load / max) * 100));

            rows.add(new String[]{
                    "#" + e.getId(),
                    e.getName(),
                    e.getRole() != null ? e.getRole() : "Developer",
                    skillsSb.toString(),
                    String.valueOf(activeTasks),
                    load + "h",
                    max + "h",
                    util + "%"
            });
        }

        doc.addTable(headers, widths, rows);
    }

    private void buildHistoryReport(PdfDocument doc, String status, String priority, Integer employeeId, String startDate, String endDate, boolean onlyReassignments) {
        LocalDate startLd = parseDate(startDate);
        LocalDate endLd = parseDate(endDate);
        Map<Integer, TaskItem> taskMap = new HashMap<>();
        for (TaskItem t : taskRepository.findAll()) taskMap.put(t.getId(), t);

        List<Assignment> history = assignmentRepository.findAllByOrderByAssignmentTimeDesc().stream()
                .filter(a -> !onlyReassignments || a.isReassigned() || "REASSIGNED".equalsIgnoreCase(a.getOutcome()) || "PREEMPTED".equalsIgnoreCase(a.getOutcome()))
                .filter(a -> {
                    if (employeeId != null && employeeId > 0 && (a.getEmployeeId() == null || !a.getEmployeeId().equals(employeeId))) {
                        return false;
                    }
                    if (status != null && !"all".equalsIgnoreCase(status)) {
                        if ("Assigned".equalsIgnoreCase(status) || "SUCCESS".equalsIgnoreCase(status)) {
                            if (!"SUCCESS".equalsIgnoreCase(a.getOutcome()) && !"Assigned".equalsIgnoreCase(a.getOutcome())) return false;
                        } else if ("Unassigned".equalsIgnoreCase(status) || "FAILED".equalsIgnoreCase(status)) {
                            if (!"FAILED".equalsIgnoreCase(a.getOutcome())) return false;
                        } else if ("Paused".equalsIgnoreCase(status) || "PREEMPTED".equalsIgnoreCase(status)) {
                            if (!"PREEMPTED".equalsIgnoreCase(a.getOutcome()) && !a.isReassigned()) return false;
                        } else if ("Completed".equalsIgnoreCase(status)) {
                            TaskItem t = taskMap.get(a.getTaskId());
                            if (t == null || !"Completed".equalsIgnoreCase(t.getStatus())) return false;
                        } else {
                            if (!status.equalsIgnoreCase(a.getOutcome())) return false;
                        }
                    }
                    if (priority != null && !"all".equalsIgnoreCase(priority)) {
                        TaskItem t = a.getTask() != null ? a.getTask() : taskMap.get(a.getTaskId());
                        if (t != null && !priority.equalsIgnoreCase(t.getPriority())) return false;
                    }
                    if (startLd != null && a.getAssignmentTime() != null && a.getAssignmentTime().toLocalDate().isBefore(startLd)) return false;
                    if (endLd != null && a.getAssignmentTime() != null && a.getAssignmentTime().toLocalDate().isAfter(endLd)) return false;
                    return true;
                })
                .limit(150)
                .collect(Collectors.toList());

        long successCount = history.stream().filter(a -> "SUCCESS".equalsIgnoreCase(a.getOutcome()) || "REASSIGNED".equalsIgnoreCase(a.getOutcome())).count();
        long preemptionCount = history.stream().filter(a -> "PREEMPTED".equalsIgnoreCase(a.getOutcome()) || a.isReassigned()).count();

        doc.addHeader(onlyReassignments ? "AUTOMATIC & MANUAL REASSIGNMENT AUDIT REPORT" : "ASSIGNMENT ENGINE AUDIT & DISPATCH LOG");
        doc.addMetadata("Scope: Automated Heuristic Dispatch Audit", "Generated: " + LocalDateTime.now().format(DATE_FMT));

        doc.addKpiRow(new String[][]{
                {"TOTAL LOGGED", String.valueOf(history.size())},
                {"SUCCESSFUL", String.valueOf(successCount)},
                {"PREEMPTIONS / REASSIGNS", String.valueOf(preemptionCount)},
                {"ALGORITHM", "Weighted Heuristic"}
        });

        String[] headers = {"LOG ID", "TASK NAME", "ASSIGNEE", "WORKLOAD", "OUTCOME", "TIMESTAMP", "DECISION SUMMARY"};
        float[] widths = {44f, 110f, 80f, 54f, 54f, 80f, 118f};

        List<String[]> rows = new ArrayList<>();
        for (Assignment a : history) {
            String wl = (a.getWorkloadBefore() != null ? a.getWorkloadBefore() : 0) + "h->" + (a.getWorkloadAfter() != null ? a.getWorkloadAfter() : 0) + "h";
            String ts = a.getAssignmentTime() != null ? a.getAssignmentTime().format(SHORT_DATE_FMT) : "-";
            rows.add(new String[]{
                    "#" + a.getId(),
                    a.getTaskTitle() != null ? a.getTaskTitle() : "Task #" + a.getTaskId(),
                    a.getEmployeeName() != null ? a.getEmployeeName() : "Unassigned",
                    wl,
                    a.getOutcome(),
                    ts,
                    a.getReason() != null ? a.getReason() : a.getAlgorithm()
            });
        }

        doc.addTable(headers, widths, rows);
    }

    private void buildIncidentsReport(PdfDocument doc, Integer employeeId) {
        List<EmergencyReport> emergencies = emergencyRepository.findAllByOrderByCreatedAtDesc();
        List<PreemptionRecord> preemptions = preemptionRepository.findAllByOrderByPreemptedAtDesc();

        long openCount = emergencies.stream().filter(e -> "OPEN".equalsIgnoreCase(e.getStatus())).count();
        long resolvedCount = emergencies.stream().filter(e -> "RESOLVED".equalsIgnoreCase(e.getStatus())).count();

        doc.addHeader("INCIDENT RESPONSE & PREEMPTION TIMELINE");
        doc.addMetadata("Scope: Personnel Emergencies & Task Preemptions", "Generated: " + LocalDateTime.now().format(DATE_FMT));

        doc.addKpiRow(new String[][]{
                {"EMERGENCIES", String.valueOf(emergencies.size())},
                {"OPEN", String.valueOf(openCount)},
                {"RESOLVED", String.valueOf(resolvedCount)},
                {"PREEMPTION EVENTS", String.valueOf(preemptions.size())}
        });

        // 1. Emergencies Table
        doc.addSectionTitle("PERSONNEL EMERGENCY INCIDENTS");
        String[] eHeaders = {"ID", "EMPLOYEE", "INCIDENT TYPE", "AFFECTED TASK", "STATUS", "SUBMITTED", "DESCRIPTION"};
        float[] eWidths = {36f, 85f, 75f, 110f, 54f, 80f, 100f};

        List<String[]> eRows = new ArrayList<>();
        for (EmergencyReport er : emergencies) {
            String ts = er.getCreatedAt() != null ? er.getCreatedAt().format(SHORT_DATE_FMT) : "-";
            eRows.add(new String[]{
                    "#" + er.getId(),
                    er.getEmployeeName() != null ? er.getEmployeeName() : "Emp #" + er.getEmployeeId(),
                    er.getType() != null ? er.getType() : "Emergency",
                    er.getTaskTitle() != null ? er.getTaskTitle() : "-",
                    er.getStatus(),
                    ts,
                    er.getDescription() != null ? er.getDescription() : "-"
            });
        }
        doc.addTable(eHeaders, eWidths, eRows);

        // 2. Preemptions Table
        doc.addSectionTitle("PRIORITY PREEMPTION & SUSPENSION TIMELINE");
        String[] pHeaders = {"ID", "URGENT TASK", "PRIO", "PAUSED TASK", "WORKER", "SAVED PROGRESS", "STATUS"};
        float[] pWidths = {36f, 125f, 44f, 125f, 80f, 80f, 50f};

        List<String[]> pRows = new ArrayList<>();
        for (PreemptionRecord pr : preemptions) {
            pRows.add(new String[]{
                    "#" + pr.getId(),
                    pr.getPreemptingTaskTitle(),
                    pr.getPreemptingTaskPriority(),
                    pr.getPreemptedTaskTitle(),
                    pr.getEmployeeName(),
                    pr.getSavedRemainingHours() + "h (" + pr.getSavedProgressPercentage() + "%)",
                    pr.getStatus()
            });
        }
        doc.addTable(pHeaders, pWidths, pRows);
    }

    private void buildPreemptionOnlyReport(PdfDocument doc, String priority, Integer employeeId, String startDate, String endDate) {
        LocalDate startLd = (startDate != null && !startDate.isBlank()) ? parseDate(startDate) : null;
        LocalDate endLd = (endDate != null && !endDate.isBlank()) ? parseDate(endDate) : null;

        List<PreemptionRecord> preemptions = preemptionRepository.findAllByOrderByPreemptedAtDesc().stream()
                .filter(pr -> employeeId == null || employeeId <= 0 || pr.getEmployeeId() == employeeId || (pr.getReplacementEmployeeId() != null && pr.getReplacementEmployeeId().equals(employeeId)))
                .filter(pr -> priority == null || "all".equalsIgnoreCase(priority) || priority.equalsIgnoreCase(pr.getPreemptedTaskPriority()))
                .filter(pr -> {
                    if (startLd != null && pr.getPreemptedAt() != null && pr.getPreemptedAt().toLocalDate().isBefore(startLd)) return false;
                    if (endLd != null && pr.getPreemptedAt() != null && pr.getPreemptedAt().toLocalDate().isAfter(endLd)) return false;
                    return true;
                })
                .collect(Collectors.toList());

        long resumed = preemptions.stream().filter(p -> "RESUMED".equalsIgnoreCase(p.getStatus())).count();
        long reassigned = preemptions.stream().filter(p -> "REASSIGNED".equalsIgnoreCase(p.getReassignmentStatus())).count();

        doc.addHeader("PREEMPTION & AUTOMATIC REASSIGNMENT REPORT");
        doc.addMetadata("Scope: Task Preemption Checkpoints & Recovery History", "Generated: " + LocalDateTime.now().format(DATE_FMT));

        doc.addKpiRow(new String[][]{
                {"PREEMPTION EVENTS", String.valueOf(preemptions.size())},
                {"RESUMED ORIGINAL", String.valueOf(resumed)},
                {"AUTO REASSIGNED", String.valueOf(reassigned)},
                {"CHECKPOINTS", "Preserved"}
        });

        String[] pHeaders = {"ID", "PREEMPTING TASK", "PREEMPTED TASK", "ORIGINAL -> REPL", "REASON", "PROGRESS", "STATUS"};
        float[] pWidths = {34f, 110f, 115f, 105f, 54f, 62f, 60f};

        List<String[]> pRows = new ArrayList<>();
        for (PreemptionRecord pr : preemptions) {
            String empTransfer = pr.getEmployeeName() + (pr.getReplacementEmployeeName() != null ? "->" + pr.getReplacementEmployeeName() : "");
            pRows.add(new String[]{
                    "#" + pr.getId(),
                    pr.getPreemptingTaskTitle(),
                    pr.getPreemptedTaskTitle(),
                    empTransfer,
                    pr.getReassignmentReason() != null ? pr.getReassignmentReason() : "TIMEOUT",
                    pr.getSavedProgressPercentage() + "% (" + pr.getSavedRemainingHours() + "h)",
                    pr.getReassignmentStatus() != null ? pr.getReassignmentStatus() : pr.getStatus()
            });
        }
        doc.addTable(pHeaders, pWidths, pRows);
    }

    // =========================================================================
    // LIGHTWEIGHT PURE-JAVA COMPLIANT PDF 1.4 BUILDER
    // =========================================================================

    public static class PdfDocument {
        private final List<PageContent> pages = new ArrayList<>();
        private PageContent currentPage;
        private float currentY;
        private static final float PAGE_WIDTH = 612f;
        private static final float PAGE_HEIGHT = 792f;
        private static final float MARGIN_LEFT = 36f;
        private static final float MARGIN_TOP = 40f;
        private static final float MARGIN_BOTTOM = 40f;
        private static final float CONTENT_WIDTH = PAGE_WIDTH - (2 * MARGIN_LEFT); // 540f

        public PdfDocument() {
            newPage();
        }

        private void newPage() {
            currentPage = new PageContent(pages.size() + 1);
            pages.add(currentPage);
            currentY = PAGE_HEIGHT - MARGIN_TOP;
        }

        private void checkPageBreak(float requiredHeight) {
            if (currentY - requiredHeight < MARGIN_BOTTOM) {
                newPage();
            }
        }

        public void addHeader(String title) {
            // Dark Header banner
            float bannerHeight = 52f;
            currentY -= bannerHeight;
            currentPage.drawRect(MARGIN_LEFT, currentY, CONTENT_WIDTH, bannerHeight, 0.06f, 0.09f, 0.16f, true); // Midnight Navy
            currentPage.drawRect(MARGIN_LEFT, currentY, CONTENT_WIDTH, 3f, 0.13f, 0.77f, 0.36f, true); // Electric Lime line

            // White Title & Subtitle
            currentPage.drawText(MARGIN_LEFT + 14f, currentY + 28f, "TASKFLOW OPERATIONS & DISPATCH CONSOLE", "/F2", 9f, 0.55f, 0.65f, 0.75f);
            currentPage.drawText(MARGIN_LEFT + 14f, currentY + 12f, title, "/F2", 13f, 1.0f, 1.0f, 1.0f);
            currentY -= 12f;
        }

        public void addMetadata(String leftText, String rightText) {
            currentPage.drawText(MARGIN_LEFT, currentY - 10f, leftText, "/F1", 8.5f, 0.3f, 0.35f, 0.45f);
            float rightX = PAGE_WIDTH - MARGIN_LEFT - (rightText.length() * 5.2f);
            currentPage.drawText(rightX, currentY - 10f, rightText, "/F2", 8.5f, 0.15f, 0.2f, 0.3f);
            currentY -= 20f;
        }

        public void addSectionTitle(String title) {
            checkPageBreak(30f);
            currentY -= 8f;
            currentPage.drawRect(MARGIN_LEFT, currentY - 14f, CONTENT_WIDTH, 16f, 0.93f, 0.95f, 0.98f, true);
            currentPage.drawRect(MARGIN_LEFT, currentY - 14f, 3f, 16f, 0.1f, 0.5f, 0.9f, true);
            currentPage.drawText(MARGIN_LEFT + 8f, currentY - 10f, title, "/F2", 9.5f, 0.08f, 0.12f, 0.25f);
            currentY -= 22f;
        }

        public void addKpiRow(String[][] kpis) {
            checkPageBreak(38f);
            float cardWidth = CONTENT_WIDTH / kpis.length;
            float cardHeight = 32f;
            currentY -= cardHeight;

            for (int i = 0; i < kpis.length; i++) {
                float x = MARGIN_LEFT + (i * cardWidth);
                currentPage.drawRect(x, currentY, cardWidth - 4f, cardHeight, 0.96f, 0.97f, 0.99f, true);
                currentPage.drawRect(x, currentY, cardWidth - 4f, cardHeight, 0.85f, 0.88f, 0.93f, false);
                currentPage.drawText(x + 6f, currentY + 19f, kpis[i][0], "/F2", 7f, 0.4f, 0.45f, 0.55f);
                currentPage.drawText(x + 6f, currentY + 6f, kpis[i][1], "/F2", 12f, 0.05f, 0.1f, 0.2f);
            }
            currentY -= 14f;
        }

        public void addTable(String[] headers, float[] widths, List<String[]> rows) {
            float rowHeight = 16f;
            float headerHeight = 18f;

            checkPageBreak(headerHeight + rowHeight + 10f);

            // Table Header
            drawTableHeader(headers, widths, headerHeight);

            // Table Rows
            boolean alternate = false;
            for (String[] row : rows) {
                if (currentY - rowHeight < MARGIN_BOTTOM) {
                    newPage();
                    drawTableHeader(headers, widths, headerHeight);
                }

                currentY -= rowHeight;
                if (alternate) {
                    currentPage.drawRect(MARGIN_LEFT, currentY, CONTENT_WIDTH, rowHeight, 0.97f, 0.98f, 0.99f, true);
                }
                currentPage.drawRect(MARGIN_LEFT, currentY, CONTENT_WIDTH, rowHeight, 0.90f, 0.92f, 0.95f, false);

                float colX = MARGIN_LEFT;
                for (int i = 0; i < headers.length; i++) {
                    String val = (i < row.length && row[i] != null) ? row[i] : "";
                    float cellWidth = widths[i];
                    String clipped = clipText(val, cellWidth);

                    // Badge highlighting for outcomes & priorities
                    if ("CRITICAL".equalsIgnoreCase(val) || "OVERDUE".equalsIgnoreCase(val) || "OPEN".equalsIgnoreCase(val)) {
                        currentPage.drawText(colX + 4f, currentY + 4.5f, clipped, "/F2", 8f, 0.8f, 0.1f, 0.1f);
                    } else if ("HIGH".equalsIgnoreCase(val) || "AT RISK".equalsIgnoreCase(val)) {
                        currentPage.drawText(colX + 4f, currentY + 4.5f, clipped, "/F2", 8f, 0.85f, 0.4f, 0.0f);
                    } else if ("SUCCESS".equalsIgnoreCase(val) || "COMPLETED".equalsIgnoreCase(val) || "RESOLVED".equalsIgnoreCase(val) || "ON TRACK".equalsIgnoreCase(val)) {
                        currentPage.drawText(colX + 4f, currentY + 4.5f, clipped, "/F2", 8f, 0.05f, 0.55f, 0.2f);
                    } else if (i == 0) {
                        currentPage.drawText(colX + 4f, currentY + 4.5f, clipped, "/F2", 8f, 0.2f, 0.25f, 0.35f);
                    } else {
                        currentPage.drawText(colX + 4f, currentY + 4.5f, clipped, "/F1", 8f, 0.15f, 0.2f, 0.25f);
                    }
                    colX += cellWidth;
                }
                alternate = !alternate;
            }
            currentY -= 12f;
        }

        private void drawTableHeader(String[] headers, float[] widths, float height) {
            currentY -= height;
            currentPage.drawRect(MARGIN_LEFT, currentY, CONTENT_WIDTH, height, 0.12f, 0.17f, 0.26f, true);
            float colX = MARGIN_LEFT;
            for (int i = 0; i < headers.length; i++) {
                currentPage.drawText(colX + 4f, currentY + 5.5f, headers[i], "/F2", 7.5f, 1.0f, 1.0f, 1.0f);
                colX += widths[i];
            }
        }

        private String clipText(String text, float widthPoints) {
            int maxChars = (int) (widthPoints / 4.8f);
            if (maxChars <= 3) return text;
            if (text.length() > maxChars) {
                return text.substring(0, maxChars - 2) + "..";
            }
            return text;
        }

        public byte[] build() {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try {
                // PDF Header
                out.write("%PDF-1.4\n%\u00E2\u00E3\u00CF\u00D3\n".getBytes(StandardCharsets.ISO_8859_1));

                List<Long> offsets = new ArrayList<>();
                offsets.add(0L); // 0th object

                // 1. Catalog
                offsets.add((long) out.size());
                out.write("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n".getBytes(StandardCharsets.US_ASCII));

                // 2. Pages object placeholder (will reference page objects 4, 6, ...)
                int pageCount = pages.size();
                offsets.add((long) out.size());
                StringBuilder pagesKids = new StringBuilder();
                for (int i = 0; i < pageCount; i++) {
                    int pageObjNum = 4 + (i * 2);
                    pagesKids.append(pageObjNum).append(" 0 R ");
                }
                out.write(String.format("2 0 obj\n<< /Type /Pages /Kids [%s] /Count %d >>\nendobj\n", pagesKids.toString().trim(), pageCount).getBytes(StandardCharsets.US_ASCII));

                // 3. Fonts: F1 = Helvetica, F2 = Helvetica-Bold
                offsets.add((long) out.size());
                out.write("3 0 obj\n<< /F1 << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> /F2 << /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold >> >>\nendobj\n".getBytes(StandardCharsets.US_ASCII));

                // Page objects and stream contents
                for (int i = 0; i < pageCount; i++) {
                    int pageObjNum = 4 + (i * 2);
                    int contentObjNum = pageObjNum + 1;
                    PageContent page = pages.get(i);

                    // Add page footer
                    page.drawRect(MARGIN_LEFT, MARGIN_BOTTOM - 15f, CONTENT_WIDTH, 0.5f, 0.8f, 0.85f, 0.9f, true);
                    page.drawText(MARGIN_LEFT, MARGIN_BOTTOM - 26f, "TASKFLOW OPERATIONS CONSOLE | OFFICIAL OPERATIONAL REPORT", "/F1", 7f, 0.5f, 0.55f, 0.65f);
                    String pageStr = String.format("PAGE %d OF %d", (i + 1), pageCount);
                    page.drawText(PAGE_WIDTH - MARGIN_LEFT - 60f, MARGIN_BOTTOM - 26f, pageStr, "/F2", 7.5f, 0.3f, 0.35f, 0.45f);

                    byte[] streamBytes = page.getContentBytes();

                    // Page Object
                    offsets.add((long) out.size());
                    out.write(String.format("%d 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font 3 0 R >> /Contents %d 0 R >>\nendobj\n", pageObjNum, contentObjNum).getBytes(StandardCharsets.US_ASCII));

                    // Stream Object
                    offsets.add((long) out.size());
                    out.write(String.format("%d 0 obj\n<< /Length %d >>\nstream\n", contentObjNum, streamBytes.length).getBytes(StandardCharsets.US_ASCII));
                    out.write(streamBytes);
                    out.write("\nendstream\nendobj\n".getBytes(StandardCharsets.US_ASCII));
                }

                // Cross-Reference Table
                long startXref = out.size();
                int totalObjects = 3 + (pageCount * 2) + 1;
                out.write(String.format("xref\n0 %d\n0000000000 65535 f \n", totalObjects).getBytes(StandardCharsets.US_ASCII));
                for (int i = 1; i < totalObjects; i++) {
                    long off = (i < offsets.size()) ? offsets.get(i) : 0L;
                    out.write(String.format("%010d 00000 n \n", off).getBytes(StandardCharsets.US_ASCII));
                }

                // Trailer
                out.write(String.format("trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n", totalObjects, startXref).getBytes(StandardCharsets.US_ASCII));

            } catch (IOException e) {
                throw new RuntimeException("PDF generation failed", e);
            }
            return out.toByteArray();
        }
    }

    private static class PageContent {
        private final int pageNumber;
        private final StringBuilder stream = new StringBuilder();

        public PageContent(int pageNumber) {
            this.pageNumber = pageNumber;
        }

        public void drawText(float x, float y, String text, String font, float size, float r, float g, float b) {
            if (text == null || text.isBlank()) return;
            String sanitized = sanitizePdfString(text);
            stream.append(String.format(Locale.US, "BT %s %.1f Tf %.2f %.2f %.2f rg 1 0 0 1 %.2f %.2f Tm (%s) Tj ET\n",
                    font, size, r, g, b, x, y, sanitized));
        }

        public void drawRect(float x, float y, float w, float h, float r, float g, float b, boolean fill) {
            if (fill) {
                stream.append(String.format(Locale.US, "%.2f %.2f %.2f rg %.2f %.2f %.2f %.2f re f\n",
                        r, g, b, x, y, w, h));
            } else {
                stream.append(String.format(Locale.US, "0.5 w %.2f %.2f %.2f RG %.2f %.2f %.2f %.2f re S\n",
                        r, g, b, x, y, w, h));
            }
        }

        public byte[] getContentBytes() {
            return stream.toString().getBytes(StandardCharsets.US_ASCII);
        }

        private String sanitizePdfString(String in) {
            StringBuilder sb = new StringBuilder();
            for (char c : in.toCharArray()) {
                if (c == '(' || c == ')' || c == '\\') {
                    sb.append('\\').append(c);
                } else if (c >= 32 && c <= 126) {
                    sb.append(c);
                } else if (c == ' ' || c == '\t') {
                    sb.append(' ');
                } else {
                    sb.append('?'); // non-ascii replacement for standard font safety
                }
            }
            return sb.toString();
        }
    }
}
