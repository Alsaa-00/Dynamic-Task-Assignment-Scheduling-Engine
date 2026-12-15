package com.taskengine.service;

import com.taskengine.model.*;
import com.taskengine.repository.*;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

@Service
public class DemoDatasetService {

    private final EmployeeRepository employeeRepository;
    private final TaskItemRepository taskRepository;
    private final UserAccountRepository userAccountRepository;
    private final AssignmentRepository assignmentRepository;
    private final EmergencyReportRepository emergencyRepository;
    private final PreemptionRecordRepository preemptionRepository;
    private final PasswordEncoder passwordEncoder;

    public DemoDatasetService(EmployeeRepository employeeRepository,
                              TaskItemRepository taskRepository,
                              UserAccountRepository userAccountRepository,
                              AssignmentRepository assignmentRepository,
                              EmergencyReportRepository emergencyRepository,
                              PreemptionRecordRepository preemptionRepository,
                              PasswordEncoder passwordEncoder) {
        this.employeeRepository = employeeRepository;
        this.taskRepository = taskRepository;
        this.userAccountRepository = userAccountRepository;
        this.assignmentRepository = assignmentRepository;
        this.emergencyRepository = emergencyRepository;
        this.preemptionRepository = preemptionRepository;
        this.passwordEncoder = passwordEncoder;
    }

    @Transactional
    public synchronized Map<String, Object> seedRealisticDataset(boolean forceReset) {
        if (forceReset) {
            preemptionRepository.deleteAll();
            emergencyRepository.deleteAll();
            assignmentRepository.deleteAll();
            taskRepository.deleteAll();
            // delete user accounts associated with employees
            List<UserAccount> accounts = userAccountRepository.findAll();
            for (UserAccount acc : accounts) {
                if (acc.getRole() == Role.EMPLOYEE) {
                    userAccountRepository.delete(acc);
                }
            }
            employeeRepository.deleteAll();
        }

        long currentEmpCount = employeeRepository.count();
        long currentTaskCount = taskRepository.findAll().stream()
                .filter(t -> !"Completed".equalsIgnoreCase(t.getStatus()))
                .count();

        if (!forceReset && currentEmpCount >= 50 && currentTaskCount >= 100) {
            return Map.of(
                    "status", "ALREADY_POPULATED",
                    "message", "Dataset already has " + currentEmpCount + " employees and " + currentTaskCount + " active tasks.",
                    "totalEmployees", currentEmpCount,
                    "activeTasks", currentTaskCount
            );
        }

        // 1. Ensure Manager UserAccount exists
        if (userAccountRepository.findByUsername("manager").isEmpty()) {
            userAccountRepository.save(new UserAccount("manager", passwordEncoder.encode("manager123"), Role.MANAGER, null));
        }

        // 2. Populate 50 Diverse Employees if below 50
        List<Employee> employees = employeeRepository.findAll();
        if (employees.size() < 50) {
            employees = seed50Employees(employees);
        }

        // 3. Populate exactly 100 Active Tasks + 15 Completed Tasks if active < 100
        List<TaskItem> activeTasks = taskRepository.findAll().stream()
                .filter(t -> !"Completed".equalsIgnoreCase(t.getStatus()))
                .toList();

        if (activeTasks.size() < 100) {
            seed100ActiveTasksAndHistory(employees);
        }

        // 4. Recalculate employee workloads accurately
        recalculateAllEmployeeWorkloads();

        long finalEmpCount = employeeRepository.count();
        List<TaskItem> allTasks = taskRepository.findAll();
        long finalActiveTasks = allTasks.stream().filter(t -> !"Completed".equalsIgnoreCase(t.getStatus())).count();
        long pending = allTasks.stream().filter(t -> "Pending".equalsIgnoreCase(t.getStatus())).count();
        long assigned = allTasks.stream().filter(t -> "Assigned".equalsIgnoreCase(t.getStatus())).count();
        long inProgress = allTasks.stream().filter(t -> "In Progress".equalsIgnoreCase(t.getStatus())).count();
        long paused = allTasks.stream().filter(t -> "Paused".equalsIgnoreCase(t.getStatus())).count();
        long completed = allTasks.stream().filter(t -> "Completed".equalsIgnoreCase(t.getStatus())).count();

        return Map.of(
                "status", "SUCCESS",
                "message", "Realistic dataset initialized successfully.",
                "totalEmployees", finalEmpCount,
                "activeTasks", finalActiveTasks,
                "pendingTasks", pending,
                "assignedTasks", assigned,
                "inProgressTasks", inProgress,
                "pausedTasks", paused,
                "completedTasks", completed,
                "totalAssignmentsLogged", assignmentRepository.count()
        );
    }

    private List<Employee> seed50Employees(List<Employee> existing) {
        // Roster definitions: 50 realistic diverse tech roles
        Object[][] rosterData = new Object[][]{
                // Existing anchor members
                {"Alsaba Awati", "alsaba@company.com", "Senior Backend Engineer", new String[]{"Java", "Python", "Security"}, true, 40, 4.9},
                {"Omkar Mahendrakar", "omkar@company.com", "Database Systems Engineer", new String[]{"Java", "SQL", "Testing"}, true, 40, 4.8},
                {"Harsh Vardhan", "harsh@company.com", "DevOps Infrastructure Lead", new String[]{"DevOps", "Security", "Docker"}, true, 40, 4.7},
                {"Rakshita Rao", "rakshita@company.com", "Cloud Platform Engineer", new String[]{"DevOps", "Python", "Database Management"}, true, 40, 4.8},
                {"Alex Rivera", "alex@company.com", "Principal Full Stack Architect", new String[]{"Java", "React js", "SQL", "JavaScript"}, true, 40, 5.0},
                {"Jiya Awati", "jiya@company.com", "Lead Microservices Developer", new String[]{"Spring Boot", "Java", "Database Management"}, true, 40, 4.9},
                {"Arman Khan", "arman@company.com", "Senior Data Pipeline Engineer", new String[]{"Spring Boot", "Python", "SQL"}, true, 40, 4.7},
                {"Sakshi Deshmukh", "sakshi@company.com", "Frontend UI Specialist", new String[]{"React js", "HTML/CSS", "JavaScript"}, true, 40, 4.6},
                {"Keerthana Suresh", "keerthana@company.com", "QA Automation Engineer", new String[]{"React js", "HTML/CSS", "Testing"}, true, 40, 4.7},
                {"Pooja Hegde", "pooja@company.com", "AppSec & Cloud Architect", new String[]{"CSS", "Testing", "Security"}, true, 40, 4.8},

                // Additional 40 diverse technical professionals
                {"Marcus Vance", "marcus.v@company.com", "Site Reliability Engineer", new String[]{"Kubernetes", "DevOps", "Cloud"}, true, 40, 4.9},
                {"Elena Rostova", "elena.r@company.com", "Security Operations Lead", new String[]{"Security", "Python", "Testing"}, true, 40, 4.8},
                {"Sanjay Patel", "sanjay.p@company.com", "Senior Distributed Systems Eng", new String[]{"Java", "Spring Boot", "SQL"}, true, 40, 4.6},
                {"Mei Chen", "mei.c@company.com", "Senior Frontend Engineer", new String[]{"React js", "TypeScript", "UI/UX"}, true, 40, 4.9},
                {"Liam O'Connor", "liam.o@company.com", "Cloud Infrastructure Architect", new String[]{"AWS", "Cloud", "Terraform"}, true, 40, 4.7},
                {"Fatima Zahra", "fatima.z@company.com", "Data Platform Engineer", new String[]{"Python", "SQL", "Data Pipelines"}, true, 40, 4.8},
                {"Carlos Mendez", "carlos.m@company.com", "DevOps & Release Engineer", new String[]{"Docker", "DevOps", "Kubernetes"}, true, 40, 4.5},
                {"Chloe Martin", "chloe.m@company.com", "Senior QA Systems Architect", new String[]{"Testing", "Python", "Java"}, true, 40, 4.8},
                {"Vikram Sethi", "vikram.s@company.com", "Full Stack Solutions Engineer", new String[]{"Java", "React js", "PostgreSQL"}, true, 40, 4.6},
                {"Zoe Washington", "zoe.w@company.com", "Lead Product Designer & UI/UX", new String[]{"UI/UX", "HTML/CSS", "React js"}, true, 40, 4.9},

                {"David Kim", "david.k@company.com", "Backend Platform Engineer", new String[]{"Java", "Spring Boot", "Microservices"}, true, 40, 4.7},
                {"Aisha Al-Mansoor", "aisha.m@company.com", "Database Administrator", new String[]{"SQL", "Database Management", "Security"}, true, 40, 4.8},
                {"Nathan Drake", "nathan.d@company.com", "Cloud Security Engineer", new String[]{"Security", "Cloud", "AWS"}, true, 40, 4.6},
                {"Priya Sharma", "priya.s@company.com", "Frontend Performance Lead", new String[]{"React js", "JavaScript", "HTML/CSS"}, true, 40, 4.7},
                {"Lucas Silva", "lucas.s@company.com", "Infrastructure Automation Eng", new String[]{"DevOps", "Docker", "Python"}, true, 40, 4.5},
                {"Anna Kowalski", "anna.k@company.com", "QA Automation Engineer", new String[]{"Testing", "Java", "SQL"}, true, 40, 4.6},
                {"Taro Tanaka", "taro.t@company.com", "Microservices Architect", new String[]{"Spring Boot", "Java", "Cloud"}, true, 40, 4.9},
                {"Sara Lindqvist", "sara.l@company.com", "Senior Data Architect", new String[]{"Python", "SQL", "Database Management"}, true, 40, 4.8},
                {"Tariq Aziz", "tariq.a@company.com", "Container Platform Engineer", new String[]{"Kubernetes", "Docker", "DevOps"}, true, 40, 4.6},
                {"Olivia Taylor", "olivia.t@company.com", "Lead UI/UX Designer", new String[]{"UI/UX", "HTML/CSS", "Testing"}, true, 40, 4.9},

                {"Benjamin Scott", "benjamin.s@company.com", "Senior Systems Programmer", new String[]{"Java", "Security", "SQL"}, true, 40, 4.7},
                {"Maya Lin", "maya.l@company.com", "Full Stack Web Developer", new String[]{"React js", "Python", "SQL"}, true, 40, 4.8},
                {"Gabriel Santos", "gabriel.s@company.com", "Site Reliability Specialist", new String[]{"Cloud", "DevOps", "AWS"}, true, 40, 4.5},
                {"Hannah Schmidt", "hannah.s@company.com", "Quality Assurance Analyst", new String[]{"Testing", "Security", "Python"}, true, 40, 4.6},
                {"Arjun Nair", "arjun.n@company.com", "Backend Services Developer", new String[]{"Java", "Spring Boot", "Database Management"}, true, 40, 4.7},
                {"Sophie Dubois", "sophie.d@company.com", "Interface & Interaction Eng", new String[]{"React js", "UI/UX", "JavaScript"}, true, 40, 4.8},
                {"Dmitri Volkov", "dmitri.v@company.com", "Cloud Infrastructure Lead", new String[]{"Cloud", "Kubernetes", "Security"}, true, 40, 4.8},
                {"Zara Khan", "zara.k@company.com", "Database Systems Developer", new String[]{"SQL", "Python", "Testing"}, true, 40, 4.7},
                {"Ethan Wright", "ethan.w@company.com", "Build & Release Engineer", new String[]{"DevOps", "Docker", "Java"}, true, 40, 4.6},
                {"Leila Hosseini", "leila.h@company.com", "Senior AppSec Analyst", new String[]{"Security", "Testing", "Cloud"}, true, 40, 4.9},

                // 4 Unavailable / Specialist employees for realistic variance
                {"Yusuf Demir", "yusuf.d@company.com", "Senior Platform Engineer", new String[]{"Java", "Spring Boot", "SQL"}, false, 40, 4.7},
                {"Kavita Reddy", "kavita.r@company.com", "Lead Frontend Architect", new String[]{"React js", "HTML/CSS", "UI/UX"}, false, 40, 4.9},
                {"Leo Rossi", "leo.r@company.com", "Cloud Security Specialist", new String[]{"Security", "DevOps", "Cloud"}, false, 40, 4.6},
                {"Nadia Ivanova", "nadia.i@company.com", "Performance QA Lead", new String[]{"Testing", "Python", "SQL"}, false, 40, 4.8},
                {"Kofi Mensah", "kofi.m@company.com", "DevOps Pipeline Architect", new String[]{"DevOps", "Kubernetes", "AWS"}, true, 40, 4.8},
                {"Grace Hopper-Lee", "grace.hl@company.com", "Principal Systems Architect", new String[]{"Java", "Cloud", "Microservices"}, true, 40, 5.0},
                {"Mateo Gomez", "mateo.g@company.com", "Mobile & Web Engineer", new String[]{"React js", "JavaScript", "Testing"}, true, 40, 4.6},
                {"Amira El-Sayed", "amira.e@company.com", "Data Infrastructure Lead", new String[]{"SQL", "Database Management", "Python"}, true, 40, 4.8},
                {"Jonas Becker", "jonas.b@company.com", "Reliability & Observability Eng", new String[]{"Cloud", "DevOps", "Security"}, true, 40, 4.7},
                {"Tara Campbell", "tara.c@company.com", "Frontend UI/UX Specialist", new String[]{"UI/UX", "React js", "HTML/CSS"}, true, 40, 4.8}
        };

        Set<String> existingEmails = new HashSet<>();
        for (Employee e : existing) {
            if (e.getEmail() != null) existingEmails.add(e.getEmail().trim().toLowerCase());
        }

        List<Employee> newlyAdded = new ArrayList<>();
        for (Object[] r : rosterData) {
            String name = (String) r[0];
            String email = (String) r[1];
            String role = (String) r[2];
            String[] skillsArr = (String[]) r[3];
            boolean avail = (boolean) r[4];
            int maxWorkload = (int) r[5];
            double perf = (double) r[6];

            if (existingEmails.contains(email.toLowerCase())) {
                continue;
            }

            Employee emp = new Employee();
            emp.setName(name);
            emp.setEmail(email);
            emp.setRole(role);
            emp.setSkills(new ArrayList<>(Arrays.asList(skillsArr)));
            emp.setAvailable(avail);
            emp.setMaxWorkload(maxWorkload);
            emp.setWorkloadHours(0);
            emp.setPerformance(perf);
            emp.setPriority(1);

            // Assign realistic proficiency mapping
            Map<String, String> profs = new HashMap<>();
            for (int i = 0; i < skillsArr.length; i++) {
                String sk = skillsArr[i];
                if (i == 0) profs.put(sk, "Advanced");
                else if (i == 1) profs.put(sk, "Intermediate");
                else profs.put(sk, "Beginner");
            }
            emp.setSkillProficiencies(profs);

            emp = employeeRepository.save(emp);
            existingEmails.add(email.toLowerCase());
            newlyAdded.add(emp);

            // Create account
            String username = email.trim().toLowerCase();
            if (userAccountRepository.findByUsername(username).isEmpty()) {
                userAccountRepository.save(new UserAccount(username, passwordEncoder.encode("employee123"), Role.EMPLOYEE, emp));
            }

            if (existing.size() + newlyAdded.size() >= 50) {
                break;
            }
        }

        List<Employee> all = new ArrayList<>(existing);
        all.addAll(newlyAdded);
        return all;
    }

    private void seed100ActiveTasksAndHistory(List<Employee> employees) {
        LocalDate today = LocalDate.now();
        LocalDateTime now = LocalDateTime.now();

        // Separate available employees by primary skill for realistic matching
        Map<String, List<Employee>> skillToEmps = new HashMap<>();
        for (Employee e : employees) {
            if (!e.isAvailable()) continue;
            for (String s : e.getSkills()) {
                skillToEmps.computeIfAbsent(s.toLowerCase(), k -> new ArrayList<>()).add(e);
            }
        }

        List<TaskItem> tasksToSave = new ArrayList<>();
        List<Assignment> historyToSave = new ArrayList<>();

        // -------------------------------------------------------------
        // A. 35 PENDING TASKS (Categorized for Priority Aging)
        // -------------------------------------------------------------
        Object[][] pendingDefs = new Object[][]{
                // Critical (5 tasks with distinct aging)
                {"P0 Urgent Production Outage Fix", "Resolve socket exhaustion in microservices gateway", "Java", "Critical", 4, today.plusDays(1), 35}, // 35m ago -> Critical Aging
                {"P0 Ingress TLS Certificate Renewal", "Rotate compromised root SSL/TLS certificates", "Security", "Critical", 3, today.plusDays(2), 20}, // 20m ago -> Attention Required
                {"P0 Redis Deadlock in Session Broker", "Fix distributed lock leak during multi-pod failover", "DevOps", "Critical", 4, today.plusDays(2), 16}, // 16m ago -> Attention Required
                {"P0 Database Replication Lag Mitigation", "Tune write-ahead log flush intervals on primary replica", "SQL", "Critical", 5, today.plusDays(1), 9}, // 9m ago -> Aging
                {"P0 Security CVE Patch for Spring Core", "Upgrade framework core to patch remote code execution", "Spring Boot", "Critical", 3, today.plusDays(3), 4}, // 4m ago -> Normal

                // High (12 tasks with distinct aging)
                {"Migrate OAuth2 Authorization Server", "Upgrade legacy token store to PKCE compliant OIDC", "Java", "High", 6, today.plusDays(4), 280}, // 4.6h ago -> Critical Aging
                {"Harden Kubernetes Ingress Network Policies", "Block inter-namespace lateral movement on production", "Kubernetes", "High", 5, today.plusDays(5), 260}, // 4.3h ago -> Critical Aging
                {"Implement Multi-Region Database Sharding", "Partition customer tenancy records across geo-clusters", "SQL", "High", 8, today.plusDays(6), 250}, // 4.1h ago -> Critical Aging
                {"Refactor React Operations Heatmap Grid", "Improve rendering frames with virtualization and memoization", "React js", "High", 4, today.plusDays(4), 140}, // 2.3h ago -> Attention Required
                {"Automate Blue-Green Canary Deployment", "Set up automated traffic rerouting on error spike", "DevOps", "High", 6, today.plusDays(5), 130}, // 2.1h ago -> Attention Required
                {"Build Audit Log Streaming Pipeline", "Stream CDC changes from PostgreSQL to Elasticsearch", "Python", "High", 5, today.plusDays(7), 125}, // 2.0h ago -> Attention Required
                {"Penetration Testing of Internal APIs", "Perform automated fuzzing against authenticated endpoints", "Testing", "High", 4, today.plusDays(6), 122}, // 2.0h ago -> Attention Required
                {"Container Resource Limit Tuning", "Prevent OOM kills by establishing strict cgroup limits", "Docker", "High", 3, today.plusDays(5), 75}, // 1.25h ago -> Aging
                {"Refactor JWT Claims Extraction Interceptor", "Eliminate redundant database lookups on authenticated calls", "Java", "High", 4, today.plusDays(6), 70}, // 1.1h ago -> Aging
                {"Design Responsive Tablet Navigation", "Create optimized touch-friendly sidecar layout", "UI/UX", "High", 4, today.plusDays(7), 65}, // 1.0h ago -> Aging
                {"Automate Smoke Test Suite on PR Merge", "Run Cypress end-to-end suite against ephemeral staging", "Testing", "High", 3, today.plusDays(8), 30}, // 30m ago -> Normal
                {"Implement Elastic APM Tracing on Gateway", "Trace cross-service span IDs for distributed latency", "Cloud", "High", 4, today.plusDays(9), 20}, // 20m ago -> Normal

                // Medium (12 tasks with distinct aging)
                {"Optimize Analytical SQL Aggregation Query", "Add covering indexes on billing and invoice tables", "SQL", "Medium", 3, today.plusDays(8), 3100}, // 51h ago -> Critical Aging
                {"Export Dispatch History to Structured CSV", "Generate streaming multi-chunk CSV without memory spike", "Java", "Medium", 4, today.plusDays(9), 2950}, // 49h ago -> Critical Aging
                {"Refactor Employee Capacity Telemetry Pill", "Update real-time utilization indicators with SVG sparklines", "React js", "Medium", 3, today.plusDays(10), 2900}, // 48h ago -> Critical Aging
                {"Implement User Session Invalidation on Logout", "Flush Redis token blacklist on explicit logout", "Spring Boot", "Medium", 3, today.plusDays(7), 1700}, // 28h ago -> Attention Required
                {"Implement Automated Backup Verification", "Verify weekly S3 database dump integrity via restore script", "DevOps", "Medium", 4, today.plusDays(11), 1600}, // 26h ago -> Attention Required
                {"Build Dark Mode Contrast Adjustments", "Ensure WCAG AAA compliant contrast on telemetry values", "HTML/CSS", "Medium", 2, today.plusDays(10), 1500}, // 25h ago -> Attention Required
                {"Normalize Logging Format to Structured JSON", "Adopt ECS compliant JSON fields across all backend microservices", "Java", "Medium", 3, today.plusDays(9), 1450}, // 24h ago -> Attention Required
                {"Create Unit Test Mock Harness for Reports", "Mock out PDF canvas renderer for CI regression tests", "Testing", "Medium", 3, today.plusDays(12), 850}, // 14h ago -> Aging
                {"Build Health Check Probe for Kafka Consumers", "Expose readiness metrics for lagging consumer partitions", "Python", "Medium", 4, today.plusDays(11), 800}, // 13h ago -> Aging
                {"Design Microservice Error Boundary Dialog", "Provide actionable retry controls when downstream API fails", "UI/UX", "Medium", 3, today.plusDays(14), 750}, // 12.5h ago -> Aging
                {"Configure AWS CloudWatch Metric Alarms", "Trigger PagerDuty webhook when error rate exceeds 1%", "AWS", "Medium", 3, today.plusDays(13), 200}, // 3.3h ago -> Normal
                {"Document OpenAPI Schema for Webhooks", "Generate Swagger UI spec for outbound webhook events", "Spring Boot", "Medium", 2, today.plusDays(14), 90}, // 1.5h ago -> Normal

                // Low (6 tasks with distinct aging)
                {"Archive Inactive Historical Tasks from 2025", "Move 50,000 completed 2025 tasks to cold table storage", "SQL", "Low", 3, today.plusDays(18), 5900}, // 98h ago -> Critical Aging
                {"Update README Developer Setup Guide", "Document prerequisite Adoptium JDK 17 and Docker compose steps", "Testing", "Low", 2, today.plusDays(20), 4500}, // 75h ago -> Attention Required
                {"Clean Up Unused SCSS Utility Classes", "Purge redundant flexbox and margin helper declarations", "HTML/CSS", "Low", 2, today.plusDays(19), 2500}, // 41h ago -> Aging
                {"Refactor License Header Comments", "Ensure Apache 2.0 attribution on newly introduced classes", "Java", "Low", 1, today.plusDays(21), 1200}, // 20h ago -> Normal
                {"Benchmark Jackson JSON Serialization Speed", "Compare ObjectMapper performance with Afterburner module", "Java", "Low", 2, today.plusDays(22), 600}, // 10h ago -> Normal
                {"Update Third-Party Maven Dependencies", "Bump minor patch versions of non-critical test libraries", "Spring Boot", "Low", 2, today.plusDays(24), 180} // 3h ago -> Normal
        };

        for (Object[] def : pendingDefs) {
            String title = (String) def[0];
            String desc = (String) def[1];
            String skill = (String) def[2];
            String prio = (String) def[3];
            int dur = (int) def[4];
            LocalDate dl = (LocalDate) def[5];
            int minsAgo = (int) def[6];

            TaskItem t = new TaskItem();
            t.setTitle(title);
            t.setDescription(desc);
            t.setRequiredSkill(skill);
            t.setPriority(prio);
            t.setDurationHours(dur);
            t.setRemainingDurationHours(dur);
            t.setProgressPercentage(0);
            t.setDeadline(dl.toString());
            t.setStatus("Pending");
            t.setCreatedAt(now.minusMinutes(minsAgo));
            tasksToSave.add(t);
        }

        // -------------------------------------------------------------
        // B. 40 ASSIGNED TASKS (Assigned to available personnel)
        // -------------------------------------------------------------
        Object[][] assignedDefs = new Object[][]{
                // Title, Desc, Skill, Priority, Dur, DaysAhead
                {"Build Rate Limiter for Public Endpoints", "Token bucket limiter with Redis backing", "Java", "High", 4, 6},
                {"Implement Single Sign-On via SAML 2.0", "Enterprise identity provider integration", "Security", "Critical", 6, 4},
                {"Create Incident Response Action Panel", "Emergency override button and modal", "React js", "High", 3, 5},
                {"Tune PostgreSQL Autovacuum Settings", "Prevent table bloat on high-throughput audit log", "SQL", "Medium", 3, 8},
                {"Configure Prometheus Alertmanager Rules", "Cluster-wide alerts for high CPU and disk", "DevOps", "High", 4, 7},
                {"Implement Automated Database Migration Script", "Liquibase change sets for multi-tenant schema", "Spring Boot", "Medium", 4, 9},
                {"Build Mobile Task Inspection View", "Responsive view optimized for on-call engineers", "UI/UX", "Medium", 3, 10},
                {"Implement S3 Presigned URL File Upload", "Direct client upload for large diagnostic logs", "Cloud", "High", 4, 8},
                {"Refactor SSE Event Serializer", "Zero-copy byte buffer broadcast for live telemetry", "Java", "Critical", 5, 3},
                {"Automate Chaos Engineering Kill Scenarios", "Test resilience when secondary database dies", "Testing", "High", 5, 7},

                {"Implement CSRF Defense for Manager Portal", "Strict SameSite cookie and token verification", "Security", "High", 4, 6},
                {"Build Real-time Dispatcher Audio Cues", "Accessible subtle audio ping on assignment", "React js", "Low", 2, 14},
                {"Set Up Kubernetes HPA for Worker Pods", "Horizontal pod autoscaler based on task backlog", "Kubernetes", "Critical", 5, 4},
                {"Design Multi-Factor Authentication Flow", "TOTP authenticator app enrollment UI", "UI/UX", "High", 4, 7},
                {"Automate Docker Image Scanning in CI", "Block images with high/critical vulnerabilities", "Docker", "High", 3, 6},
                {"Implement Elastic Query Index Templates", "Dynamic field mapping for application logs", "Python", "Medium", 4, 9},
                {"Build Task Preemption Recovery Worker", "Background scanner for paused tasks ready to resume", "Java", "High", 4, 6},
                {"Refactor Workload Heuristic Tie-Breaker", "Sub-score tie-breaker when candidates have equal load", "Spring Boot", "Medium", 3, 8},
                {"Implement Database Connection Pool Metrics", "HikariCP active/idle connection telemetry", "SQL", "Low", 2, 12},
                {"Design Workforce Skill Matrix Visualizer", "Interactive radar chart for team capability", "React js", "Medium", 3, 9},

                {"Build Disaster Recovery Failover Playbook", "Automated script for secondary region switch", "Cloud", "Critical", 6, 5},
                {"Configure AWS WAF Rate Based Rules", "Block scrapers and brute-force login attempts", "AWS", "High", 4, 7},
                {"Implement API Versioning Header Interceptor", "Route requests based on API-Version header", "Java", "Medium", 3, 10},
                {"Refactor Task Detail Drawer Animation", "Hardware-accelerated slide-over transition", "HTML/CSS", "Low", 2, 14},
                {"Automate Integration Test Database Spun-up", "Testcontainers integration for clean test DBs", "Testing", "High", 4, 8},
                {"Implement Kafka Dead Letter Queue Consumer", "Reprocess malformed scheduling messages", "Python", "High", 5, 7},
                {"Build Real-time System Load Gauge Widget", "Live gauge showing active vs total workforce capacity", "React js", "Medium", 3, 9},
                {"Configure Redis Sentinel High Availability", "Automatic master election for task cache", "DevOps", "Critical", 5, 4},
                {"Design Clean Export Modal for PDF Reports", "Option selector for report sections and styling", "UI/UX", "Medium", 3, 11},
                {"Implement Employee Incapacity Rebalancer", "Auto-recommend replacement when worker reports sick", "Spring Boot", "High", 4, 6},

                {"Optimize Heavy JSON Response Payloads", "GZIP compression and selective field projection", "Java", "Medium", 3, 10},
                {"Implement Webhook Signature HMAC Generator", "Sign outgoing dispatch notifications with SHA256", "Security", "High", 4, 8},
                {"Build Task Aging Escalation Monitor", "Highlight tasks exceeding priority SLA thresholds", "React js", "Critical", 4, 3},
                {"Configure Cloudflare Edge Cache Purging", "Automate CDN cache flush on task board updates", "Cloud", "Low", 2, 15},
                {"Automate End-to-End Cypress User Journey", "Simulate complete task create-assign-complete cycle", "Testing", "High", 4, 7},
                {"Implement Database Read Replica Routing", "Route read-only report queries to replica DB", "SQL", "High", 4, 6},
                {"Build Preemption Event Timeline Component", "Visual chronological timeline of task pauses", "React js", "Medium", 3, 9},
                {"Configure Pod Disruption Budgets in K8s", "Guarantee minimum 2 replicas during node drains", "Kubernetes", "High", 4, 8},
                {"Implement Dynamic Task Duration Estimator", "Estimate duration based on past similar tasks", "Python", "Medium", 4, 11},
                {"Refactor Navigation Bar Responsive Menu", "Accessible keyboard-navigable command palette", "HTML/CSS", "Low", 2, 16}
        };

        int empIdx = 0;
        for (Object[] def : assignedDefs) {
            String title = (String) def[0];
            String desc = (String) def[1];
            String skill = (String) def[2];
            String prio = (String) def[3];
            int dur = (int) def[4];
            int daysAhead = (int) def[5];

            // Find matching employee
            Employee assignee = findMatchingEmployee(skill, employees, empIdx++);
            int empId = assignee.getId();
            String empName = assignee.getName();

            TaskItem t = new TaskItem();
            t.setTitle(title);
            t.setDescription(desc);
            t.setRequiredSkill(skill);
            t.setPriority(prio);
            t.setDurationHours(dur);
            t.setRemainingDurationHours(dur);
            t.setProgressPercentage(0);
            t.setDeadline(today.plusDays(daysAhead).toString());
            t.setStatus("Assigned");
            t.setAssignedEmployeeId(empId);
            t.setAssignedEmployeeName(empName);
            t.setCreatedAt(now.minusHours(12 + (empIdx % 48)));
            tasksToSave.add(t);

            // Log Assignment
            Assignment a = new Assignment();
            a.setTaskTitle(title);
            a.setTaskId(0); // resolved on save
            a.setEmployeeId(empId);
            a.setEmployeeName(empName);
            a.setAssignmentTime(now.minusHours(4 + (empIdx % 24)));
            a.setAlgorithm("Weighted Multi-Criteria Heuristic");
            a.setWorkloadBefore(assignee.getWorkloadHours());
            a.setWorkloadAfter(assignee.getWorkloadHours() + dur);
            a.setOutcome("SUCCESS");
            a.setReason(String.format("Optimal match for [%s] with suitability score %d.0/100", skill, 82 + (empIdx % 15)));
            historyToSave.add(a);
        }

        // -------------------------------------------------------------
        // C. 18 IN PROGRESS TASKS (Active ongoing work)
        // -------------------------------------------------------------
        Object[][] inProgressDefs = new Object[][]{
                {"Build Real-time WebSocket Gateway", "Full duplex socket connection for instant dispatch", "Java", "Critical", 6, 2, 60},
                {"Refactor CSS Variables for Editorial Theme", "Consolidate palette to warm neutrals and electric green", "HTML/CSS", "Medium", 4, 3, 50},
                {"Implement OAuth2 Token Revocation Endpoint", "RFC 7009 token revocation support", "Security", "High", 5, 2, 40},
                {"Optimize Multi-Row SQL Insert Batching", "Rewrite single inserts into unnest array bulk insert", "SQL", "High", 4, 3, 75},
                {"Build React Capacity Utilization Heatmap", "SVG based employee capacity density chart", "React js", "High", 5, 2, 50},
                {"Harden Dockerfile Layer Caching", "Order package manager and build steps for fast rebuilds", "Docker", "Medium", 3, 4, 33},
                {"Implement Distributed Lock with Redisson", "Ensure single executor for scheduled cron tasks", "Spring Boot", "High", 5, 3, 60},
                {"Configure AWS CloudTrail Security Monitoring", "Stream administrative API calls to SIEM cluster", "AWS", "Critical", 6, 2, 45},
                {"Build Custom PDF Document Generator", "Low-level binary PDF generation without external deps", "Java", "High", 6, 2, 70},
                {"Implement Automated Regression Test Runner", "Run parallel test shards on GitHub Actions runners", "Testing", "Medium", 4, 4, 25},
                {"Design Accessible Form Control Error States", "Inline validation with ARIA live region support", "UI/UX", "Medium", 3, 5, 33},
                {"Implement Kafka Partition Rebalancing Guard", "Graceful shutdown to avoid stop-the-world partition revoke", "Python", "High", 5, 3, 50},
                {"Tune Garbage Collector for Low Latency", "Switch to ZGC with max pause target under 5ms", "Java", "Critical", 6, 2, 50},
                {"Configure Istio Service Mesh Mutual TLS", "Enforce STRICT mTLS across all pod communications", "Kubernetes", "High", 5, 3, 40},
                {"Build Task Reassignment Audit Component", "Track manual vs automated dispatch adjustments", "React js", "Medium", 4, 4, 50},
                {"Implement Database Query Timeout Interceptor", "Cancel queries running longer than 10 seconds", "SQL", "High", 3, 3, 66},
                {"Build Incident Severity Matrix Dialog", "Operational guide for classifying P0 vs P1 outages", "UI/UX", "Low", 2, 6, 50},
                {"Implement Health Check Endpoint for SRE", "Expose DB, cache, and disk thresholds on /actuator", "Spring Boot", "Medium", 3, 4, 33}
        };

        for (Object[] def : inProgressDefs) {
            String title = (String) def[0];
            String desc = (String) def[1];
            String skill = (String) def[2];
            String prio = (String) def[3];
            int dur = (int) def[4];
            int daysAhead = (int) def[5];
            int progress = (int) def[6];

            Employee assignee = findMatchingEmployee(skill, employees, empIdx++);
            int empId = assignee.getId();
            String empName = assignee.getName();

            int remHours = Math.max(1, Math.round(dur * (1.0f - (progress / 100.0f))));

            TaskItem t = new TaskItem();
            t.setTitle(title);
            t.setDescription(desc);
            t.setRequiredSkill(skill);
            t.setPriority(prio);
            t.setDurationHours(dur);
            t.setRemainingDurationHours(remHours);
            t.setProgressPercentage(progress);
            t.setDeadline(today.plusDays(daysAhead).toString());
            t.setStatus("In Progress");
            t.setAssignedEmployeeId(empId);
            t.setAssignedEmployeeName(empName);
            t.setCreatedAt(now.minusDays(2));
            t.setStartedAt(now.minusHours(6 + (empIdx % 20)));
            tasksToSave.add(t);

            Assignment a = new Assignment();
            a.setTaskTitle(title);
            a.setTaskId(0);
            a.setEmployeeId(empId);
            a.setEmployeeName(empName);
            a.setAssignmentTime(now.minusDays(1));
            a.setAlgorithm("Weighted Multi-Criteria Heuristic");
            a.setWorkloadBefore(assignee.getWorkloadHours());
            a.setWorkloadAfter(assignee.getWorkloadHours() + dur);
            a.setOutcome("SUCCESS");
            a.setReason(String.format("High skill proficiency match for [%s]. Work in progress.", skill));
            historyToSave.add(a);
        }

        // -------------------------------------------------------------
        // D. 7 PAUSED TASKS (Preempted by Higher Priority Tasks)
        // -------------------------------------------------------------
        Object[][] pausedDefs = new Object[][]{
                {"Refactor Legacy Billing SQL Queries", "Legacy subqueries replaced by CTEs", "SQL", "Medium", 6, 5, 40, "Preempted by P0 Urgent Production Outage Fix"},
                {"Implement Non-Critical UI Tooltips", "Hover tooltips for telemetry headers", "HTML/CSS", "Low", 3, 8, 33, "Preempted by P0 Ingress TLS Certificate Renewal"},
                {"Clean Up Deprecated Test Helper Utilities", "Remove obsolete mock annotations", "Testing", "Low", 4, 9, 25, "Preempted by P0 Redis Deadlock in Session Broker"},
                {"Refactor Component Storybook Documentation", "Document visual components in Storybook", "React js", "Medium", 5, 6, 50, "Preempted by Migrate OAuth2 Authorization Server"},
                {"Update Maven Build Plugin Versions", "Upgrade compiler plugin to 3.11", "Java", "Low", 3, 10, 33, "Preempted by Harden Kubernetes Ingress Network Policies"},
                {"Archive Quarterly Audit Logs to Glacier", "Lifecycle policy for old JSON log files", "Cloud", "Medium", 4, 7, 50, "Preempted by Tune Garbage Collector for Low Latency"},
                {"Design Offline Network Status Notification", "Toast notification when browser goes offline", "UI/UX", "Medium", 4, 8, 25, "Preempted by Set Up Kubernetes HPA for Worker Pods"}
        };

        List<PreemptionRecord> preemptionsToSave = new ArrayList<>();

        for (Object[] def : pausedDefs) {
            String title = (String) def[0];
            String desc = (String) def[1];
            String skill = (String) def[2];
            String prio = (String) def[3];
            int dur = (int) def[4];
            int daysAhead = (int) def[5];
            int progress = (int) def[6];
            String preemptionMsg = (String) def[7];

            Employee assignee = findMatchingEmployee(skill, employees, empIdx++);
            int empId = assignee.getId();
            String empName = assignee.getName();

            int remHours = Math.max(1, Math.round(dur * (1.0f - (progress / 100.0f))));

            TaskItem t = new TaskItem();
            t.setTitle(title);
            t.setDescription(desc);
            t.setRequiredSkill(skill);
            t.setPriority(prio);
            t.setDurationHours(dur);
            t.setRemainingDurationHours(remHours);
            t.setProgressPercentage(progress);
            t.setDeadline(today.plusDays(daysAhead).toString());
            t.setStatus("Paused");
            t.setAssignedEmployeeId(empId);
            t.setAssignedEmployeeName(empName);
            t.setCreatedAt(now.minusDays(3));
            t.setStartedAt(now.minusDays(2));
            t.setPausedAt(now.minusHours(4));
            t.setPreemptionMessage(preemptionMsg);
            t.setPreemptionCount(1);
            tasksToSave.add(t);

            // Preemption Record
            PreemptionRecord pr = new PreemptionRecord();
            pr.setPreemptingTaskId(1);
            pr.setPreemptingTaskTitle(preemptionMsg.replace("Preempted by ", ""));
            pr.setPreemptingTaskPriority("Critical");
            pr.setPreemptedTaskId(0); // resolved on save
            pr.setPreemptedTaskTitle(title);
            pr.setPreemptedTaskPriority(prio);
            pr.setEmployeeId(empId);
            pr.setEmployeeName(empName);
            pr.setSavedRemainingHours(remHours);
            pr.setSavedProgressPercentage(progress);
            pr.setStatus("PAUSED");
            pr.setMessage("Preempted by higher-priority work. State saved automatically.");
            pr.setPreemptedAt(now.minusHours(4));
            preemptionsToSave.add(pr);

            // Assignment history log
            Assignment a = new Assignment();
            a.setTaskTitle(title);
            a.setTaskId(0);
            a.setEmployeeId(empId);
            a.setEmployeeName(empName);
            a.setAssignmentTime(now.minusDays(2));
            a.setAlgorithm("Preemptive Scheduler");
            a.setWorkloadBefore(assignee.getWorkloadHours());
            a.setWorkloadAfter(assignee.getWorkloadHours() + remHours);
            a.setOutcome("PREEMPTED");
            a.setReason(preemptionMsg);
            historyToSave.add(a);
        }

        // -------------------------------------------------------------
        // E. 15 COMPLETED HISTORICAL TASKS (Do NOT count towards active 100!)
        // -------------------------------------------------------------
        Object[][] completedDefs = new Object[][]{
                {"Setup Spring Security with JWT", "Initial security configuration", "Java", "High", 4, now.minusDays(8)},
                {"Design Core Dispatcher Database Schema", "Tables for employees, tasks, and history", "SQL", "High", 5, now.minusDays(9)},
                {"Create Initial Operations Console Header", "Branding, role switcher, and live telemetry", "React js", "Medium", 3, now.minusDays(7)},
                {"Configure Maven POM for Adoptium JDK 17", "Resolved toolchain compiler incompatibility", "Java", "Critical", 2, now.minusDays(10)},
                {"Implement Heuristic Formula Normalized Scoring", "Multi-criteria weighted suitability engine", "Java", "High", 6, now.minusDays(6)},
                {"Add Deadline Feasibility Hard Constraint", "Prevent scheduling tasks past deadline", "Java", "High", 4, now.minusDays(5)},
                {"Build SSE Stream Broadcast Service", "Server-sent events for instant UI reactivity", "Spring Boot", "High", 4, now.minusDays(5)},
                {"Implement Workload Tie-Breaking Logic", "Select candidate with lowest active workload", "Java", "Medium", 3, now.minusDays(4)},
                {"Create Candidate Rejection Explanation Modal", "Display constraint failure diagnostics", "React js", "Medium", 4, now.minusDays(4)},
                {"Implement Priority Preemption Auto-Resumption", "Preemption listener and auto-resume trigger", "Java", "Critical", 5, now.minusDays(3)},
                {"Build Emergency Incident Logging Endpoint", "API for personnel incapacity reporting", "Spring Boot", "High", 4, now.minusDays(3)},
                {"Design Operations Console Editorial Color Palette", "Midnight charcoal and electric green palette", "HTML/CSS", "Medium", 3, now.minusDays(2)},
                {"Implement Dynamic Heuristic Weight Sliders", "Real-time slider configuration with 100% check", "React js", "Medium", 4, now.minusDays(2)},
                {"Build Pure-Java PDF Dispatch Report Generator", "Native binary PDF without external PDFBOX", "Java", "High", 6, now.minusDays(1)},
                {"Automate CSV Bulk Import with Immediate Run", "Auto-heal past deadlines and auto-trigger engine", "Java", "High", 4, now.minusHours(10)}
        };

        for (Object[] def : completedDefs) {
            String title = (String) def[0];
            String desc = (String) def[1];
            String skill = (String) def[2];
            String prio = (String) def[3];
            int dur = (int) def[4];
            LocalDateTime compTime = (LocalDateTime) def[5];

            Employee assignee = findMatchingEmployee(skill, employees, empIdx++);
            int empId = assignee.getId();
            String empName = assignee.getName();

            TaskItem t = new TaskItem();
            t.setTitle(title);
            t.setDescription(desc);
            t.setRequiredSkill(skill);
            t.setPriority(prio);
            t.setDurationHours(dur);
            t.setRemainingDurationHours(0);
            t.setProgressPercentage(100);
            t.setDeadline(compTime.toLocalDate().plusDays(2).toString());
            t.setStatus("Completed");
            t.setAssignedEmployeeId(empId);
            t.setAssignedEmployeeName(empName);
            t.setCreatedAt(compTime.minusDays(2));
            t.setStartedAt(compTime.minusDays(1));
            t.setCompletedAt(compTime);
            t.setCompletionNotes("Delivered ahead of deadline. Code reviewed and passed all CI/CD integration tests.");
            tasksToSave.add(t);

            Assignment a = new Assignment();
            a.setTaskTitle(title);
            a.setTaskId(0);
            a.setEmployeeId(empId);
            a.setEmployeeName(empName);
            a.setAssignmentTime(compTime.minusDays(1));
            a.setAlgorithm("Weighted Multi-Criteria Heuristic");
            a.setWorkloadBefore(assignee.getWorkloadHours());
            a.setWorkloadAfter(assignee.getWorkloadHours() + dur);
            a.setOutcome("SUCCESS");
            a.setReason("Task completed successfully.");
            historyToSave.add(a);
        }

        // Save all tasks in batch
        List<TaskItem> savedTasks = taskRepository.saveAll(tasksToSave);

        // Update task IDs in assignment history
        for (int i = 0; i < Math.min(savedTasks.size(), historyToSave.size()); i++) {
            historyToSave.get(i).setTaskId(savedTasks.get(i).getId());
            historyToSave.get(i).setTask(savedTasks.get(i));
        }
        assignmentRepository.saveAll(historyToSave);

        // Update preemption records
        for (int i = 0; i < preemptionsToSave.size(); i++) {
            int taskIdx = 35 + 40 + 18 + i; // index into savedTasks
            if (taskIdx < savedTasks.size()) {
                preemptionsToSave.get(i).setPreemptedTaskId(savedTasks.get(taskIdx).getId());
            }
        }
        preemptionRepository.saveAll(preemptionsToSave);

        // -------------------------------------------------------------
        // F. Realistic Emergency Incidents (for Reports & Emergency Center)
        // -------------------------------------------------------------
        emergencyRepository.deleteAll();
        EmergencyReport er1 = new EmergencyReport(employees.get(0).getId(), "Medical Leave", "Unplanned hospitalization. Reassignment required for active workload.");
        er1.setEmployeeName(employees.get(0).getName());
        er1.setStatus("OPEN");
        er1.setExpectedUnavailability("24h");
        emergencyRepository.save(er1);

        EmergencyReport er2 = new EmergencyReport(employees.get(2).getId(), "Family Emergency", "Temporary compassionate leave. Returning next week.");
        er2.setEmployeeName(employees.get(2).getName());
        er2.setStatus("OPEN");
        er2.setExpectedUnavailability("16h");
        emergencyRepository.save(er2);

        EmergencyReport er3 = new EmergencyReport(employees.get(4).getId(), "Hardware Failure", "Workstation motherboard failure. Reassigned critical ticket.");
        er3.setEmployeeName(employees.get(4).getName());
        er3.setStatus("RESOLVED");
        er3.setExpectedUnavailability("8h");
        emergencyRepository.save(er3);

        EmergencyReport er4 = new EmergencyReport(employees.get(5).getId(), "Network Outage", "Local ISP fiber cut. Reassignment completed automatically.");
        er4.setEmployeeName(employees.get(5).getName());
        er4.setStatus("RESOLVED");
        er4.setExpectedUnavailability("6h");
        emergencyRepository.save(er4);
    }

    private Employee findMatchingEmployee(String skill, List<Employee> employees, int seed) {
        String sLower = skill.trim().toLowerCase();
        List<Employee> matching = new ArrayList<>();
        for (Employee e : employees) {
            if (!e.isAvailable()) continue;
            for (String sk : e.getSkills()) {
                if (sk.equalsIgnoreCase(sLower) || sk.toLowerCase().contains(sLower) || sLower.contains(sk.toLowerCase())) {
                    matching.add(e);
                    break;
                }
            }
        }
        if (matching.isEmpty()) {
            // Fallback to any available employee
            List<Employee> available = employees.stream().filter(Employee::isAvailable).toList();
            if (!available.isEmpty()) {
                return available.get(Math.abs(seed) % available.size());
            }
            return employees.get(Math.abs(seed) % employees.size());
        }
        return matching.get(Math.abs(seed) % matching.size());
    }

    public void recalculateAllEmployeeWorkloads() {
        List<Employee> employees = employeeRepository.findAll();
        List<TaskItem> allTasks = taskRepository.findAll();

        Map<Integer, Integer> loadMap = new HashMap<>();
        for (Employee e : employees) {
            loadMap.put(e.getId(), 0);
        }

        for (TaskItem t : allTasks) {
            if (t.getAssignedEmployeeId() != null) {
                String st = t.getStatus();
                if ("Assigned".equalsIgnoreCase(st) || "In Progress".equalsIgnoreCase(st) || "Paused".equalsIgnoreCase(st)) {
                    int hours = (t.getRemainingDurationHours() > 0)
                            ? t.getRemainingDurationHours()
                            : t.getDurationHours();

                    loadMap.put(t.getAssignedEmployeeId(),
                            loadMap.getOrDefault(t.getAssignedEmployeeId(), 0) + hours);
                }
            }
        }

        for (Employee e : employees) {
            int calculatedLoad = loadMap.getOrDefault(e.getId(), 0);
            e.setWorkloadHours(calculatedLoad);
            employeeRepository.save(e);
        }
    }
}
