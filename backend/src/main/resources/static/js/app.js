/**
 * TaskFlow - Intelligent Task Assignment & Scheduling Engine
 * Complete Application Logic, Authentication, Heuristic Workflows, & Real-Time Sync
 */
"use strict";

if (!String.prototype.equalsIgnoreCase) {
  String.prototype.equalsIgnoreCase = function(other) {
    if (other === null || other === undefined) return false;
    return this.toLowerCase() === String(other).toLowerCase();
  };
}

const API_BASE = (() => {
  if (typeof window !== "undefined" && window.location && window.location.protocol.startsWith("http")) {
    const port = window.location.port;
    // When served via static dev servers (e.g. VS Code Live Server 5500), target backend port 8080
    if (port && !["8080", "8081", "8082"].includes(port)) {
      return "http://localhost:8080/api";
    }
    // When served directly by Spring Boot (on 8080, 8081, etc.), use the same origin
    return `${window.location.origin}/api`;
  }
  return "http://localhost:8080/api";
})();

// --- Application State ---
const state = {
  currentUser: null,       // { id, username, role, employeeId, employeeName, authHeader }
  activePage: "manager-dashboard",
  employees: [],
  tasks: [],
  assignmentsHistory: [],
  emergencies: [],
  notifications: [],
  schedulingStatus: null,
  preemptions: [],
  preemptedQueue: [],
  preemptedCountdownInterval: null,
  selectedPreemptedTaskId: null,
  sseSource: null,
  importType: "employees", // "employees" or "tasks"
  selectedImportFile: null,
  reassignSelectedTaskId: null,
  reassignSelectedEmpId: null,
  lastAssignmentResults: [],
  config: {
    skillWeight: 0.40,
    workloadWeight: 0.30,
    availabilityWeight: 0.20,
    reliabilityWeight: 0.10,
    preemptionTimeoutMinutes: 30,
    lastUpdatedAt: null,
    lastUpdatedBy: null
  }
};

// --- DOM Helpers ---
const $ = (id) => document.getElementById(id);
const $$ = (sel) => document.querySelectorAll(sel);

function openModal(id) {
  const el = $(id);
  if (el) el.classList.add("active");
}

function closeModal(id) {
  const el = $(id);
  if (el) el.classList.remove("active");
}
window.openModal = openModal;
window.closeModal = closeModal;

function escapeHTML(str) {
  if (str === null || str === undefined) return "";
  return String(str)
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;");
}

function formatDate(isoStr) {
  if (!isoStr) return "N/A";
  try {
    const d = new Date(isoStr);
    if (isNaN(d.getTime())) return escapeHTML(isoStr);
    return d.toLocaleDateString("en-IN", { day: "2-digit", month: "short", year: "numeric", hour: "2-digit", minute: "2-digit" });
  } catch (e) {
    return escapeHTML(isoStr);
  }
}

// --- API Request Wrapper ---
async function apiRequest(path, options = {}) {
  const headers = {
    "Content-Type": "application/json",
    ...(options.headers || {})
  };

  if (state.currentUser && state.currentUser.authHeader) {
    headers["Authorization"] = state.currentUser.authHeader;
  } else if (!headers["Authorization"]) {
    headers["Authorization"] = "Basic " + btoa("manager:manager123");
  }

  // If body is FormData, delete Content-Type to allow browser multipart boundary
  if (options.body instanceof FormData) {
    delete headers["Content-Type"];
  }

  const response = await fetch(`${API_BASE}${path}`, {
    ...options,
    headers
  });

  if (!response.ok) {
    let msg = "";
    try {
      const errJson = await response.json();
      msg = errJson.message || errJson.error || JSON.stringify(errJson);
    } catch (e) {
      msg = await response.text().catch(() => "");
    }
    throw new Error(msg || `Request failed with status ${response.status}`);
  }

  if (response.status === 204) return null;
  const text = await response.text();
  return text ? JSON.parse(text) : null;
}

// --- Toast Notifications (Clean, Non-Overlapping) ---
function showToast(message, type = "info") {
  const container = $("toast-container");
  if (!container) return;

  // Keep notification stack minimal (max 1 active summary/status toast or at most 2)
  while (container.children.length >= 1) {
    container.removeChild(container.firstChild);
  }

  const toast = document.createElement("div");
  toast.className = `toast-msg ${type}`;
  
  let icon = "🔔";
  if (type === "success") icon = "✅";
  if (type === "error") icon = "❌";
  if (type === "warning") icon = "⚠️";
  if (type === "info") icon = "ℹ️";

  const formattedMsg = escapeHTML(message).replace(/\n/g, "<br>");
  toast.innerHTML = `<span style="font-size:16px;">${icon}</span><span style="flex:1; line-height:1.45;">${formattedMsg}</span>`;
  container.appendChild(toast);

  setTimeout(() => {
    toast.style.opacity = "0";
    toast.style.transform = "translateY(10px)";
    setTimeout(() => {
      if (toast.parentNode) toast.remove();
    }, 300);
  }, 4500);
}

// --- Real-Time Server-Sent Events (SSE) ---
function initRealtimeStream() {
  if (state.sseSource) {
    state.sseSource.close();
  }

  try {
    state.sseSource = new EventSource(`${API_BASE}/stream`);

    state.sseSource.onopen = () => {
      const liveStatus = $("sse-live-status");
      if (liveStatus) liveStatus.textContent = "Live Synchronized";
    };

    state.sseSource.addEventListener("CONNECTED", (e) => {
      console.log("SSE connected:", e.data);
    });

    state.sseSource.addEventListener("NOTIFICATION", (e) => {
      try {
        const notif = JSON.parse(e.data);
        loadNotifications();
        loadDashboardData(false);

        // Suppress toast spam during automatic assignment runs or routine batch alerts
        if (state.suppressAssignmentSseToast) return;
        const msg = notif.message || "";
        if (msg.startsWith("Automatic assignment") || notif.type === "ALERT") return;

        // Only pop toast for urgent events (EMERGENCY / PREEMPTION) or messages addressed to this specific employee
        const isUrgent = notif.type === "EMERGENCY" || notif.type === "PREEMPTION";
        const isForMe = notif.employeeId && state.currentUser && state.currentUser.employeeId === notif.employeeId;

        if (isUrgent || isForMe) {
          showToast(msg, notif.type === "EMERGENCY" ? "error" : "info");
        }
      } catch (err) {
        console.error("Error parsing notification event", err);
      }
    });

    // Handle generic events with 250ms debouncing to prevent duplicate refreshes
    const broadcastEvents = [
      "TASK_CREATED", "TASK_UPDATED", "TASK_COMPLETED", "TASK_DELETED", "TASK_REASSIGNED",
      "TASK_PREEMPTED", "TASK_RESUMED", "TASK_PAUSED", "TASK_STARTED", "PREEMPTION_REASSIGNMENT_FAILED",
      "EMPLOYEE_ADDED", "EMPLOYEE_UPDATED", "EMPLOYEE_DELETED",
      "ASSIGNMENTS_RUN", "ASSIGNMENT_CONFLICT", "EMERGENCY_REPORTED", "EMERGENCY_UPDATED", "IMPORT_COMPLETE", "CONFIG_UPDATED",
      "AGING_UPDATED"
    ];

    state.sseSource.addEventListener("ASSIGNMENT_CONFLICT", (e) => {
      try {
        const payload = JSON.parse(e.data);
        showToast(payload.message || "Employee availability changed during assignment. The scheduling engine is retrying with updated employee data.", "warning");
      } catch (err) {}
    });

    broadcastEvents.forEach(evtName => {
      state.sseSource.addEventListener(evtName, () => {
        const liveStatus = $("sse-live-status");
        if (liveStatus) liveStatus.textContent = "Live Synchronized";
        scheduleReloadData();
      });
    });

    state.sseSource.addEventListener("TASK_PREEMPTED", (e) => {
      try {
        const payload = JSON.parse(e.data);
        const msg = payload.message || "High-priority task assigned. Lower-priority task paused.";
        showToast("⚡ Preemption: " + msg, "warning");
        const banner = $("preemption-alert-banner");
        if (banner) {
          const bannerMsg = $("preemption-banner-message");
          if (bannerMsg) bannerMsg.textContent = msg;
          banner.style.display = "flex";
        }
      } catch (err) {}
    });

    state.sseSource.onerror = () => {
      const liveStatus = $("sse-live-status");
      if (liveStatus) liveStatus.textContent = "Reconnecting...";
    };
  } catch (err) {
    console.warn("SSE initialization warning:", err);
  }
}

// --- Authentication & Session Management ---
async function loginUser(username, password) {
  try {
    const data = await apiRequest("/auth/login", {
      method: "POST",
      body: JSON.stringify({ username, password })
    });

    state.currentUser = data;
    localStorage.setItem("taskflow_auth", JSON.stringify(data));

    $("login-overlay").style.display = "none";
    $("login-error").style.display = "none";

    applyUserSession();
    showToast(`Welcome back, ${data.employeeName || data.username}!`, "success");
    await loadAllData();
  } catch (err) {
    const errBox = $("login-error");
    errBox.textContent = err.message || "Invalid credentials.";
    errBox.style.display = "block";
  }
}

function logoutUser() {
  state.currentUser = null;
  localStorage.removeItem("taskflow_auth");
  $("login-overlay").style.display = "flex";
  $("login-username").value = "";
  $("login-password").value = "";
  $("login-error").style.display = "none";
  showToast("Logged out successfully.", "info");
}

function applyUserSession() {
  if (!state.currentUser) return;

  const isManager = state.currentUser.role === "MANAGER";

  // Topbar Profile
  $("topbar-user-name").textContent = state.currentUser.employeeName || state.currentUser.username;
  $("topbar-user-role").textContent = isManager ? "System Manager" : (state.currentUser.employeeRole || "Employee");
  $("topbar-avatar").textContent = (state.currentUser.employeeName || state.currentUser.username).charAt(0).toUpperCase();

  // Role Switcher in header
  $("header-role-switcher").value = state.currentUser.role;

  // Sidebar badge & navigation tabs
  const portalBadge = $("sidebar-portal-badge");
  const roleText = $("portal-role-text");
  const badgeTag = $("portal-badge-tag");

  if (isManager) {
    portalBadge.classList.remove("employee-mode");
    roleText.textContent = "Manager Portal";
    badgeTag.textContent = "ADMIN";
    $("manager-nav").style.display = "flex";
    $("employee-nav").style.display = "none";
    navigateToPage("manager-dashboard");
  } else {
    portalBadge.classList.add("employee-mode");
    roleText.textContent = "Employee Portal";
    badgeTag.textContent = "STAFF";
    $("manager-nav").style.display = "none";
    $("employee-nav").style.display = "flex";
    $("emp-dash-greeting-name").textContent = state.currentUser.employeeName || "Employee";
    navigateToPage("employee-dashboard");
  }
}

// --- Navigation & Debounced Reload ---
let _reloadTimer = null;
function scheduleReloadData() {
  if (_reloadTimer) clearTimeout(_reloadTimer);
  _reloadTimer = setTimeout(() => {
    loadAllData(false);
  }, 250);
}

function toggleMobileSidebar(forceOpen) {
  const sidebar = $("app-sidebar");
  const backdrop = $("sidebar-backdrop");
  if (!sidebar) return;
  const open = typeof forceOpen === "boolean" ? forceOpen : !sidebar.classList.contains("mobile-open");
  sidebar.classList.toggle("mobile-open", open);
  if (backdrop) backdrop.classList.toggle("active", open);
}
window.toggleMobileSidebar = toggleMobileSidebar;

function navigateToPage(pageId) {
  if (!pageId) {
    pageId = state.currentUser && state.currentUser.role === "EMPLOYEE" ? "employee-dashboard" : "manager-dashboard";
  }
  state.activePage = pageId;

  // Map Scheduling sub-views to main "manager-workforce" sidebar highlight
  const navHighlightPage = (pageId === "manager-assignment")
    ? "manager-workforce"
    : pageId;

  // Update nav item active classes
  $$(".nav-btn").forEach(btn => {
    btn.classList.toggle("active", btn.dataset.page === navHighlightPage);
  });

  // Update views
  $$(".page-view").forEach(view => {
    view.classList.toggle("active", view.id === `${pageId}-view`);
  });

  // Breadcrumb
  const labels = {
    "manager-dashboard": "DASHBOARD",
    "manager-employees": "EMPLOYEES",
    "manager-tasks": "TASKS",
    "manager-workforce": "SCHEDULING / WORKFORCE CAPACITY",
    "manager-assignment": "SCHEDULING / ASSIGNMENT ENGINE",
    "manager-emergencies": "EMPLOYEE MANAGEMENT / EMERGENCY & AVAILABILITY",
    "manager-preempted": "PREEMPTED TASKS",
    "manager-reports": "REPORTS & ANALYTICS",
    "manager-history": "ACTIVITY HISTORY",
    "manager-settings": "SETTINGS"
  };
  if ($("breadcrumb-title")) {
    $("breadcrumb-title").textContent = labels[pageId] || (pageId || "").replace("manager-", "").replace("employee-", "").toUpperCase();
  }

  toggleMobileSidebar(false);

  // Refresh page-specific view data
  renderCurrentView();
}

window.navigateToPage = navigateToPage;

// --- Data Fetching & Sync ---
async function loadAllData(showLoader = true) {
  try {
    const [employees, tasks, history, emergencies, notifs, schedStatus, preemptions, preemptedQueue] = await Promise.all([
      apiRequest("/employees"),
      apiRequest("/tasks"),
      apiRequest("/assignments/history"),
      apiRequest("/emergencies"),
      apiRequest("/notifications"),
      apiRequest("/scheduling/status").catch(() => null),
      apiRequest("/scheduling/preemptions").catch(() => []),
      apiRequest("/scheduling/preempted-queue").catch(() => [])
    ]);

    state.employees = employees || [];
    state.tasks = tasks || [];
    state.assignmentsHistory = history || [];
    state.emergencies = emergencies || [];
    state.notifications = notifs || [];
    state.schedulingStatus = schedStatus;
    state.preemptions = preemptions || [];
    state.preemptedQueue = preemptedQueue || [];

    updateNotificationBadge();
    renderCurrentView();
  } catch (err) {
    console.error("Failed to load application data:", err);
    if (showLoader) showToast("Error connecting to backend: " + err.message, "error");
  }
}

async function loadNotifications() {
  try {
    const empId = (state.currentUser && state.currentUser.role === "EMPLOYEE") ? state.currentUser.employeeId : null;
    const url = empId ? `/notifications?employeeId=${empId}` : "/notifications";
    state.notifications = await apiRequest(url) || [];
    updateNotificationBadge();
  } catch (err) {
    console.error("Notification load error:", err);
  }
}

function updateNotificationBadge() {
  const unreadCount = state.notifications.filter(n => !n.read).length;
  const badge = $("notif-count-badge");
  if (badge) {
    if (unreadCount > 0) {
      badge.textContent = unreadCount > 99 ? "99+" : unreadCount;
      badge.style.display = "block";
    } else {
      badge.style.display = "none";
    }
  }

  // Update emergency badge in manager sidebar
  const openEmergencies = state.emergencies.filter(e => e.status === "OPEN").length;
  const emergBadge = $("sidebar-emergencies-badge");
  if (emergBadge) {
    if (openEmergencies > 0) {
      emergBadge.textContent = openEmergencies;
      emergBadge.style.display = "inline-block";
    } else {
      emergBadge.style.display = "none";
    }
  }

  // Update preempted tasks badge in manager sidebar
  const waitingPreempted = (state.tasks || []).filter(t =>
    t.status && t.status.toLowerCase() === "paused" && (!t.reassignmentStatus || t.reassignmentStatus === "WAITING" || t.reassignmentStatus === "NO_REPLACEMENT")
  ).length;
  const preemptedBadge = $("sidebar-preempted-badge");
  if (preemptedBadge) {
    if (waitingPreempted > 0) {
      preemptedBadge.textContent = waitingPreempted;
      preemptedBadge.style.display = "inline-block";
    } else {
      preemptedBadge.style.display = "none";
    }
  }

  // Update employee tasks badge
  if (state.currentUser && state.currentUser.role === "EMPLOYEE") {
    const myActive = state.tasks.filter(t => t.assignedEmployeeId === state.currentUser.employeeId && t.status !== "Completed").length;
    const myBadge = $("sidebar-my-tasks-badge");
    if (myBadge) {
      if (myActive > 0) {
        myBadge.textContent = myActive;
        myBadge.style.display = "inline-block";
      } else {
        myBadge.style.display = "none";
      }
    }
  }
}

// --- Render View Dispatcher ---
function renderCurrentView() {
  switch (state.activePage) {
    case "manager-dashboard":
      renderManagerDashboard();
      break;
    case "manager-employees":
      renderEmployeesPage();
      break;
    case "manager-tasks":
      renderTasksPage();
      break;
    case "manager-assignment":
      renderAssignmentEnginePage();
      break;
    case "manager-workforce":
      renderWorkforceMonitoring();
      break;
    case "manager-preempted":
      renderPreemptedTasksPage();
      break;
    case "manager-emergencies":
      renderManagerEmergencies();
      break;
    case "manager-reports":
      renderReportsAndHistory();
      break;
    case "manager-history":
      renderActivityHistoryPage();
      break;
    case "manager-settings":
      renderSettingsPage();
      break;
    case "employee-dashboard":
      renderEmployeeDashboard();
      break;
    case "employee-tasks":
      renderEmployeeTasks();
      break;
    case "employee-history":
      renderEmployeeHistory();
      break;
    case "employee-emergencies":
      renderEmployeeEmergencies();
      break;
  }
}

// =========================================================================
// MANAGER PORTAL RENDERERS
// =========================================================================

// Deadline Risk Helper Functions
function calculateTaskDeadlineRisk(task) {
  if (!task) return "On Track";
  if (task.status === "Completed") return "On Track";
  if (task.deadlineRisk && (task.deadlineRisk === "Overdue" || task.deadlineRisk === "At Risk" || task.deadlineRisk === "On Track")) {
    return task.deadlineRisk;
  }
  if (!task.deadline) return "On Track";
  const todayStr = new Date().toISOString().slice(0, 10);
  if (task.deadline < todayStr) return "Overdue";
  const days = Math.max(0, Math.ceil((new Date(task.deadline) - new Date(todayStr)) / (1000 * 60 * 60 * 24)));
  if (days === 0) return "At Risk";
  const availHours = days * 8;
  const remainingHours = (task.remainingDurationHours !== null && task.remainingDurationHours !== undefined) ? task.remainingDurationHours : task.durationHours;
  if (remainingHours > availHours) return "At Risk";
  return "On Track";
}

function renderDeadlineRiskBadge(task) {
  const risk = calculateTaskDeadlineRisk(task);
  if (risk === "Overdue") {
    return `<span class="badge-risk-overdue" title="Deadline has passed!">🔴 Overdue</span>`;
  } else if (risk === "At Risk") {
    return `<span class="badge-risk-atrisk" title="Remaining time is tight relative to task hours required">🟠 At Risk</span>`;
  } else {
    return `<span class="badge-risk-ontrack" title="On schedule to meet deadline">🟢 On Track</span>`;
  }
}

window.filterTasksByStatus = function(status) {
  const select = $("task-status-filter");
  if (select) select.value = status;
  navigateToPage("manager-tasks");
};

function renderManagerDashboard() {
  const totalEmployees = state.employees.length;
  const availableEmployees = state.employees.filter(e => e.available).length;
  const busyEmployees = state.employees.filter(e => e.available && ((e.workloadHours > 0) || (e.activeTaskCount && e.activeTaskCount > 0))).length;

  const totalTasks = state.tasks.length;
  const pendingTasks = state.tasks.filter(t => t.status === "Pending" || t.status === "Unassigned");
  const assignedTasks = state.tasks.filter(t => t.status === "Assigned");
  const inProgressTasks = state.tasks.filter(t => t.status === "In Progress");
  // Strict non-overlapping counts (Part 3): Active Execution = In Progress + Assigned; Preempted = Paused/PREEMPTED; Completed = Completed
  const activeExecutionTasks = state.tasks.filter(t => t.status === "In Progress" || t.status === "Assigned");
  const pausedTasks = state.tasks.filter(t => t.status === "Paused" || t.status === "PREEMPTED");
  const completedTasks = state.tasks.filter(t => t.status === "Completed");
  const uncompletedBacklog = state.tasks.filter(t => t.status !== "Completed");
  const overdueTasks = uncompletedBacklog.filter(t => calculateTaskDeadlineRisk(t) === "Overdue");

  // 5 Clean Metric Cards (Zero double counting)
  if ($("stat-total-employees")) $("stat-total-employees").textContent = totalEmployees;
  if ($("stat-sub-employees")) $("stat-sub-employees").textContent = `${availableEmployees} Available · ${busyEmployees} Busy`;

  if ($("stat-active-tasks")) $("stat-active-tasks").textContent = activeExecutionTasks.length;
  if ($("stat-sub-active")) $("stat-sub-active").textContent = `${inProgressTasks.length} In Progress · ${assignedTasks.length} Assigned`;

  if ($("stat-pending-tasks")) $("stat-pending-tasks").textContent = pendingTasks.length;
  if ($("stat-paused-tasks")) $("stat-paused-tasks").textContent = pausedTasks.length;
  if ($("stat-completed-tasks")) $("stat-completed-tasks").textContent = completedTasks.length;
  if ($("stat-overdue-tasks")) $("stat-overdue-tasks").textContent = overdueTasks.length;

  const openEmergencies = (state.emergencies || []).filter(e => e.status === "OPEN" || e.status === "ACKNOWLEDGED").length;
  const resolvedEmergencies = (state.emergencies || []).filter(e => e.status === "RESOLVED").length;
  if ($("stat-emergency-reports")) $("stat-emergency-reports").textContent = (state.emergencies || []).length;
  if ($("stat-sub-emergencies")) $("stat-sub-emergencies").textContent = `${openEmergencies} Open · ${resolvedEmergencies} Resolved`;

  // SECTION B: RENDER TASK STATUS & PRIORITY DISTRIBUTION
  renderTaskStatusOverview(totalTasks, pendingTasks.length, inProgressTasks.length, completedTasks.length, overdueTasks.length);
  renderPriorityDistribution();

  // SECTION C: EMPLOYEE WORKLOAD DISTRIBUTION
  renderDashboardEmployeeWorkload();

  // Recent Assignment & Reassignment Activity (show transitions)
  const recentAssignments = state.assignmentsHistory.slice(0, 6);
  const recentTbody = $("dashboard-recent-assignments");
  if (recentTbody) {
    if (recentAssignments.length === 0) {
      recentTbody.innerHTML = `<tr><td colspan="4" class="empty-data-state">No assignment history logged yet. Click "Run Assignment Engine" above.</td></tr>`;
    } else {
      recentTbody.innerHTML = recentAssignments.map(a => {
        const empTransition = a.previousEmployeeName && (a.reassigned || a.outcome === "REASSIGNED")
          ? `${escapeHTML(a.previousEmployeeName)} &rarr; <strong>${escapeHTML(a.employeeName || "Unassigned")}</strong>`
          : escapeHTML(a.employeeName || "Unassigned");
        let badgeCls = "pending";
        if (a.outcome === "SUCCESS" || a.outcome === "COMPLETED") badgeCls = "completed";
        else if (a.outcome === "REASSIGNED") badgeCls = "assigned";
        else if (a.outcome === "PREEMPTED") badgeCls = "paused";
        return `
          <tr>
            <td><strong>#${a.taskId}</strong> ${escapeHTML(a.taskTitle || "Task")}</td>
            <td>${empTransition}</td>
            <td class="monospace">${a.workloadBefore !== null && a.workloadBefore !== undefined ? `${a.workloadBefore}h &rarr; ${a.workloadAfter}h` : "-"}</td>
            <td>
              <span class="badge ${badgeCls}">
                <span class="badge-dot"></span>${escapeHTML(a.outcome)}
              </span>
            </td>
          </tr>
        `;
      }).join("");
    }
  }

  // Upcoming Deadlines (next 72h), Overdue & Emergency Alerts
  const alertsTbody = $("dashboard-alerts-table");
  if (alertsTbody) {
    const openReports = state.emergencies.filter(e => e.status === "OPEN");
    const todayStr = new Date().toISOString().slice(0, 10);
    const soonDate = new Date(Date.now() + 3 * 86400000).toISOString().slice(0, 10);
    const upcomingDeadlines = uncompletedBacklog
      .filter(t => t.deadline && t.deadline >= todayStr && t.deadline <= soonDate)
      .sort((a, b) => a.deadline.localeCompare(b.deadline))
      .slice(0, 4);
    const atRiskOrOverdue = uncompletedBacklog
      .filter(t => calculateTaskDeadlineRisk(t) === "Overdue" || calculateTaskDeadlineRisk(t) === "At Risk")
      .slice(0, 4);

    if (openReports.length === 0 && atRiskOrOverdue.length === 0 && upcomingDeadlines.length === 0) {
      alertsTbody.innerHTML = `<tr><td colspan="4" class="empty-data-state" style="padding:20px;">All deadlines on track and no active emergency alerts.</td></tr>`;
    } else {
      let alertHtml = "";
      openReports.forEach(r => {
        alertHtml += `
          <tr style="background: #fff5f5;">
            <td><span class="badge emergency">EMERGENCY</span></td>
            <td><strong>${escapeHTML(r.employeeName || "Employee #" + r.employeeId)}</strong>: ${escapeHTML(r.type)}</td>
            <td>${formatDate(r.createdAt)}</td>
            <td><button class="btn btn-sm btn-danger" onclick="window.navigateToPage('manager-emergencies')">Review</button></td>
          </tr>
        `;
      });
      atRiskOrOverdue.forEach(t => {
        const isOver = calculateTaskDeadlineRisk(t) === "Overdue";
        alertHtml += `
          <tr style="background: ${isOver ? '#fef2f2' : '#fffbeb'};">
            <td><span class="${isOver ? 'badge-risk-overdue' : 'badge-risk-atrisk'}">${isOver ? 'OVERDUE' : 'AT RISK'}</span></td>
            <td><strong>#${t.id} ${escapeHTML(t.title)}</strong><div style="font-size:11px; color:var(--text-muted);">${escapeHTML(t.assignedEmployeeName || "Unassigned")} · ${t.durationHours}h</div></td>
            <td class="monospace">${escapeHTML(t.deadline || "-")}</td>
            <td><button class="btn btn-sm btn-secondary" onclick="window.openTaskDetailModal(${t.id})">View</button></td>
          </tr>
        `;
      });
      const shownIds = new Set(atRiskOrOverdue.map(x => x.id));
      upcomingDeadlines.filter(t => !shownIds.has(t.id)).forEach(t => {
        alertHtml += `
          <tr>
            <td><span class="badge pending">UPCOMING</span></td>
            <td><strong>#${t.id} ${escapeHTML(t.title)}</strong><div style="font-size:11px; color:var(--text-muted);">${escapeHTML(t.assignedEmployeeName || "Pending")} · ${escapeHTML(t.priority)}</div></td>
            <td class="monospace">${escapeHTML(t.deadline)}</td>
            <td><button class="btn btn-sm btn-secondary" onclick="window.openTaskDetailModal(${t.id})">View</button></td>
          </tr>
        `;
      });
      alertsTbody.innerHTML = alertHtml;
    }
  }

  // Preemptive Scheduling & Priority Monitor (inside Scheduling view)
  renderPreemptiveDashboard();
}

function renderTaskStatusOverview(total, pending, inProgress, completed, overdue) {
  const container = $("task-status-overview-box");
  if (!container) return;

  if (total === 0) {
    container.innerHTML = `<div class="empty-data-state">No tasks created yet in workspace.</div>`;
    return;
  }

  const assigned = state.tasks.filter(t => t.status === "Assigned").length;
  const paused = state.tasks.filter(t => t.status === "Paused").length;

  const pPct = Math.round((pending / total) * 100) || 0;
  const asPct = Math.round((assigned / total) * 100) || 0;
  const ipPct = Math.round((inProgress / total) * 100) || 0;
  const cPct = Math.round((completed / total) * 100) || 0;
  const oPct = Math.round((overdue / total) * 100) || 0;
  const pauPct = Math.round((paused / total) * 100) || 0;

  container.innerHTML = `
    <div class="status-bar-container">
      <div class="status-bar-row">
        <span class="status-bar-label"><span style="color:#f59e0b;">⏳</span> Pending</span>
        <div class="status-bar-track">
          <div class="progress-bar-fill" style="width: ${pPct}%; background: #f59e0b;"></div>
        </div>
        <span class="status-bar-val">${pending} (${pPct}%)</span>
      </div>
      <div class="status-bar-row">
        <span class="status-bar-label"><span style="color:#0284c7;">📌</span> Assigned</span>
        <div class="status-bar-track">
          <div class="progress-bar-fill" style="width: ${asPct}%; background: #0284c7;"></div>
        </div>
        <span class="status-bar-val">${assigned} (${asPct}%)</span>
      </div>
      <div class="status-bar-row">
        <span class="status-bar-label"><span style="color:#6366f1;">⚡</span> In Progress</span>
        <div class="status-bar-track">
          <div class="progress-bar-fill" style="width: ${ipPct}%; background: #6366f1;"></div>
        </div>
        <span class="status-bar-val">${inProgress} (${ipPct}%)</span>
      </div>
      <div class="status-bar-row">
        <span class="status-bar-label"><span style="color:#ea580c;">⏸️</span> Paused</span>
        <div class="status-bar-track">
          <div class="progress-bar-fill" style="width: ${pauPct}%; background: #ea580c;"></div>
        </div>
        <span class="status-bar-val">${paused} (${pauPct}%)</span>
      </div>
      <div class="status-bar-row">
        <span class="status-bar-label"><span style="color:#10b981;">✅</span> Completed</span>
        <div class="status-bar-track">
          <div class="progress-bar-fill" style="width: ${cPct}%; background: #10b981;"></div>
        </div>
        <span class="status-bar-val">${completed} (${cPct}%)</span>
      </div>
      <div class="status-bar-row">
        <span class="status-bar-label"><span style="color:#ef4444;">🚨</span> Overdue</span>
        <div class="status-bar-track">
          <div class="progress-bar-fill" style="width: ${oPct}%; background: #ef4444;"></div>
        </div>
        <span class="status-bar-val" style="color: ${overdue > 0 ? '#b91c1c' : 'inherit'};">${overdue} (${oPct}%)</span>
      </div>
    </div>
  `;
}

// SECTION B: PRIORITY DISTRIBUTION (EXCLUSIVELY FOR ACTIVE TASKS)
function renderPriorityDistribution() {
  const container = $("priority-distribution-box");
  if (!container) return;

  const activeTasks = state.tasks.filter(t => t.status !== "Completed");
  const total = activeTasks.length;
  if (total === 0) {
    container.innerHTML = `<div class="empty-data-state">No active uncompleted tasks in workspace.</div>`;
    return;
  }

  const critical = activeTasks.filter(t => (t.priority || "").toLowerCase() === "critical").length;
  const high = activeTasks.filter(t => (t.priority || "").toLowerCase() === "high").length;
  const medium = activeTasks.filter(t => (t.priority || "").toLowerCase() === "medium" || !t.priority).length;
  const low = activeTasks.filter(t => (t.priority || "").toLowerCase() === "low").length;

  const critPct = Math.round((critical / total) * 100) || 0;
  const highPct = Math.round((high / total) * 100) || 0;
  const medPct = Math.round((medium / total) * 100) || 0;
  const lowPct = Math.round((low / total) * 100) || 0;

  container.innerHTML = `
    <div class="status-bar-container">
      <div class="status-bar-row">
        <span class="status-bar-label"><span class="priority-tag priority-critical" style="padding:1px 6px; font-size:10px;">Critical</span></span>
        <div class="status-bar-track">
          <div class="progress-bar-fill" style="width: ${critPct}%; background: #ef4444;"></div>
        </div>
        <span class="status-bar-val font-bold monospace">${critical} (${critPct}%)</span>
      </div>
      <div class="status-bar-row">
        <span class="status-bar-label"><span class="priority-tag priority-high" style="padding:1px 6px; font-size:10px;">High</span></span>
        <div class="status-bar-track">
          <div class="progress-bar-fill" style="width: ${highPct}%; background: #f97316;"></div>
        </div>
        <span class="status-bar-val font-bold monospace">${high} (${highPct}%)</span>
      </div>
      <div class="status-bar-row">
        <span class="status-bar-label"><span class="priority-tag priority-medium" style="padding:1px 6px; font-size:10px;">Medium</span></span>
        <div class="status-bar-track">
          <div class="progress-bar-fill" style="width: ${medPct}%; background: #3b82f6;"></div>
        </div>
        <span class="status-bar-val font-bold monospace">${medium} (${medPct}%)</span>
      </div>
      <div class="status-bar-row">
        <span class="status-bar-label"><span class="priority-tag priority-low" style="padding:1px 6px; font-size:10px;">Low</span></span>
        <div class="status-bar-track">
          <div class="progress-bar-fill" style="width: ${lowPct}%; background: #64748b;"></div>
        </div>
        <span class="status-bar-val font-bold monospace">${low} (${lowPct}%)</span>
      </div>
    </div>
  `;
}

// SECTION C: EMPLOYEE WORKLOAD OVERVIEW (SEARCH, FILTER & COMPACT CAPACITY BARS)
function renderDashboardEmployeeWorkload() {
  const tbody = $("dashboard-employee-workload-tbody");
  if (!tbody) return;

  if (state.employees.length === 0) {
    tbody.innerHTML = `<tr><td colspan="6" class="empty-data-state">No registered employees in system.</td></tr>`;
    return;
  }

  const searchVal = ($("dashboard-emp-search-input")?.value || "").toLowerCase().trim();
  const availFilter = $("dashboard-emp-avail-filter")?.value || "ALL";
  const sortMode = $("dashboard-emp-sort-select")?.value || "highest-load";

  let filtered = state.employees.filter(emp => {
    if (searchVal) {
      const matchName = (emp.name || "").toLowerCase().includes(searchVal);
      const matchRole = (emp.role || "").toLowerCase().includes(searchVal);
      const matchSkills = (emp.skills || []).some(s => s.toLowerCase().includes(searchVal));
      if (!matchName && !matchRole && !matchSkills) return false;
    }
    if (availFilter === "AVAILABLE" && !emp.available) return false;
    if (availFilter === "UNAVAILABLE" && emp.available) return false;
    if (availFilter === "BUSY" && (!emp.available || (emp.workloadHours || 0) === 0)) return false;
    return true;
  });

  // Sort filtered employees
  filtered.sort((a, b) => {
    if (sortMode === "highest-load") {
      const pctA = (a.workloadHours || 0) / (a.maxWorkload || 40);
      const pctB = (b.workloadHours || 0) / (b.maxWorkload || 40);
      return pctB - pctA;
    } else if (sortMode === "lowest-load") {
      const pctA = (a.workloadHours || 0) / (a.maxWorkload || 40);
      const pctB = (b.workloadHours || 0) / (b.maxWorkload || 40);
      return pctA - pctB;
    } else {
      return (a.name || "").localeCompare(b.name || "");
    }
  });

  const displayEmps = filtered.slice(0, 7);
  if (displayEmps.length === 0) {
    tbody.innerHTML = `<tr><td colspan="4" class="empty-data-state">No employees match current filter criteria.</td></tr>`;
    return;
  }

  tbody.innerHTML = displayEmps.map(emp => {
    const load = emp.workloadHours || 0;
    const max = emp.maxWorkload || 40;
    const pct = Math.min(100, Math.round((load / max) * 100));
    const activeTasks = emp.activeTaskCount !== undefined ? emp.activeTaskCount : state.tasks.filter(t => t.assignedEmployeeId === emp.id && t.status !== "Completed").length;

    const skillsHtml = (emp.skills || []).slice(0, 3).map(s => {
      const prof = (emp.skillProficiencies && emp.skillProficiencies[s]) || "Intermediate";
      return `<span class="skill-prof-group"><span class="skill-name">${escapeHTML(s)}</span><span class="prof-tag ${prof.toLowerCase()}">${prof.charAt(0)}</span></span>`;
    }).join("");

    const extraSkills = (emp.skills || []).length > 3 ? `<span style="font-size:10px; color:var(--text-muted); align-self:center;">+${emp.skills.length - 3}</span>` : "";

    let barColorClass = "primary";
    if (pct >= 90) barColorClass = "danger";
    else if (pct >= 70) barColorClass = "warning";

    return `
      <tr style="cursor:pointer;" onclick="window.openEmployeeDetailModal(${emp.id})">
        <td>
          <div style="display:flex; align-items:center; gap:8px;">
            <div class="user-avatar" style="width:26px; height:26px; font-size:11px;">${escapeHTML((emp.name || 'E').charAt(0))}</div>
            <div>
              <strong>${escapeHTML(emp.name)}</strong>
              <div style="font-size:11px; color:var(--text-muted);">${escapeHTML(emp.role || "Developer")}</div>
            </div>
          </div>
        </td>
        <td><div style="display:flex; flex-wrap:wrap; gap:3px; align-items:center;">${skillsHtml || '-'}${extraSkills}</div></td>
        <td class="monospace font-bold">${activeTasks}</td>
        <td>
          <div style="display:flex; align-items:center; gap:8px;">
            <div class="chart-bar-track" style="flex:1; height:6px; min-width:70px;">
              <div class="chart-bar-fill ${barColorClass}" style="width: ${pct}%;"></div>
            </div>
            <span class="monospace" style="font-size:11px; font-weight:600; white-space:nowrap;">${load}h/${max}h (${pct}%)</span>
          </div>
        </td>
      </tr>
    `;
  }).join("");
}

// SECTION D: DEDICATED PENDING TASK QUEUE WITH PRIORITY AGING
function renderDashboardPendingQueue() {
  const tbody = $("dashboard-pending-queue-tbody");
  if (!tbody) return;

  // STRICTLY FILTER ONLY STATUS === "Pending"
  const pendingTasks = state.tasks.filter(t => t.status === "Pending");

  const badge = $("dashboard-pending-count-badge");
  if (badge) badge.textContent = `${pendingTasks.length} PENDING`;

  if (pendingTasks.length === 0) {
    tbody.innerHTML = `<tr><td colspan="9" class="empty-data-state">No pending tasks in queue. All tasks have been allocated or completed.</td></tr>`;
    return;
  }

  // Read filter inputs
  const searchVal = ($("dashboard-pending-search")?.value || "").toLowerCase().trim();
  const priorityFilter = $("dashboard-pending-priority-filter")?.value || "ALL";
  const agingFilter = $("dashboard-pending-aging-filter")?.value || "ALL";
  const sortMode = $("dashboard-pending-sort")?.value || "priority";

  let filtered = pendingTasks.filter(task => {
    if (searchVal) {
      const matchId = `${task.id}`.includes(searchVal) || `tsk-${task.id}`.includes(searchVal);
      const matchTitle = (task.title || "").toLowerCase().includes(searchVal);
      const matchSkill = (task.requiredSkill || "").toLowerCase().includes(searchVal);
      if (!matchId && !matchTitle && !matchSkill) return false;
    }

    if (priorityFilter !== "ALL" && (task.priority || "").toLowerCase() !== priorityFilter.toLowerCase()) {
      return false;
    }

    const waitInfo = getTaskWaitingInfo(task);
    if (agingFilter !== "ALL" && waitInfo.status !== agingFilter) {
      return false;
    }

    return true;
  });

  // Sort the pending tasks
  filtered.sort((a, b) => {
    const waitA = getTaskWaitingInfo(a);
    const waitB = getTaskWaitingInfo(b);

    if (sortMode === "priority") {
      const rank = { "critical": 4, "high": 3, "medium": 2, "low": 1 };
      const rankA = rank[(a.priority || "").toLowerCase()] || 0;
      const rankB = rank[(b.priority || "").toLowerCase()] || 0;
      if (rankB !== rankA) return rankB - rankA;
      return waitB.minutes - waitA.minutes; // secondary sort by wait
    } else if (sortMode === "oldest" || sortMode === "longest-waiting") {
      return waitB.minutes - waitA.minutes;
    } else if (sortMode === "earliest-deadline") {
      if (!a.deadline) return 1;
      if (!b.deadline) return -1;
      return new Date(a.deadline).getTime() - new Date(b.deadline).getTime();
    } else if (sortMode === "aging-score") {
      return waitB.score - waitA.score;
    }
    return 0;
  });

  if (filtered.length === 0) {
    tbody.innerHTML = `<tr><td colspan="9" class="empty-data-state">No pending tasks match current queue filters.</td></tr>`;
    return;
  }

  tbody.innerHTML = filtered.map((task, idx) => {
    const queuePos = idx + 1;
    const waitInfo = getTaskWaitingInfo(task);
    const risk = calculateTaskDeadlineRisk(task);
    const riskBadge = `<span class="badge ${risk === 'Overdue' ? 'paused' : (risk === 'At Risk' ? 'pending' : 'completed')}">${risk}</span>`;

    // Priority Aging Indicator Badge
    let agingBadgeClass = "badge-aging-normal";
    let agingIcon = "✓";
    if (waitInfo.status === "Critical Aging") {
      agingBadgeClass = "badge-aging-critical";
      agingIcon = "🚨";
    } else if (waitInfo.status === "Attention Required") {
      agingBadgeClass = "badge-aging-attention";
      agingIcon = "⚠️";
    } else if (waitInfo.status === "Aging") {
      agingBadgeClass = "badge-aging-aging";
      agingIcon = "⏳";
    }

    // Recommended Employee Lookup + Availability & Last Assigned
    const recEmp = findRecommendedEmployeeForTask(task);
    const empObj = recEmp ? state.employees.find(e => e.id === recEmp.id) : null;
    const lastAssigned = empObj && empObj.lastAssignedAt ? formatDate(empObj.lastAssignedAt) : "Never";
    const recHtml = recEmp 
      ? `<div><strong>${escapeHTML(recEmp.name)}</strong> <span class="badge available" style="font-size:9px; padding:1px 5px;">Available</span><span style="font-size:10px; color:#059669; display:block;">Match: ${recEmp.suitabilityScore}% · Last: ${escapeHTML(lastAssigned)}</span></div>`
      : `<span style="font-size:11px; color:var(--danger); font-weight:600;">No Eligible Employee</span>`;

    return `
      <tr>
        <td class="monospace font-bold"><span class="badge pending" style="font-size:10px; margin-right:4px;">Q#${queuePos}</span>#TSK-${task.id}</td>
        <td>
          <strong>${escapeHTML(task.title)}</strong>
          ${task.durationHours ? `<span class="monospace" style="font-size:11px; color:var(--text-muted); display:block;">Est: ${task.durationHours}h</span>` : ''}
        </td>
        <td>
          <span class="priority-tag priority-${(task.priority || 'medium').toLowerCase()}">${escapeHTML(task.priority || 'Medium')}</span>
        </td>
        <td>
          <span class="skill-chip">${escapeHTML(task.requiredSkill || 'General')}</span>
        </td>
        <td>
          <span class="monospace" style="font-size:12px;">${escapeHTML(task.deadline || 'None')}</span>
          <div style="margin-top:2px;">${riskBadge}</div>
        </td>
        <td>
          <span class="monospace font-bold" style="color:var(--text-main); font-size:12px;">${waitInfo.formatted}</span>
        </td>
        <td>
          <span class="${agingBadgeClass}" title="Aging Score: ${waitInfo.score}/100 - ${waitInfo.warning || 'Within normal SLA'}">
            <span>${agingIcon}</span>
            <span>${escapeHTML(waitInfo.status)}</span>
          </span>
        </td>
        <td>
          ${recHtml}
        </td>
        <td>
          <button class="btn btn-sm btn-primary" onclick="window.assignSinglePendingTask(${task.id})">
            Assign
          </button>
        </td>
      </tr>
    `;
  }).join("");
}

// Helper: Determine Priority Aging Wait Information
function getTaskWaitingInfo(task) {
  if (task.waitingDurationFormatted && task.agingStatus) {
    return {
      minutes: task.waitingDurationMinutes || 0,
      formatted: task.waitingDurationFormatted,
      status: task.agingStatus,
      score: task.agingScore || 0,
      warning: task.agingWarning || ""
    };
  }

  // Dynamic client-side fallback calculation from createdAt
  const now = Date.now();
  let created = now;
  if (task.createdAt) {
    const t = new Date(task.createdAt).getTime();
    if (!isNaN(t)) created = t;
  }
  const diffMins = Math.max(0, Math.floor((now - created) / 60000));

  let formatted = `${diffMins}m`;
  if (diffMins >= 1440) {
    const days = Math.floor(diffMins / 1440);
    const hrs = Math.floor((diffMins % 1440) / 60);
    formatted = `${days}d ${hrs}h`;
  } else if (diffMins >= 60) {
    const hrs = Math.floor(diffMins / 60);
    const mins = diffMins % 60;
    formatted = `${hrs}h ${mins}m`;
  }

  const prio = (task.priority || "Medium").toLowerCase();
  const critThresh = (state.config && state.config.agingThresholdCriticalMinutes) || 15;
  const highThresh = ((state.config && state.config.agingThresholdHighHours) || 2) * 60;
  const medThresh = ((state.config && state.config.agingThresholdMediumHours) || 24) * 60;
  const lowThresh = ((state.config && state.config.agingThresholdLowHours) || 72) * 60;

  let status = "Normal";
  if (prio === "critical") {
    if (diffMins >= critThresh * 2) status = "Critical Aging";
    else if (diffMins >= critThresh) status = "Attention Required";
    else if (diffMins >= Math.floor(critThresh / 2)) status = "Aging";
  } else if (prio === "high") {
    if (diffMins >= highThresh * 2) status = "Critical Aging";
    else if (diffMins >= highThresh) status = "Attention Required";
    else if (diffMins >= Math.floor(highThresh / 2)) status = "Aging";
  } else if (prio === "medium") {
    if (diffMins >= medThresh * 2) status = "Critical Aging";
    else if (diffMins >= medThresh) status = "Attention Required";
    else if (diffMins >= Math.floor(medThresh / 2)) status = "Aging";
  } else {
    if (diffMins >= lowThresh * 2) status = "Critical Aging";
    else if (diffMins >= lowThresh) status = "Attention Required";
    else if (diffMins >= Math.floor(lowThresh / 2)) status = "Aging";
  }

  const baseScore = prio === "critical" ? 40 : (prio === "high" ? 30 : (prio === "medium" ? 20 : 10));
  const score = Math.min(100, Math.round(baseScore + (diffMins / 30)));

  return {
    minutes: diffMins,
    formatted: formatted,
    status: status,
    score: score,
    warning: status === "Critical Aging" ? "Exceeded Priority SLA Threshold" : ""
  };
}

// Helper: Find Best Recommended Candidate for a Pending Task
function findRecommendedEmployeeForTask(task) {
  if (!state.employees || state.employees.length === 0) return null;

  const reqSkill = (task.requiredSkill || "").toLowerCase();
  const taskDur = task.durationHours || 4;

  const eligible = state.employees.filter(emp => {
    if (!emp.available) return false;
    const hasSkill = (emp.skills || []).some(s => s.toLowerCase() === reqSkill);
    if (!hasSkill) return false;
    const currLoad = emp.workloadHours || 0;
    const maxCap = emp.maxWorkload || 40;
    if (currLoad + taskDur > maxCap) return false;
    return true;
  });

  if (eligible.length === 0) return null;

  // Score candidate by skill proficiency and capacity headroom
  eligible.sort((a, b) => {
    const profRank = { "Advanced": 100, "Intermediate": 75, "Beginner": 50 };
    const profA = profRank[(a.skillProficiencies && a.skillProficiencies[task.requiredSkill]) || "Intermediate"] || 75;
    const profB = profRank[(b.skillProficiencies && b.skillProficiencies[task.requiredSkill]) || "Intermediate"] || 75;

    const headroomA = (a.maxWorkload || 40) - (a.workloadHours || 0);
    const headroomB = (b.maxWorkload || 40) - (b.workloadHours || 0);

    const scoreA = (profA * 0.6) + (headroomA * 1.5);
    const scoreB = (profB * 0.6) + (headroomB * 1.5);

    return scoreB - scoreA;
  });

  const best = eligible[0];
  const prof = (best.skillProficiencies && best.skillProficiencies[task.requiredSkill]) || "Intermediate";
  const headroom = (best.maxWorkload || 40) - (best.workloadHours || 0);
  const suitabilityScore = Math.min(99, Math.round(60 + (headroom * 0.8)));

  return {
    id: best.id,
    name: best.name,
    proficiency: prof,
    suitabilityScore: suitabilityScore
  };
}

// Single Task Assignment Action
async function assignSinglePendingTask(taskId) {
  showToast(`Processing centralized priority queue for Task #${taskId}...`, "info");
  try {
    const result = await apiRequest("/assignments/run", { method: "POST" });
    if (result) {
      const assignedItem = result.find(r => r.taskId === taskId);
      if (assignedItem && assignedItem.status === "Assigned") {
        showToast(`Task #${taskId} successfully assigned to ${assignedItem.employeeName}.`, "success");
      } else {
        showToast(`Task #${taskId} remains queued. No eligible employee is currently available.`, "warning");
      }
      await loadAllData(false);
    }
  } catch (err) {
    showToast("Assignment failed: " + err.message, "danger");
  }
}
window.assignSinglePendingTask = assignSinglePendingTask;

function renderPreemptiveDashboard() {
  const executingTasks = state.tasks.filter(t => t.status === "In Progress");
  const pausedTasks = state.tasks.filter(t => t.status === "Paused");

  // Preemption Alert Banner
  const banner = $("preemption-alert-banner");
  if (banner) {
    if (pausedTasks.length > 0) {
      const topPaused = pausedTasks[0];
      const msg = topPaused.preemptionMessage || "High-priority task assigned. Medium-priority task paused and will resume after completion.";
      const msgEl = $("preemption-banner-message");
      if (msgEl) msgEl.textContent = msg;
      banner.style.display = "flex";
    } else {
      banner.style.display = "none";
    }

    const closeBtn = $("preemption-banner-close-btn");
    if (closeBtn) {
      closeBtn.onclick = () => { banner.style.display = "none"; };
    }
  }

  // Count Badges
  const execCountBadge = $("count-executing-tasks");
  if (execCountBadge) execCountBadge.textContent = executingTasks.length;

  const pauseCountBadge = $("count-paused-tasks");
  if (pauseCountBadge) pauseCountBadge.textContent = pausedTasks.length;

  // Executing Tasks List
  const execList = $("dashboard-executing-tasks-list");
  if (execList) {
    if (executingTasks.length === 0) {
      execList.innerHTML = `<div class="empty-data-state" style="padding:16px;">No tasks currently executing. Newly assigned tasks will appear here.</div>`;
    } else {
      execList.innerHTML = executingTasks.map(t => {
        const prio = (t.priority || "Medium").toLowerCase();
        const progress = t.progressPercentage || 0;
        const remaining = (t.remainingDurationHours !== null && t.remainingDurationHours !== undefined) ? t.remainingDurationHours : t.durationHours;
        return `
          <div class="executing-task-card">
            <div class="card-preempt-header">
              <span class="card-preempt-title">${escapeHTML(t.title)}</span>
              <span class="priority-tag priority-${prio}">${escapeHTML(t.priority || "Medium")}</span>
            </div>
            <div class="card-preempt-meta">
              <span>👤 <strong>${escapeHTML(t.assignedEmployeeName || "Assigned")}</strong></span>
              <span>·</span>
              <span>⏱️ ${remaining}h remaining (${t.durationHours}h total)</span>
              ${t.deadline ? `<span>·</span><span>📅 Deadline: ${escapeHTML(t.deadline)}</span>` : ""}
            </div>
            <div style="display:flex; justify-content:space-between; font-size:11px; color:var(--text-muted); margin-bottom:4px;">
              <span>Execution Progress</span>
              <span><strong>${progress}%</strong></span>
            </div>
            <div class="progress-container">
              <div class="progress-bar-fill executing" style="width: ${progress}%;"></div>
            </div>
          </div>
        `;
      }).join("");
    }
  }

  // Paused Tasks List
  const pausedList = $("dashboard-paused-tasks-list");
  if (pausedList) {
    if (pausedTasks.length === 0) {
      pausedList.innerHTML = `<div class="empty-data-state" style="padding:16px;">✅ No paused tasks. All assigned workloads are running without interruption.</div>`;
    } else {
      pausedList.innerHTML = pausedTasks.map(t => {
        const prio = (t.priority || "Medium").toLowerCase();
        const progress = t.progressPercentage || 0;
        const remaining = (t.remainingDurationHours !== null && t.remainingDurationHours !== undefined) ? t.remainingDurationHours : t.durationHours;
        return `
          <div class="paused-task-card">
            <div class="card-preempt-header">
              <span class="card-preempt-title">${escapeHTML(t.title)}</span>
              <span class="priority-tag priority-${prio}">${escapeHTML(t.priority || "Medium")}</span>
            </div>
            <div class="card-preempt-meta">
              <span>👤 <strong>${escapeHTML(t.assignedEmployeeName || "Assigned")}</strong></span>
              <span>·</span>
              <span>⏱️ ${remaining}h remaining</span>
              ${t.deadline ? `<span>·</span><span>📅 Deadline: ${escapeHTML(t.deadline)}</span>` : ""}
            </div>
            <div style="display:flex; justify-content:space-between; font-size:11px; color:var(--text-muted); margin-bottom:4px;">
              <span>Preserved Progress</span>
              <span><strong>${progress}% saved</strong></span>
            </div>
            <div class="progress-container">
              <div class="progress-bar-fill" style="width: ${progress}%;"></div>
            </div>
            <div class="preemption-reason-box">
              ⚡ <strong>Preempted by:</strong> ${escapeHTML(t.preemptedByTaskTitle || "Higher-Priority Task")}
              <div style="margin-top:2px;">${escapeHTML(t.preemptionMessage || "Will automatically resume once higher-priority task completes.")}</div>
            </div>
          </div>
        `;
      }).join("");
    }
  }

  // Preemption History Log Table
  const historyTbody = $("dashboard-preemption-history-tbody");
  if (historyTbody) {
    const records = state.preemptions || [];
    if (records.length === 0) {
      historyTbody.innerHTML = `<tr><td colspan="7" class="empty-data-state" style="padding:20px;">No preemption events recorded yet. Adding a higher-priority task while an employee is busy will trigger preemption.</td></tr>`;
    } else {
      historyTbody.innerHTML = records.map(p => {
        const prioHigher = (p.preemptingTaskPriority || "High").toLowerCase();
        const prioLower = (p.preemptedTaskPriority || "Medium").toLowerCase();
        const statusClass = (p.status || "PAUSED").toLowerCase();
        return `
          <tr>
            <td>${formatDate(p.preemptedAt)}</td>
            <td>
              <strong>${escapeHTML(p.preemptingTaskTitle)}</strong>
              <div><span class="priority-tag priority-${prioHigher}">${escapeHTML(p.preemptingTaskPriority)}</span></div>
            </td>
            <td>
              <strong>${escapeHTML(p.preemptedTaskTitle)}</strong>
              <div><span class="priority-tag priority-${prioLower}">${escapeHTML(p.preemptedTaskPriority)}</span></div>
            </td>
            <td><strong>${escapeHTML(p.employeeName)}</strong></td>
            <td><span class="preemption-status-tag ${statusClass}">${escapeHTML(p.status)}</span></td>
            <td><strong>${p.savedProgressPercentage}%</strong> (${p.savedRemainingHours}h remaining)</td>
            <td style="max-width:280px; font-size:12px;">${escapeHTML(p.message)}</td>
          </tr>
        `;
      }).join("");
    }
  }
}

function renderWorkloadBarChart() {
  const container = $("workload-chart-box");
  if (!container) return;

  if (state.employees.length === 0) {
    container.innerHTML = `<div class="empty-data-state">No registered employees to display.</div>`;
    return;
  }

  const items = state.employees.slice(0, 7).map(emp => {
    const load = emp.workloadHours || 0;
    const max = emp.maxWorkload || 40;
    const pct = Math.min(100, Math.round((load / max) * 100));

    let fillClass = "primary";
    if (pct > 80) fillClass = "danger";
    else if (pct > 50) fillClass = "warning";
    else if (pct > 0) fillClass = "success";

    return `
      <div class="chart-bar-item">
        <div class="chart-bar-label-row">
          <span>${escapeHTML(emp.name)} <small style="color:var(--text-muted);">(${emp.role})</small></span>
          <span><strong>${load}h</strong> / ${max}h (${pct}%)</span>
        </div>
        <div class="chart-bar-track">
          <div class="chart-bar-fill ${fillClass}" style="width: ${pct}%;"></div>
        </div>
      </div>
    `;
  }).join("");

  container.innerHTML = `<div class="custom-chart-bar-list">${items}</div>`;
}

function renderTaskStatusChart(pending, assigned, completed) {
  const container = $("task-status-chart-box");
  if (!container) return;

  const total = pending + assigned + completed;
  if (total === 0) {
    container.innerHTML = `<div class="empty-data-state">No tasks created yet.</div>`;
    return;
  }

  const pPct = Math.round((pending / total) * 100) || 0;
  const aPct = Math.round((assigned / total) * 100) || 0;
  const cPct = Math.round((completed / total) * 100) || 0;

  // SVG Donut Chart
  const radius = 50;
  const circ = 2 * Math.PI * radius;
  const strokePending = (pPct / 100) * circ;
  const strokeAssigned = (aPct / 100) * circ;
  const strokeCompleted = (cPct / 100) * circ;

  container.innerHTML = `
    <div class="donut-chart-wrap">
      <svg width="140" height="140" viewBox="0 0 140 140" style="transform: rotate(-90deg);">
        <circle cx="70" cy="70" r="${radius}" fill="none" stroke="#e2e8f0" stroke-width="16" />
        <circle cx="70" cy="70" r="${radius}" fill="none" stroke="#10b981" stroke-width="16"
          stroke-dasharray="${strokeCompleted} ${circ}" stroke-dashoffset="0" />
        <circle cx="70" cy="70" r="${radius}" fill="none" stroke="#3b82f6" stroke-width="16"
          stroke-dasharray="${strokeAssigned} ${circ}" stroke-dashoffset="-${strokeCompleted}" />
        <circle cx="70" cy="70" r="${radius}" fill="none" stroke="#f59e0b" stroke-width="16"
          stroke-dasharray="${strokePending} ${circ}" stroke-dashoffset="-${strokeCompleted + strokeAssigned}" />
      </svg>
      <div class="donut-legend">
        <div class="legend-item"><span class="legend-color" style="background:#10b981;"></span><span>Completed (${completed} · ${cPct}%)</span></div>
        <div class="legend-item"><span class="legend-color" style="background:#3b82f6;"></span><span>Assigned (${assigned} · ${aPct}%)</span></div>
        <div class="legend-item"><span class="legend-color" style="background:#f59e0b;"></span><span>Pending (${pending} · ${pPct}%)</span></div>
      </div>
    </div>
  `;
}

function renderAssignmentEnginePage() {
  // 1. Active Weights Text
  const s = Math.round((state.config.skillWeight || 0.40) * 100);
  const w = Math.round((state.config.workloadWeight || 0.30) * 100);
  const a = Math.round((state.config.availabilityWeight || 0.20) * 100);
  const r = Math.round((state.config.reliabilityWeight || 0.10) * 100);

  if ($("engine-active-weights-text")) {
    $("engine-active-weights-text").textContent = `Skill: ${s}% · Load: ${w}% · Avail: ${a}% · Rel: ${r}%`;
  }

  // 2. Pending Tasks Queue
  const pendingTasks = state.tasks.filter(t => t.status === "Pending" || t.status === "Unassigned");
  if ($("engine-queue-count")) $("engine-queue-count").textContent = `${pendingTasks.length} task${pendingTasks.length === 1 ? '' : 's'}`;
  if ($("engine-stat-pending")) $("engine-stat-pending").textContent = pendingTasks.length;

  const availEmployees = state.employees.filter(e => e.available);
  if ($("engine-stat-avail-emp")) $("engine-stat-avail-emp").textContent = availEmployees.length;

  const tbody = $("engine-pending-tasks-tbody");
  if (tbody) {
    if (pendingTasks.length === 0) {
      tbody.innerHTML = `<tr><td colspan="8" class="empty-data-state">No pending tasks in queue. All tasks have been assigned or completed.</td></tr>`;
    } else {
      tbody.innerHTML = pendingTasks.map(t => {
        const risk = calculateTaskDeadlineRisk(t);
        const riskBadge = `<span class="badge ${risk === 'Overdue' ? 'paused' : (risk === 'At Risk' ? 'pending' : 'completed')}">${risk}</span>`;
        return `
          <tr>
            <td class="monospace font-bold">#T-${t.id}</td>
            <td><strong>${escapeHTML(t.title)}</strong></td>
            <td><span class="skill-chip">${escapeHTML(t.requiredSkill)}</span></td>
            <td><span class="priority-tag priority-${(t.priority || 'medium').toLowerCase()}">${escapeHTML(t.priority || 'Medium')}</span></td>
            <td class="monospace">${t.durationHours} hrs</td>
            <td class="monospace">${escapeHTML(t.deadline || 'No deadline')}</td>
            <td>${riskBadge}</td>
            <td>
              <button class="btn btn-sm btn-primary" onclick="window.runAutomaticAssignment()">Assign Now</button>
            </td>
          </tr>
        `;
      }).join("");
    }
  }

  // 3. Latest Results Container
  const resultsContainer = $("engine-latest-results-container");
  const lastResults = state.lastAssignmentResults || [];
  if ($("engine-stat-last-total")) $("engine-stat-last-total").textContent = lastResults.length;
  const lastAssigned = lastResults.filter(r => r.status === "Assigned").length;
  if ($("engine-stat-last-assigned")) $("engine-stat-last-assigned").textContent = lastAssigned;

  if (resultsContainer) {
    if (lastResults.length === 0) {
      const historyCount = state.assignmentsHistory.length;
      resultsContainer.innerHTML = `
        <div style="text-align: center; padding: 32px 16px; color: var(--text-muted);">
          <div style="font-size: 36px; margin-bottom: 8px;">⚙️</div>
          <h4 style="font-size: 15px; font-weight: 700; color: var(--text-main); margin-bottom: 6px;">Assignment Engine Ready</h4>
          <p style="font-size: 13px; max-width: 500px; margin: 0 auto 16px; line-height: 1.4;">
            ${pendingTasks.length > 0 
              ? `There are <strong>${pendingTasks.length} pending task(s)</strong> awaiting evaluation against ${availEmployees.length} available personnel.` 
              : 'Add tasks to the backlog or click below to evaluate all available workspace tasks.'}
          </p>
          <div style="display: inline-flex; gap: 10px;">
            <button class="btn btn-primary" onclick="window.runAutomaticAssignment()">
              ⚡ Run Assignment Engine
            </button>
            ${historyCount > 0 ? `<button class="btn btn-secondary" onclick="window.navigateToPage('manager-reports')">View Past History (${historyCount})</button>` : ''}
          </div>
        </div>
      `;
    } else {
      let cardsHtml = `
        <div class="clean-stat-bar" style="margin-bottom: 16px;">
          <div class="clean-stat-card neutral"><span class="clean-stat-label">Processed</span><div class="clean-stat-val">${lastResults.length}</div></div>
          <div class="clean-stat-card success"><span class="clean-stat-label">Assigned</span><div class="clean-stat-val">${lastAssigned}</div></div>
          <div class="clean-stat-card warning"><span class="clean-stat-label">Unassigned</span><div class="clean-stat-val">${lastResults.length - lastAssigned}</div></div>
        </div>
      `;
      cardsHtml += lastResults.slice(0, 5).map(r => {
        const isAssigned = r.status === "Assigned";
        const candidateCount = (r.eligibleCandidates || []).length;
        const rejectedCount = (r.rejectedCandidates || []).length;
        return `
          <div class="card-panel" style="margin-bottom: 12px; border: 1px solid var(--border); padding: 14px 18px; border-left: 4px solid ${isAssigned ? 'var(--accent-lime-bright)' : 'var(--danger)'};">
            <div style="display: flex; justify-content: space-between; align-items: flex-start; gap: 12px;">
              <div>
                <div style="display: flex; align-items: center; gap: 8px; margin-bottom: 4px;">
                  <strong style="font-size: 14px; color: var(--text-main);">${escapeHTML(r.taskTitle)}</strong>
                  <span class="monospace" style="font-size: 11px; color: var(--text-muted);">#T-${r.taskId}</span>
                  <span class="badge ${isAssigned ? 'completed' : 'paused'}">${escapeHTML(r.status)}</span>
                </div>
                <div style="font-size: 12.5px; color: var(--text-secondary); margin-bottom: 6px;">
                  ${isAssigned 
                    ? `Assigned to <strong>${escapeHTML(r.employeeName)}</strong> · Workload: <strong>${r.workloadBefore}h &rarr; ${r.workloadAfter}h</strong>` 
                    : `<span style="color:var(--danger);font-weight:600;">⚠️ ${escapeHTML(r.explanation || 'No suitable employee met all hard constraints.')}</span>`}
                </div>
                <div style="font-size: 11.5px; color: var(--text-muted);">
                  ${candidateCount} eligible candidate(s) scored · ${rejectedCount} candidate(s) rejected by hard constraints
                </div>
              </div>
              <button class="btn btn-sm btn-secondary" onclick="window.openResultsModalFromEngine()">Decision Detail &rarr;</button>
            </div>
          </div>
        `;
      }).join("");

      if (lastResults.length > 5) {
        cardsHtml += `
          <div style="text-align: center; margin-top: 10px;">
            <button class="btn btn-sm btn-secondary" onclick="window.openResultsModalFromEngine()">View All ${lastResults.length} Decisions</button>
          </div>
        `;
      }
      resultsContainer.innerHTML = cardsHtml;
    }
  }

  const modalBtn = $("engine-view-modal-btn");
  if (modalBtn) {
    modalBtn.onclick = () => window.openResultsModalFromEngine();
  }
}

window.openResultsModalFromEngine = function() {
  if (state.lastAssignmentResults && state.lastAssignmentResults.length > 0) {
    renderAssignmentResultsModal(state.lastAssignmentResults);
  } else {
    showToast("No assignment execution results to display yet. Run Automatic Assignment first.", "info");
  }
};

function renderEmployeesPage() {
  const tbody = $("employees-table-body");
  if (!tbody) return;

  const search = ($("employee-search-input")?.value || "").toLowerCase().trim();
  const skillFilter = $("employee-skill-filter")?.value || "all";
  const availFilter = $("employee-avail-filter")?.value || "all";
  const workloadFilter = $("employee-workload-filter")?.value || "all";

  // Populate skill filter dropdown cleanly
  const allSkills = new Set();
  state.employees.forEach(e => (e.skills || []).forEach(s => allSkills.add(s)));
  const skillSelect = $("employee-skill-filter");
  if (skillSelect) {
    const curSkill = skillSelect.value;
    skillSelect.innerHTML = `<option value="all">All Skills</option>` +
      Array.from(allSkills).sort().map(s => `<option value="${escapeHTML(s)}">${escapeHTML(s)}</option>`).join("");
    if ([...skillSelect.options].some(o => o.value === curSkill)) skillSelect.value = curSkill;
  }

  let filtered = state.employees.filter(emp => {
    if (availFilter !== "all" && String(emp.available) !== availFilter) return false;
    if (skillFilter !== "all" && !(emp.skills || []).some(s => s.equalsIgnoreCase(skillFilter))) return false;
    const load = emp.workloadHours || 0;
    const max = emp.maxWorkload || 40;
    const pct = max > 0 ? Math.round((load / max) * 100) : 0;
    if (workloadFilter === "UNDER_50" && pct >= 50) return false;
    if (workloadFilter === "OPTIMAL" && (pct < 50 || pct >= 85)) return false;
    if (workloadFilter === "HIGH" && pct < 85) return false;
    if (search) {
      const match = String(emp.id).includes(search) ||
                    (emp.name && emp.name.toLowerCase().includes(search)) ||
                    (emp.role && emp.role.toLowerCase().includes(search)) ||
                    (emp.email && emp.email.toLowerCase().includes(search)) ||
                    (emp.username && emp.username.toLowerCase().includes(search)) ||
                    (emp.skills || []).some(s => s.toLowerCase().includes(search));
      if (!match) return false;
    }
    return true;
  });

  if (filtered.length === 0) {
    tbody.innerHTML = `<tr><td colspan="8" class="empty-data-state">No employees matching criteria found. Click "+ Add Employee" or "Bulk Import" to register personnel.</td></tr>`;
    return;
  }

  tbody.innerHTML = filtered.map(emp => {
    const load = emp.workloadHours || 0;
    const max = emp.maxWorkload || 40;
    const pct = Math.min(100, max > 0 ? Math.round((load / max) * 100) : 0);
    const reliability = Math.round((emp.performance || 0.85) * 100);
    const activeTasks = emp.activeTaskCount !== undefined
      ? emp.activeTaskCount
      : state.tasks.filter(t => t.assignedEmployeeId === emp.id && t.status !== "Completed").length;

    const skillsHtml = (emp.skills || []).slice(0, 4).map(s => {
      const prof = (emp.skillProficiencies && emp.skillProficiencies[s]) || "Intermediate";
      return `<span class="skill-prof-group"><span class="skill-name">${escapeHTML(s)}</span><span class="prof-tag ${prof.toLowerCase()}">${prof.charAt(0)}</span></span>`;
    }).join("") + ((emp.skills || []).length > 4 ? `<span class="skill-chip">+${emp.skills.length - 4}</span>` : "");

    const barCls = pct >= 85 ? "danger" : (pct >= 55 ? "warning" : "primary");

    return `
      <tr>
        <td class="monospace"><strong>#EMP-${emp.id}</strong></td>
        <td>
          <div style="display:flex; align-items:center; gap:10px;">
            <div class="avatar-circle" style="width:30px; height:30px; font-size:12px;">${escapeHTML(emp.name.charAt(0).toUpperCase())}</div>
            <div>
              <strong>${escapeHTML(emp.name)}</strong>
              <div style="font-size:11px; color:var(--text-muted);">${escapeHTML(emp.role || "Developer")}</div>
            </div>
          </div>
        </td>
        <td>
          <div class="skill-chips" style="display:flex; flex-wrap:wrap; gap:4px; max-width:260px;">
            ${skillsHtml || '<span style="color:var(--text-muted); font-size:11px;">No skills</span>'}
          </div>
        </td>
        <td style="min-width:155px;">
          <div style="display:flex; justify-content:space-between; font-size:11px; margin-bottom:4px;">
            <span class="monospace"><strong>${load}h</strong> / ${max}h</span>
            <span class="monospace" style="font-weight:700;">${pct}%</span>
          </div>
          <div class="chart-bar-track">
            <div class="chart-bar-fill ${barCls}" style="width:${pct}%;"></div>
          </div>
        </td>
        <td>
          <span class="badge ${emp.available ? "available" : "unavailable"}">
            <span class="badge-dot"></span>${emp.available ? "Available" : "Unavailable"}
          </span>
        </td>
        <td class="monospace"><strong>${reliability}%</strong></td>
        <td class="monospace"><strong>${activeTasks}</strong> tasks</td>
        <td style="text-align:right; white-space:nowrap;">
          <div style="display:inline-flex; gap:6px;">
            <button class="btn btn-sm btn-secondary" onclick="window.openEmployeeDetailModal(${emp.id})">Details</button>
            <button class="btn btn-sm btn-secondary" onclick="window.toggleEmployeeAvailability(${emp.id}, ${!emp.available})">${emp.available ? "Set Unavail." : "Set Avail."}</button>
            <button class="btn-icon" title="Edit Employee" onclick="window.openEditEmployeeModal(${emp.id})">✏️</button>
            <button class="btn-icon" title="Delete Employee" onclick="window.confirmDeleteEmployee(${emp.id}, '${escapeHTML(emp.name)}')">🗑️</button>
          </div>
        </td>
      </tr>
    `;
  }).join("");
}
window.renderEmployeesPage = renderEmployeesPage;

function openEmployeeDetailModal(empId) {
  const emp = state.employees.find(e => e.id === empId);
  if (!emp) return;
  const load = emp.workloadHours || 0;
  const max = emp.maxWorkload || 40;
  const pct = max > 0 ? Math.min(100, Math.round((load / max) * 100)) : 0;
  const reliability = Math.round((emp.performance || 0.85) * 100);
  const empTasks = state.tasks.filter(t => t.assignedEmployeeId === emp.id && t.status !== "Completed");

  if ($("emp-detail-title")) $("emp-detail-title").textContent = `${emp.name} (#EMP-${emp.id})`;
  if ($("emp-detail-subtitle")) $("emp-detail-subtitle").textContent = `${emp.role || "Developer"} · ${emp.available ? "Available for Dispatch" : "Currently Unavailable"}`;

  const skillsHtml = (emp.skills || []).map(s => {
    const prof = (emp.skillProficiencies && emp.skillProficiencies[s]) || "Intermediate";
    return `<span class="skill-prof-group"><span class="skill-name">${escapeHTML(s)}</span><span class="prof-tag ${prof.toLowerCase()}">${escapeHTML(prof)}</span></span>`;
  }).join(" ");

  const taskRows = empTasks.length > 0
    ? empTasks.map(t => `
        <tr>
          <td class="monospace">#${t.id}</td>
          <td><strong>${escapeHTML(t.title)}</strong></td>
          <td><span class="priority-tag priority-${(t.priority || "medium").toLowerCase()}">${escapeHTML(t.priority)}</span></td>
          <td class="monospace">${t.progressPercentage || 0}% (${t.remainingDurationHours ?? t.durationHours}h left)</td>
          <td><span class="badge ${t.status === "In Progress" ? "inprogress" : (t.status === "Paused" ? "paused" : "assigned")}">${escapeHTML(t.status)}</span></td>
        </tr>
      `).join("")
    : `<tr><td colspan="5" class="empty-data-state">No active tasks currently assigned.</td></tr>`;

  if ($("emp-detail-body")) {
    $("emp-detail-body").innerHTML = `
      <div class="stats-grid-4" style="margin-bottom:16px;">
        <div class="stat-card"><div class="stat-label">Workload</div><div class="stat-val monospace" style="font-size:18px;">${load}h / ${max}h</div></div>
        <div class="stat-card"><div class="stat-label">Utilization</div><div class="stat-val monospace" style="font-size:18px;">${pct}%</div></div>
        <div class="stat-card"><div class="stat-label">Reliability</div><div class="stat-val monospace text-success" style="font-size:18px;">${reliability}%</div></div>
        <div class="stat-card"><div class="stat-label">Active Tasks</div><div class="stat-val monospace" style="font-size:18px;">${empTasks.length}</div></div>
      </div>
      <div style="margin-bottom:14px;">
        <div style="font-size:11px; color:var(--text-muted); font-weight:700; text-transform:uppercase; margin-bottom:6px;">Contact &amp; Account</div>
        <div style="font-size:13px;">Email: <strong>${escapeHTML(emp.email || "Not set")}</strong> &nbsp;·&nbsp; Username: <strong class="monospace">${escapeHTML(emp.username || emp.email || "N/A")}</strong></div>
      </div>
      <div style="margin-bottom:16px;">
        <div style="font-size:11px; color:var(--text-muted); font-weight:700; text-transform:uppercase; margin-bottom:6px;">Technical Skills &amp; Proficiencies</div>
        <div style="display:flex; flex-wrap:wrap; gap:6px;">${skillsHtml || "None listed"}</div>
      </div>
      <div>
        <div style="font-size:11px; color:var(--text-muted); font-weight:700; text-transform:uppercase; margin-bottom:6px;">Active Assigned Tasks</div>
        <div class="table-responsive"><table class="custom-table"><thead><tr><th>ID</th><th>Title</th><th>Priority</th><th>Progress</th><th>Status</th></tr></thead><tbody>${taskRows}</tbody></table></div>
      </div>
    `;
  }
  openModal("employee-detail-modal");
}
window.openEmployeeDetailModal = openEmployeeDetailModal;

function setTaskQuickTab(statusVal, btnEl) {
  const filterEl = $("task-status-filter");
  if (filterEl) filterEl.value = statusVal;
  document.querySelectorAll("#tasks-status-tabs .tab-btn").forEach(b => b.classList.remove("active"));
  if (btnEl) btnEl.classList.add("active");
  renderTasksPage();
}
window.setTaskQuickTab = setTaskQuickTab;

function renderTasksPage() {
  const tbody = $("tasks-table-body");
  if (!tbody) return;

  const search = ($("task-search-input")?.value || "").toLowerCase().trim();
  const statusFilter = $("task-status-filter")?.value || "all";
  const priorityFilter = $("task-priority-filter")?.value || "all";
  const skillFilter = $("task-skill-filter")?.value || "all";
  const sortBy = $("task-sort-select")?.value || "priority";

  // Update tab badge counts cleanly from actual state.tasks
  const totalCount = state.tasks.length;
  const pendingCount = state.tasks.filter(t => t.status === "Pending").length;
  const activeCount = state.tasks.filter(t => t.status === "Assigned" || t.status === "In Progress").length;
  const pausedCount = state.tasks.filter(t => t.status === "Paused" || t.status === "PREEMPTED").length;
  const completedCount = state.tasks.filter(t => t.status === "Completed").length;

  if ($("tab-count-all")) $("tab-count-all").textContent = totalCount;
  if ($("tab-count-pending")) $("tab-count-pending").textContent = pendingCount;
  if ($("tab-count-active")) $("tab-count-active").textContent = activeCount;
  if ($("tab-count-paused")) $("tab-count-paused").textContent = pausedCount;
  if ($("tab-count-completed")) $("tab-count-completed").textContent = completedCount;

  // Populate skills filter
  const allSkills = new Set();
  state.tasks.forEach(t => t.requiredSkill && allSkills.add(t.requiredSkill));
  const skillSelect = $("task-skill-filter");
  if (skillSelect) {
    const curSkill = skillSelect.value;
    skillSelect.innerHTML = `<option value="all">All Skills</option>` +
      Array.from(allSkills).sort().map(s => `<option value="${escapeHTML(s)}">${escapeHTML(s)}</option>`).join("");
    if ([...skillSelect.options].some(o => o.value === curSkill)) skillSelect.value = curSkill;
  }

  let filtered = state.tasks.filter(task => {
    if (statusFilter !== "all") {
      if (statusFilter === "ACTIVE") {
        if (task.status !== "Assigned" && task.status !== "In Progress") return false;
      } else if (statusFilter === "Paused") {
        if (task.status !== "Paused" && task.status !== "PREEMPTED") return false;
      } else if (statusFilter.equalsIgnoreCase("Overdue")) {
        if (task.status === "Completed" || calculateTaskDeadlineRisk(task) !== "Overdue") return false;
      } else if (!task.status.equalsIgnoreCase(statusFilter)) {
        return false;
      }
    }
    if (priorityFilter !== "all" && !task.priority.equalsIgnoreCase(priorityFilter)) return false;
    if (skillFilter !== "all" && !task.requiredSkill.equalsIgnoreCase(skillFilter)) return false;
    if (search) {
      const match = String(task.id).includes(search) ||
                    (task.title && task.title.toLowerCase().includes(search)) ||
                    (task.description && task.description.toLowerCase().includes(search)) ||
                    (task.requiredSkill && task.requiredSkill.toLowerCase().includes(search)) ||
                    (task.assignedEmployeeName && task.assignedEmployeeName.toLowerCase().includes(search));
      if (!match) return false;
    }
    return true;
  });

  const prioRank = { critical: 4, high: 3, medium: 2, low: 1 };
  filtered.sort((a, b) => {
    if (sortBy === "aging") {
      return getTaskWaitingInfo(b).score - getTaskWaitingInfo(a).score;
    }
    if (sortBy === "deadline") {
      return (a.deadline || "9999-12-31").localeCompare(b.deadline || "9999-12-31");
    }
    if (sortBy === "newest") {
      return (b.id || 0) - (a.id || 0);
    }
    const pDiff = (prioRank[(b.priority || "medium").toLowerCase()] || 2) - (prioRank[(a.priority || "medium").toLowerCase()] || 2);
    if (pDiff !== 0) return pDiff;
    return (a.deadline || "9999-12-31").localeCompare(b.deadline || "9999-12-31");
  });

  if (filtered.length === 0) {
    tbody.innerHTML = `<tr><td colspan="9" class="empty-data-state">No tasks matching search filters. Create a task or click "Run Automatic Assignment".</td></tr>`;
    return;
  }

  tbody.innerHTML = filtered.map(t => {
    let statusClass = "pending";
    if (t.status === "Assigned") statusClass = "assigned";
    if (t.status === "In Progress") statusClass = "inprogress";
    if (t.status === "Paused" || t.status === "PREEMPTED") statusClass = "paused";
    if (t.status === "Completed") statusClass = "completed";
    if (t.status === "Unassigned") statusClass = "unavailable";

    const prioClass = `priority-${(t.priority || "medium").toLowerCase()}`;
    const progress = t.status === "Completed" ? 100 : (t.progressPercentage || 0);
    const remHours = t.remainingDurationHours !== null && t.remainingDurationHours !== undefined ? t.remainingDurationHours : t.durationHours;
    const waitInfo = getTaskWaitingInfo(t);
    const agingBadgeCls = waitInfo.status === "Critical Aging" ? "critical" : (waitInfo.status === "Attention Required" ? "paused" : (waitInfo.status === "Aging" ? "pending" : "completed"));

    return `
      <tr>
        <td class="monospace"><strong>#${t.id}</strong></td>
        <td>
          <strong>${escapeHTML(t.title)}</strong>
          ${t.description ? `<div style="font-size:11px; color:var(--text-muted); max-width:250px; white-space:nowrap; overflow:hidden; text-overflow:ellipsis;">${escapeHTML(t.description)}</div>` : ""}
          <div style="margin-top:3px;"><span class="skill-chip">${escapeHTML(t.requiredSkill)}</span></div>
        </td>
        <td><span class="priority-tag ${prioClass}">${escapeHTML(t.priority)}</span></td>
        <td class="monospace"><strong>${t.durationHours}h</strong> / ${remHours}h</td>
        <td>
          <div class="progress-inline">
            <div class="chart-bar-track" style="width:54px;">
              <div class="chart-bar-fill primary" style="width:${progress}%;"></div>
            </div>
            <span class="monospace" style="font-size:11px;">${progress}%</span>
          </div>
        </td>
        <td>
          <div style="font-size:12px;">${escapeHTML(t.deadline || "Not set")}</div>
          <div style="display:flex; gap:4px; flex-wrap:wrap; margin-top:4px;">
            ${renderDeadlineRiskBadge(t)}
            ${t.status === "Pending" ? `<span class="badge ${agingBadgeCls}" style="font-size:10px;">${escapeHTML(waitInfo.status)} · ${waitInfo.score}</span>` : ""}
          </div>
        </td>
        <td>
          ${t.assignedEmployeeName ? `<strong>${escapeHTML(t.assignedEmployeeName)}</strong>` : `<span style="color:var(--danger); font-weight:600;">Unassigned</span>${getUnassignedReasonSnippet(t.id)}`}
        </td>
        <td>
          <span class="badge ${statusClass}"><span class="badge-dot"></span>${escapeHTML(t.status)}</span>
        </td>
        <td style="text-align:right; white-space:nowrap;">
          <div style="display:inline-flex; gap:6px;">
            <button class="btn btn-sm btn-secondary" title="View Task Details" onclick="window.openTaskDetailModal(${t.id})">Details</button>
            <button class="btn btn-sm btn-secondary" title="Reassign Task" onclick="window.openReassignModalForTask(${t.id})">⇄</button>
            <button class="btn-icon" title="Edit Task" onclick="window.openEditTaskModal(${t.id})">✏️</button>
            <button class="btn-icon" title="Delete Task" onclick="window.confirmDeleteTask(${t.id}, '${escapeHTML(t.title)}')">🗑️</button>
          </div>
        </td>
      </tr>
    `;
  }).join("");
}
window.renderTasksPage = renderTasksPage;

function openTaskDetailModal(taskId) {
  const t = state.tasks.find(x => x.id === taskId);
  if (!t) return;
  const waitInfo = getTaskWaitingInfo(t);
  const progress = t.status === "Completed" ? 100 : (t.progressPercentage || 0);
  const remHours = t.remainingDurationHours !== null && t.remainingDurationHours !== undefined ? t.remainingDurationHours : t.durationHours;
  const logs = (state.assignmentsHistory || []).filter(a => a.taskId === taskId).slice(0, 8);

  if ($("task-detail-title")) $("task-detail-title").textContent = `Task #${t.id}: ${t.title}`;
  if ($("task-detail-subtitle")) $("task-detail-subtitle").textContent = `${t.priority} Priority · Required Skill: ${t.requiredSkill} · Status: ${t.status}`;

  const logRows = logs.length > 0
    ? logs.map(a => `
        <tr>
          <td>${formatDate(a.assignmentTime)}</td>
          <td>${a.previousEmployeeName ? `${escapeHTML(a.previousEmployeeName)} &rarr; ` : ""}${escapeHTML(a.employeeName || "Unassigned")}</td>
          <td><span class="badge ${a.outcome === "SUCCESS" || a.outcome === "COMPLETED" ? "completed" : (a.outcome === "PREEMPTED" ? "paused" : "pending")}">${escapeHTML(a.statusTransition || a.outcome)}</span></td>
          <td style="font-size:12px;">${escapeHTML(a.reason || "-")}</td>
        </tr>
      `).join("")
    : `<tr><td colspan="4" class="empty-data-state">No lifecycle events recorded yet for this task.</td></tr>`;

  if ($("task-detail-body")) {
    $("task-detail-body").innerHTML = `
      <div class="stats-grid-4" style="margin-bottom:16px;">
        <div class="stat-card"><div class="stat-label">Assignee</div><div style="font-size:14px; font-weight:700; margin-top:4px;">${escapeHTML(t.assignedEmployeeName || "Unassigned")}</div></div>
        <div class="stat-card"><div class="stat-label">Progress</div><div class="stat-val monospace" style="font-size:18px;">${progress}%</div></div>
        <div class="stat-card"><div class="stat-label">Est. / Remaining</div><div class="stat-val monospace" style="font-size:18px;">${t.durationHours}h / ${remHours}h</div></div>
        <div class="stat-card"><div class="stat-label">Aging Score</div><div class="stat-val monospace" style="font-size:18px;">${waitInfo.score} (${escapeHTML(waitInfo.status)})</div></div>
      </div>
      <div style="margin-bottom:14px; font-size:13px; color:var(--text-secondary);">
        <strong>Description:</strong> ${escapeHTML(t.description || "No description provided.")}
      </div>
      <div style="margin-bottom:14px; font-size:12px; color:var(--text-muted); display:flex; gap:16px; flex-wrap:wrap;">
        <span>Created: <strong>${formatDate(t.createdAt)}</strong></span>
        <span>Deadline: <strong>${escapeHTML(t.deadline || "Not set")}</strong></span>
        <span>Waiting Time: <strong>${escapeHTML(waitInfo.formatted)}</strong></span>
        ${t.reassignmentDeadline ? `<span>Reassignment Countdown: <strong style="color:var(--danger);">${escapeHTML(formatCountdownFromDeadline(t.reassignmentDeadline, t.status))}</strong></span>` : ""}
      </div>
      <div>
        <div style="font-size:11px; color:var(--text-muted); font-weight:700; text-transform:uppercase; margin-bottom:6px;">Task Ownership &amp; Audit History</div>
        <div class="table-responsive"><table class="custom-table"><thead><tr><th>Timestamp</th><th>Employee</th><th>Transition / Outcome</th><th>Reason</th></tr></thead><tbody>${logRows}</tbody></table></div>
      </div>
    `;
  }
  openModal("task-detail-modal");
}
window.openTaskDetailModal = openTaskDetailModal;

function renderWorkforceMonitoring() {
  const tbody = $("workforce-roster-body");
  const available = state.employees.filter(e => e.available).length;
  const busy = state.employees.filter(e => e.available && e.workloadHours > 0).length;
  const atCapacity = state.employees.filter(e => e.available && e.workloadHours >= e.maxWorkload).length;
  const unavailable = state.employees.filter(e => !e.available).length;

  $("wf-stat-available").textContent = available;
  $("wf-stat-busy").textContent = busy;
  $("wf-stat-at-capacity").textContent = atCapacity;
  $("wf-stat-unavailable").textContent = unavailable;

  if (state.employees.length === 0) {
    tbody.innerHTML = `<tr><td colspan="8" class="empty-data-state">No workforce personnel registered in system.</td></tr>`;
    return;
  }

  tbody.innerHTML = state.employees.map(emp => {
    const load = emp.workloadHours || 0;
    const max = emp.maxWorkload || 40;
    const pct = Math.min(100, Math.round((load / max) * 100));
    const remaining = Math.max(0, max - load);

    return `
      <tr>
        <td>
          <div style="display:flex; align-items:center; gap:10px;">
            <div class="user-avatar" style="width:28px; height:28px; font-size:11px;">${escapeHTML(emp.name.charAt(0))}</div>
            <div>
              <strong>${escapeHTML(emp.name)}</strong>
              <div style="font-size:11px; color:var(--text-muted);">${escapeHTML(emp.email || "")}</div>
            </div>
          </div>
        </td>
        <td>${escapeHTML(emp.role)}</td>
        <td><div class="skill-chips">${(emp.skills || []).map(s => `<span class="skill-chip">${escapeHTML(s)}</span>`).join("")}</div></td>
        <td>
          <span class="badge ${emp.available ? "available" : "unavailable"}">
            <span class="badge-dot"></span>${emp.available ? "Available" : "Unavailable"}
          </span>
        </td>
        <td>
          <div style="font-weight:600;">${load}h / ${max}h</div>
          <div class="chart-bar-track" style="width:120px; height:6px; margin-top:4px;">
            <div class="chart-bar-fill ${pct > 80 ? "danger" : (pct > 50 ? "warning" : "success")}" style="width: ${pct}%;"></div>
          </div>
        </td>
        <td><strong>${pct}%</strong></td>
        <td><span style="color:${remaining > 0 ? "var(--success)" : "var(--danger)"}; font-weight:700;">${remaining} hrs</span></td>
        <td>
          <button class="btn btn-sm btn-secondary" onclick="window.toggleEmployeeAvailability(${emp.id}, ${!emp.available})">
            ${emp.available ? "Set Offline" : "Set Active"}
          </button>
        </td>
      </tr>
    `;
  }).join("");
}

function renderManagerEmergencies() {
  const tbody = $("emergencies-table-body");
  if (!tbody) return;

  const search = ($("emergency-search-input")?.value || "").toLowerCase().trim();
  const statusFilter = ($("emergency-status-filter")?.value || "ALL").toUpperCase();
  const dateFilter = $("emergency-date-filter")?.value || "";

  let filtered = (state.emergencies || []).filter(em => {
    if (statusFilter !== "ALL" && (em.status || "").toUpperCase() !== statusFilter) return false;
    if (dateFilter && !(em.createdAt || "").startsWith(dateFilter)) return false;
    if (search) {
      const hay = `${em.id} ${em.employeeId} ${em.employeeName || ""} ${em.type || ""} ${em.description || ""} ${em.taskTitle || ""}`.toLowerCase();
      if (!hay.includes(search)) return false;
    }
    return true;
  });

  if (filtered.length === 0) {
    tbody.innerHTML = `<tr><td colspan="9" class="empty-data-state">No emergency reports match the selected filters.</td></tr>`;
    return;
  }

  tbody.innerHTML = filtered.map(em => {
    let statusBadge = `<span class="badge pending">OPEN</span>`;
    if (em.status === "ACKNOWLEDGED") statusBadge = `<span class="badge inprogress">ACKNOWLEDGED</span>`;
    if (em.status === "RESOLVED") statusBadge = `<span class="badge completed">RESOLVED</span>`;

    const emp = state.employees.find(e => e.id === em.employeeId);
    const availBadge = emp
      ? `<span class="badge ${emp.available ? "available" : "unavailable"}" style="font-size:10px;">${emp.available ? "Available" : "Unavailable"}</span>`
      : `<span class="badge unavailable" style="font-size:10px;">Unknown</span>`;

    const affectedTasks = state.tasks.filter(t =>
      (em.taskId && t.id === em.taskId) ||
      (t.originalEmployeeId === em.employeeId && (t.reassignmentReason === "EMERGENCY" || t.status === "Paused")) ||
      (t.assignedEmployeeId === em.employeeId && t.status !== "Completed")
    ).slice(0, 3);

    const affectedHtml = affectedTasks.length > 0
      ? affectedTasks.map(t => `
          <div style="font-size:11.5px; margin-bottom:4px;">
            <strong>#${t.id}</strong> ${escapeHTML(t.title)}
            <span class="priority-tag priority-${(t.priority || "medium").toLowerCase()}" style="font-size:9px; padding:1px 5px;">${escapeHTML(t.priority)}</span>
            <div style="font-size:10.5px; color:var(--text-muted);">DL: ${escapeHTML(t.deadline || "N/A")} · ${t.progressPercentage || 0}% saved</div>
          </div>
        `).join("")
      : `<span style="font-size:12px; color:var(--text-muted);">${em.taskTitle ? escapeHTML(em.taskTitle) : "General Availability"}</span>`;

    const primaryTask = affectedTasks[0] || (em.taskId ? state.tasks.find(t => t.id === em.taskId) : null);
    const replName = primaryTask && primaryTask.replacementEmployeeName
      ? primaryTask.replacementEmployeeName
      : (primaryTask && primaryTask.assignedEmployeeId && primaryTask.assignedEmployeeId !== em.employeeId ? primaryTask.assignedEmployeeName : null);

    let policyHtml = "";
    if (em.reassignmentPolicy === "IMMEDIATE") {
      policyHtml = `<div style="font-size:11px; color:var(--danger); font-weight:600;">⚡ Immediate</div>`;
    } else if (em.reassignmentPolicy === "GRACE_WAIT") {
      policyHtml = `<div style="font-size:11px; color:var(--accent-amber); font-weight:600;">⏱️ Grace (${em.graceWaitMinutes || 30}m)</div>`;
    }

    return `
      <tr>
        <td>
          <div><strong>#${em.id}</strong> · ${escapeHTML(em.employeeName || "Employee #" + em.employeeId)}</div>
          <div class="monospace" style="font-size:11px; color:var(--text-muted);">#EMP-${em.employeeId}</div>
        </td>
        <td>
          <span class="badge unavailable">${escapeHTML(em.type)}</span>
          <div style="font-size:11.5px; color:var(--text-secondary); margin-top:4px; max-width:200px; white-space:normal;">${escapeHTML(em.description)}</div>
        </td>
        <td>
          ${availBadge}
          <div style="font-size:11px; color:var(--text-muted); margin-top:4px;">Return: <strong>${escapeHTML(em.expectedUnavailability || "Indefinite")}</strong></div>
        </td>
        <td>${affectedHtml}</td>
        <td>
          ${policyHtml}
          <div style="font-size:11.5px; margin-top:3px;">
            ${replName ? `<span style="color:var(--primary); font-weight:600;">&rarr; ${escapeHTML(replName)}</span>` : `<span style="color:var(--text-muted);">${primaryTask ? escapeHTML(primaryTask.preemptionDisplayStatus || primaryTask.status) : "-"}</span>`}
          </div>
        </td>
        <td style="max-width:190px; white-space:normal; font-size:11.5px; color:var(--text-secondary);">
          ${em.managerResponse ? escapeHTML(em.managerResponse) : `<span style="color:var(--text-muted);">-</span>`}
        </td>
        <td class="monospace" style="font-size:11px;">${formatDate(em.createdAt)}</td>
        <td>${statusBadge}</td>
        <td style="text-align:right; white-space:nowrap;">
          <div style="display:inline-flex; gap:6px;">
            <button class="btn btn-sm btn-secondary" onclick="window.openEmergencyDetailModal(${em.id})">Details</button>
            <button class="btn btn-sm btn-secondary" onclick="window.openEmployeeDetailModal(${em.employeeId})">Profile</button>
            ${em.status === "OPEN" ? `<button class="btn btn-sm btn-secondary" onclick="window.acknowledgeEmergency(${em.id})">Acknowledge</button>` : ""}
            ${em.status !== "RESOLVED" ? `<button class="btn btn-sm btn-primary" onclick="window.openResolveEmergencyModal(${em.id}, '${escapeHTML(em.employeeName || "Employee")}')">Resolve</button>` : ""}
          </div>
        </td>
      </tr>
    `;
  }).join("");
}
window.renderManagerEmergencies = renderManagerEmergencies;

function openEmergencyDetailModal(emId) {
  const em = (state.emergencies || []).find(x => x.id === emId);
  if (!em) return;
  const emp = state.employees.find(e => e.id === em.employeeId);
  const affectedTasks = state.tasks.filter(t =>
    (em.taskId && t.id === em.taskId) ||
    t.originalEmployeeId === em.employeeId ||
    (t.assignedEmployeeId === em.employeeId && t.status !== "Completed")
  );
  const historyRows = (state.assignmentsHistory || []).filter(a =>
    a.previousEmployeeId === em.employeeId || a.employeeId === em.employeeId
  ).slice(0, 8);

  if ($("em-detail-title")) $("em-detail-title").textContent = `Emergency Report #${em.id} · ${em.employeeName || "Employee #" + em.employeeId}`;
  if ($("em-detail-subtitle")) $("em-detail-subtitle").textContent = `${em.type} · Status: ${em.status} · Submitted ${formatDate(em.createdAt)}`;

  const taskRows = affectedTasks.length > 0
    ? affectedTasks.map(t => `
        <tr>
          <td class="monospace">#${t.id}</td>
          <td><strong>${escapeHTML(t.title)}</strong></td>
          <td><span class="priority-tag priority-${(t.priority || "medium").toLowerCase()}">${escapeHTML(t.priority)}</span></td>
          <td class="monospace">${escapeHTML(t.deadline || "N/A")}</td>
          <td class="monospace">${t.progressPercentage || 0}% (${t.remainingDurationHours ?? t.durationHours}h left)</td>
          <td>${escapeHTML(t.replacementEmployeeName || t.assignedEmployeeName || "Queued")}</td>
        </tr>
      `).join("")
    : `<tr><td colspan="6" class="empty-data-state">No tasks linked to this emergency report.</td></tr>`;

  const auditRows = historyRows.length > 0
    ? historyRows.map(a => `
        <tr>
          <td class="monospace" style="font-size:11px;">${formatDate(a.assignmentTime)}</td>
          <td>#${a.taskId || "-"} ${escapeHTML(a.taskTitle || "")}</td>
          <td>${escapeHTML(a.statusTransition || a.outcome)}</td>
          <td style="font-size:11.5px;">${escapeHTML(a.reason || "-")}</td>
        </tr>
      `).join("")
    : `<tr><td colspan="4" class="empty-data-state">No emergency reassignment audit entries yet.</td></tr>`;

  if ($("em-detail-body")) {
    $("em-detail-body").innerHTML = `
      <div class="stats-grid-4" style="margin-bottom:14px;">
        <div class="stat-card"><div class="stat-label">Employee</div><div style="font-size:14px; font-weight:700; margin-top:4px;">${escapeHTML(em.employeeName || "#" + em.employeeId)}</div></div>
        <div class="stat-card"><div class="stat-label">Availability</div><div style="font-size:14px; font-weight:700; margin-top:4px; color:${emp && emp.available ? "var(--success)" : "var(--danger)"};">${emp && emp.available ? "Available" : "Unavailable"}</div></div>
        <div class="stat-card"><div class="stat-label">Expected Return</div><div style="font-size:14px; font-weight:700; margin-top:4px;">${escapeHTML(em.expectedUnavailability || "Indefinite")}</div></div>
        <div class="stat-card"><div class="stat-label">Policy</div><div style="font-size:14px; font-weight:700; margin-top:4px;">${escapeHTML(em.reassignmentPolicy || "IMMEDIATE")}</div></div>
      </div>
      <div style="background:#f8fafc; border:1px solid var(--border); border-radius:6px; padding:12px; margin-bottom:14px; font-size:13px;">
        <div><strong>Reason / Description:</strong> ${escapeHTML(em.description)}</div>
        <div style="margin-top:6px;"><strong>Manager Remarks:</strong> ${escapeHTML(em.managerResponse || "Pending manager remarks")}</div>
      </div>
      <div style="margin-bottom:14px;">
        <div style="font-size:11px; color:var(--text-muted); font-weight:700; text-transform:uppercase; margin-bottom:6px;">Affected Tasks &amp; Reassignment Status</div>
        <div class="table-responsive"><table class="custom-table"><thead><tr><th>ID</th><th>Task</th><th>Priority</th><th>Deadline</th><th>Checkpoint</th><th>Replacement</th></tr></thead><tbody>${taskRows}</tbody></table></div>
      </div>
      <div>
        <div style="font-size:11px; color:var(--text-muted); font-weight:700; text-transform:uppercase; margin-bottom:6px;">Emergency Action History</div>
        <div class="table-responsive"><table class="custom-table"><thead><tr><th>Timestamp</th><th>Task</th><th>Transition</th><th>Details</th></tr></thead><tbody>${auditRows}</tbody></table></div>
      </div>
    `;
  }
  openModal("emergency-detail-modal");
}
window.openEmergencyDetailModal = openEmergencyDetailModal;

// =========================================================================
// REPORTS & COMPLIANT PDF EXPORT
// =========================================================================

function populateReportEmployeeFilter() {
  const sel = $("report-employee-filter");
  if (!sel) return;
  const currentVal = sel.value;
  sel.innerHTML = `<option value="ALL">All Personnel</option>` +
    state.employees.map(e => `<option value="${e.id}">${escapeHTML(e.name)} (${escapeHTML(e.role || "Developer")})</option>`).join("");
  if (currentVal) sel.value = currentVal;
}

async function renderReportsAndHistory() {
  populateReportEmployeeFilter();
  await fetchReportData();
}

async function fetchReportData() {
  const type = $("report-type-select") ? $("report-type-select").value : "HISTORY";
  const status = $("report-status-filter") ? $("report-status-filter").value : "ALL";
  const priority = $("report-priority-filter") ? $("report-priority-filter").value : "ALL";
  const employeeId = $("report-employee-filter") ? $("report-employee-filter").value : "ALL";
  const startDate = $("report-start-date") ? $("report-start-date").value : "";
  const endDate = $("report-end-date") ? $("report-end-date").value : "";

  try {
    let url = `/reports/data?type=${encodeURIComponent(type)}&status=${encodeURIComponent(status)}&priority=${encodeURIComponent(priority)}&employeeId=${encodeURIComponent(employeeId)}`;
    if (startDate) url += `&startDate=${encodeURIComponent(startDate)}`;
    if (endDate) url += `&endDate=${encodeURIComponent(endDate)}`;

    const data = await apiRequest(url);
    if (data) {
      state.currentReportData = data;
      renderReportPreviewTable(data);
    }
  } catch (err) {
    console.error("Failed to load report data:", err);
    showToast("Error loading report data: " + err.message, "danger");
  }
}

function resetReportFilters() {
  if ($("report-type-select")) $("report-type-select").value = "HISTORY";
  if ($("report-status-filter")) $("report-status-filter").value = "ALL";
  if ($("report-priority-filter")) $("report-priority-filter").value = "ALL";
  if ($("report-employee-filter")) $("report-employee-filter").value = "ALL";
  if ($("report-start-date")) $("report-start-date").value = "";
  if ($("report-end-date")) $("report-end-date").value = "";

  showToast("Report filters reset to default.", "info");
  fetchReportData();
}
window.resetReportFilters = resetReportFilters;

function renderReportPreviewTable(reportData) {
  const metrics = reportData.metrics || {};
  const totalRecs = reportData.totalRecords !== undefined ? reportData.totalRecords : (reportData.records || []).length;

  const totalMetric = metrics.totalTasks !== undefined ? metrics.totalTasks
    : (metrics.totalAssignments !== undefined ? metrics.totalAssignments : totalRecs);
  const rawRate = metrics.assignmentRate !== undefined ? metrics.assignmentRate : metrics.successRate;

  if ($("report-total-assignments")) $("report-total-assignments").textContent = totalMetric;
  if ($("report-success-rate")) {
    $("report-success-rate").textContent = (totalRecs > 0 && rawRate !== null && rawRate !== undefined)
      ? `${rawRate}%`
      : "No data available";
  }
  if ($("report-reassignment-count")) {
    $("report-reassignment-count").textContent = metrics.incidentCount !== undefined ? metrics.incidentCount : (metrics.reassignments || 0);
  }
  if ($("report-avg-utilization")) {
    $("report-avg-utilization").textContent = metrics.workforceUtilization !== null && metrics.workforceUtilization !== undefined
      ? `${metrics.workforceUtilization}%`
      : "No data available";
  }

  if ($("report-preview-table-title")) $("report-preview-table-title").textContent = `Live Report Preview: ${escapeHTML(reportData.reportTitle || "Operations Report")}`;
  if ($("report-row-count-badge")) $("report-row-count-badge").textContent = `${totalRecs} RECORDS`;

  const thead = $("report-table-head");
  const tbody = $("history-table-body");
  const records = reportData.records || [];

  if (records.length === 0) {
    tbody.innerHTML = `<tr><td colspan="7" class="empty-data-state">No matching records found for current filters.</td></tr>`;
    return;
  }

  const type = reportData.reportType;
  if (type === "WORKFORCE" || type === "WORKLOAD") {
    thead.innerHTML = `<tr><th>ID</th><th>Employee Name</th><th>Role</th><th>Status</th><th>Workload / Max</th><th>Utilization</th><th>Skills &amp; Proficiencies</th></tr>`;
    tbody.innerHTML = records.map(r => `
      <tr>
        <td class="monospace">#EMP-${r.id}</td>
        <td><strong>${escapeHTML(r.name)}</strong></td>
        <td>${escapeHTML(r.role || "Developer")}</td>
        <td><span class="badge ${r.status === 'Available' ? 'completed' : 'pending'}">${escapeHTML(r.status)}</span></td>
        <td class="monospace"><strong>${r.workloadHours}h</strong> / ${r.maxWorkload}h</td>
        <td class="monospace font-bold">${r.utilization}%</td>
        <td>${escapeHTML(r.skills)}</td>
      </tr>
    `).join("");
  } else if (type === "INCIDENTS") {
    thead.innerHTML = `<tr><th>ID</th><th>Timestamp</th><th>Employee</th><th>Type</th><th>Affected Task</th><th>Duration</th><th>Status</th></tr>`;
    tbody.innerHTML = records.map(r => `
      <tr>
        <td class="monospace">#INC-${r.id}</td>
        <td>${formatDate(r.timestamp)}</td>
        <td><strong>${escapeHTML(r.employee)}</strong></td>
        <td><span class="skill-chip">${escapeHTML(r.type)}</span></td>
        <td>${escapeHTML(r.affectedTask)}</td>
        <td class="monospace">${escapeHTML(r.expectedDuration)}</td>
        <td><span class="badge ${r.status === 'RESOLVED' ? 'completed' : 'paused'}">${escapeHTML(r.status)}</span></td>
      </tr>
    `).join("");
  } else {
    thead.innerHTML = `<tr><th>Timestamp</th><th>Task Title</th><th>Employee</th><th>Workload Delta</th><th>Algorithm</th><th>Outcome</th><th>Reason / Details</th></tr>`;
    tbody.innerHTML = records.map(r => `
      <tr>
        <td>${formatDate(r.timestamp)}</td>
        <td><strong>${escapeHTML(r.taskTitle)}</strong></td>
        <td>${escapeHTML(r.employee || "Unassigned")}</td>
        <td class="monospace">${escapeHTML(r.workloadDelta || "-")}</td>
        <td><span class="skill-chip">${escapeHTML(r.algorithm || "Greedy Heuristic")}</span></td>
        <td><span class="badge ${r.outcome === 'SUCCESS' || r.outcome === 'Completed' || r.outcome === 'Assigned' ? 'completed' : 'pending'}">${escapeHTML(r.outcome)}</span></td>
        <td style="max-width:320px; white-space:normal; font-size:12px;">${escapeHTML(r.reason || "")}</td>
      </tr>
    `).join("");
  }
}

async function downloadOfficialPdfReport() {
  const type = $("report-type-select") ? $("report-type-select").value : "HISTORY";
  const status = $("report-status-filter") ? $("report-status-filter").value : "ALL";
  const priority = $("report-priority-filter") ? $("report-priority-filter").value : "ALL";
  const employeeId = $("report-employee-filter") ? $("report-employee-filter").value : "ALL";
  const startDate = $("report-start-date") ? $("report-start-date").value : "";
  const endDate = $("report-end-date") ? $("report-end-date").value : "";

  showToast(`Generating official ${type} PDF report...`, "info");

  try {
    const authHeader = state.currentUser ? state.currentUser.authHeader : "Basic " + btoa("manager:manager123");
    let url = `${API_BASE}/reports/pdf?type=${encodeURIComponent(type)}&status=${encodeURIComponent(status)}&priority=${encodeURIComponent(priority)}&employeeId=${encodeURIComponent(employeeId)}`;
    if (startDate) url += `&startDate=${encodeURIComponent(startDate)}`;
    if (endDate) url += `&endDate=${encodeURIComponent(endDate)}`;

    const response = await fetch(url, {
      method: "GET",
      headers: {
        "Authorization": authHeader
      }
    });

    if (!response.ok) {
      throw new Error(`Server returned HTTP ${response.status}`);
    }

    const blob = await response.blob();
    const blobUrl = window.URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = blobUrl;
    a.download = `TaskFlow_${type}_Report_${new Date().toISOString().slice(0, 10)}.pdf`;
    document.body.appendChild(a);
    a.click();
    document.body.removeChild(a);
    window.URL.revokeObjectURL(blobUrl);

    showToast(`Official ${type} PDF Report generated and downloaded successfully.`, "success");
  } catch (err) {
    showToast("PDF generation failed: " + err.message, "danger");
  }
}

// =========================================================================
// SETTINGS: ASSIGNMENT ENGINE CONFIGURATION & DEMO RESET
// =========================================================================

async function fetchAssignmentConfig() {
  try {
    const data = await apiRequest("/config/assignment");
    if (data) {
      state.config = {
        skillWeight: data.skillWeight || 0.40,
        workloadWeight: data.workloadWeight || 0.30,
        availabilityWeight: data.availabilityWeight || 0.20,
        reliabilityWeight: data.reliabilityWeight || 0.10,
        agingThresholdCriticalMinutes: data.agingThresholdCriticalMinutes || 15,
        agingThresholdHighHours: data.agingThresholdHighHours || 2,
        agingThresholdMediumHours: data.agingThresholdMediumHours || 24,
        agingThresholdLowHours: data.agingThresholdLowHours || 72,
        preemptionTimeoutMinutes: data.preemptionTimeoutMinutes || 30,
        defaultMaxEmployeeWorkload: data.defaultMaxEmployeeWorkload || 40,
        allowPriorityPromotion: !!data.allowPriorityPromotion,
        maxAgingScoreCap: data.maxAgingScoreCap || 100,
        maxPreemptionProgressPercent: data.maxPreemptionProgressPercent || 85,
        emergencyImmediateReassignment: data.emergencyImmediateReassignment !== false,
        autoResumeOnAvailability: data.autoResumeOnAvailability !== false,
        enableDeadlineAlerts: data.enableDeadlineAlerts !== false,
        enableAgingAlerts: data.enableAgingAlerts !== false,
        upcomingDeadlineWindowHours: data.upcomingDeadlineWindowHours || 24,
        lastUpdatedAt: data.lastUpdatedAt,
        lastUpdatedBy: data.lastUpdatedBy
      };
      updateConfigUIFromState();
    }
  } catch (err) {
    console.error("Failed to load assignment config:", err);
  }
}

function updateConfigUIFromState() {
  const s = Math.round(state.config.skillWeight * 100);
  const w = Math.round(state.config.workloadWeight * 100);
  const a = Math.round(state.config.availabilityWeight * 100);
  const r = Math.round(state.config.reliabilityWeight * 100);

  if ($("config-skill-slider")) $("config-skill-slider").value = s;
  if ($("config-workload-slider")) $("config-workload-slider").value = w;
  if ($("config-avail-slider")) $("config-avail-slider").value = a;
  if ($("config-rel-slider")) $("config-rel-slider").value = r;

  // SLA Threshold & Governance inputs
  if ($("config-sla-critical")) $("config-sla-critical").value = state.config.agingThresholdCriticalMinutes || 15;
  if ($("config-sla-high")) $("config-sla-high").value = state.config.agingThresholdHighHours || 2;
  if ($("config-sla-medium")) $("config-sla-medium").value = state.config.agingThresholdMediumHours || 24;
  if ($("config-sla-low")) $("config-sla-low").value = state.config.agingThresholdLowHours || 72;
  if ($("config-preemption-timeout")) $("config-preemption-timeout").value = state.config.preemptionTimeoutMinutes || 30;
  if ($("preempted-configured-timeout")) $("preempted-configured-timeout").textContent = state.config.preemptionTimeoutMinutes || 30;
  if ($("config-default-max-workload")) $("config-default-max-workload").value = state.config.defaultMaxEmployeeWorkload || 40;
  if ($("config-max-preempt-progress")) $("config-max-preempt-progress").value = state.config.maxPreemptionProgressPercent || 85;
  if ($("config-aging-cap")) $("config-aging-cap").value = state.config.maxAgingScoreCap || 100;
  if ($("config-deadline-window-hours")) $("config-deadline-window-hours").value = state.config.upcomingDeadlineWindowHours || 24;
  if ($("config-allow-promotion")) $("config-allow-promotion").checked = !!state.config.allowPriorityPromotion;
  if ($("config-emergency-immediate")) $("config-emergency-immediate").checked = state.config.emergencyImmediateReassignment !== false;
  if ($("config-auto-resume")) $("config-auto-resume").checked = state.config.autoResumeOnAvailability !== false;
  if ($("config-enable-deadline-alerts")) $("config-enable-deadline-alerts").checked = state.config.enableDeadlineAlerts !== false;
  if ($("config-enable-aging-alerts")) $("config-enable-aging-alerts").checked = state.config.enableAgingAlerts !== false;

  if ($("config-last-updated")) $("config-last-updated").textContent = state.config.lastUpdatedAt ? formatDate(state.config.lastUpdatedAt) : "System Default";
  if ($("config-updated-by")) $("config-updated-by").textContent = state.config.lastUpdatedBy || "system";

  recalculateWeightsUI();
}

function recalculateWeightsUI() {
  if (!$("config-skill-slider")) return;
  const s = parseInt($("config-skill-slider").value, 10) || 0;
  const w = parseInt($("config-workload-slider").value, 10) || 0;
  const a = parseInt($("config-avail-slider").value, 10) || 0;
  const r = parseInt($("config-rel-slider").value, 10) || 0;

  // Badges
  if ($("config-skill-badge")) $("config-skill-badge").textContent = `${s}%`;
  if ($("config-workload-badge")) $("config-workload-badge").textContent = `${w}%`;
  if ($("config-avail-badge")) $("config-avail-badge").textContent = `${a}%`;
  if ($("config-rel-badge")) $("config-rel-badge").textContent = `${r}%`;

  // Legend
  if ($("legend-skill-val")) $("legend-skill-val").textContent = `${s}%`;
  if ($("legend-workload-val")) $("legend-workload-val").textContent = `${w}%`;
  if ($("legend-avail-val")) $("legend-avail-val").textContent = `${a}%`;
  if ($("legend-rel-val")) $("legend-rel-val").textContent = `${r}%`;

  // Visual Distribution Bar
  if ($("config-dist-skill")) {
    $("config-dist-skill").style.width = `${s}%`;
    $("config-dist-skill").title = `Skill Match: ${s}%`;
    $("config-dist-skill").innerHTML = s > 7 ? `<span>Skill ${s}%</span>` : "";
  }
  if ($("config-dist-workload")) {
    $("config-dist-workload").style.width = `${w}%`;
    $("config-dist-workload").title = `Workload Balance: ${w}%`;
    $("config-dist-workload").innerHTML = w > 7 ? `<span>Workload ${w}%</span>` : "";
  }
  if ($("config-dist-avail")) {
    $("config-dist-avail").style.width = `${a}%`;
    $("config-dist-avail").title = `Availability: ${a}%`;
    $("config-dist-avail").innerHTML = a > 7 ? `<span>Avail ${a}%</span>` : "";
  }
  if ($("config-dist-rel")) {
    $("config-dist-rel").style.width = `${r}%`;
    $("config-dist-rel").title = `Reliability: ${r}%`;
    $("config-dist-rel").innerHTML = r > 7 ? `<span>Rel ${r}%</span>` : "";
  }

  const total = s + w + a + r;
  const alertEl = $("config-validation-alert");
  const saveBtn = $("config-save-btn");
  const totalBadge = $("config-total-weight-badge");

  if (total === 100) {
    if (alertEl) {
      alertEl.className = "config-val-pill valid";
      alertEl.textContent = "TOTAL: 100% (BALANCED & VALID)";
    }
    if (totalBadge) {
      totalBadge.textContent = "100% (BALANCED)";
      totalBadge.style.color = "var(--accent-lime-bright)";
    }
    if (saveBtn) saveBtn.disabled = false;
  } else {
    if (alertEl) {
      alertEl.className = "config-val-pill invalid";
      alertEl.textContent = `TOTAL: ${total}% (MUST EQUAL 100%)`;
    }
    if (totalBadge) {
      totalBadge.textContent = `${total}% (UNBALANCED)`;
      totalBadge.style.color = "var(--danger)";
    }
    if (saveBtn) saveBtn.disabled = true;
  }
}

async function saveAssignmentConfig() {
  const s = parseInt($("config-skill-slider").value, 10) || 0;
  const w = parseInt($("config-workload-slider").value, 10) || 0;
  const a = parseInt($("config-avail-slider").value, 10) || 0;
  const r = parseInt($("config-rel-slider").value, 10) || 0;

  if (s + w + a + r !== 100) {
    showToast(`Invalid weights total (${s + w + a + r}%). Weights must sum to exactly 100%.`, "danger");
    return;
  }

  const critSla = parseInt($("config-sla-critical")?.value, 10) || 15;
  const highSla = parseInt($("config-sla-high")?.value, 10) || 2;
  const medSla = parseInt($("config-sla-medium")?.value, 10) || 24;
  const lowSla = parseInt($("config-sla-low")?.value, 10) || 72;
  const preemptionTimeout = parseInt($("config-preemption-timeout")?.value, 10) || 30;
  const defaultMaxWorkload = parseInt($("config-default-max-workload")?.value, 10) || 40;
  const maxPreemptProgress = parseInt($("config-max-preempt-progress")?.value, 10) || 85;
  const agingCap = parseInt($("config-aging-cap")?.value, 10) || 100;
  const deadlineWindowHours = parseInt($("config-deadline-window-hours")?.value, 10) || 24;

  if (preemptionTimeout < 1 || preemptionTimeout > 1440) {
    showToast("Preemption timeout must be between 1 and 1440 minutes.", "danger");
    return;
  }
  if (defaultMaxWorkload < 1 || defaultMaxWorkload > 168) {
    showToast("Default max employee workload must be between 1 and 168 hours.", "danger");
    return;
  }
  if (maxPreemptProgress < 10 || maxPreemptProgress > 99) {
    showToast("Protected stage threshold must be between 10% and 99%.", "danger");
    return;
  }

  try {
    const payload = {
      skillWeight: s / 100.0,
      workloadWeight: w / 100.0,
      availabilityWeight: a / 100.0,
      reliabilityWeight: r / 100.0,
      agingThresholdCriticalMinutes: critSla,
      agingThresholdHighHours: highSla,
      agingThresholdMediumHours: medSla,
      agingThresholdLowHours: lowSla,
      preemptionTimeoutMinutes: preemptionTimeout,
      defaultMaxEmployeeWorkload: defaultMaxWorkload,
      maxPreemptionProgressPercent: maxPreemptProgress,
      maxAgingScoreCap: agingCap,
      upcomingDeadlineWindowHours: deadlineWindowHours,
      allowPriorityPromotion: !!$("config-allow-promotion")?.checked,
      emergencyImmediateReassignment: $("config-emergency-immediate")?.checked !== false,
      autoResumeOnAvailability: $("config-auto-resume")?.checked !== false,
      enableDeadlineAlerts: $("config-enable-deadline-alerts")?.checked !== false,
      enableAgingAlerts: $("config-enable-aging-alerts")?.checked !== false
    };
    const res = await apiRequest("/config/assignment", {
      method: "PUT",
      body: JSON.stringify(payload)
    });

    state.config = {
      skillWeight: res.skillWeight,
      workloadWeight: res.workloadWeight,
      availabilityWeight: res.availabilityWeight,
      reliabilityWeight: res.reliabilityWeight,
      agingThresholdCriticalMinutes: res.agingThresholdCriticalMinutes || 15,
      agingThresholdHighHours: res.agingThresholdHighHours || 2,
      agingThresholdMediumHours: res.agingThresholdMediumHours || 24,
      agingThresholdLowHours: res.agingThresholdLowHours || 72,
      preemptionTimeoutMinutes: res.preemptionTimeoutMinutes || 30,
      defaultMaxEmployeeWorkload: res.defaultMaxEmployeeWorkload || 40,
      maxPreemptionProgressPercent: res.maxPreemptionProgressPercent || 85,
      maxAgingScoreCap: res.maxAgingScoreCap || 100,
      upcomingDeadlineWindowHours: res.upcomingDeadlineWindowHours || 24,
      allowPriorityPromotion: !!res.allowPriorityPromotion,
      emergencyImmediateReassignment: res.emergencyImmediateReassignment !== false,
      autoResumeOnAvailability: res.autoResumeOnAvailability !== false,
      enableDeadlineAlerts: res.enableDeadlineAlerts !== false,
      enableAgingAlerts: res.enableAgingAlerts !== false,
      lastUpdatedAt: res.lastUpdatedAt,
      lastUpdatedBy: res.lastUpdatedBy
    };
    updateConfigUIFromState();
    showToast("Assignment engine configuration and SLA thresholds saved successfully!", "success");
  } catch (err) {
    showToast("Failed to save configuration: " + err.message, "danger");
  }
}

async function resetAssignmentConfigDefaults() {
  try {
    const res = await apiRequest("/config/assignment/reset", { method: "POST" });
    state.config = {
      skillWeight: res.skillWeight,
      workloadWeight: res.workloadWeight,
      availabilityWeight: res.availabilityWeight,
      reliabilityWeight: res.reliabilityWeight,
      agingThresholdCriticalMinutes: res.agingThresholdCriticalMinutes || 15,
      agingThresholdHighHours: res.agingThresholdHighHours || 2,
      agingThresholdMediumHours: res.agingThresholdMediumHours || 24,
      agingThresholdLowHours: res.agingThresholdLowHours || 72,
      lastUpdatedAt: res.lastUpdatedAt,
      lastUpdatedBy: res.lastUpdatedBy
    };
    updateConfigUIFromState();
    showToast("Weights and SLA thresholds restored to defaults (40/30/20/10, SLAs: 15m/2h/24h/72h).", "info");
  } catch (err) {
    showToast("Failed to reset configuration: " + err.message, "danger");
  }
}

// Reset Demo Dataset Action
async function handleResetDemoDataset() {
  if (!confirm("Are you sure you want to reset the dataset to the realistic benchmark?\n\nThis will re-initialize 50 diverse employees and exactly 100 active tasks (35 Pending, 40 Assigned, 18 In Progress, 7 Paused).")) {
    return;
  }

  showToast("Re-initializing realistic benchmark dataset...", "info");
  try {
    const res = await apiRequest("/demo/reset", { method: "POST" });
    showToast(`Dataset reset: ${res.totalEmployees} employees and ${res.totalActiveTasks} active tasks initialized.`, "success");
    await loadAllData(false);
  } catch (err) {
    showToast("Failed to reset demo dataset: " + err.message, "danger");
  }
}
window.handleResetDemoDataset = handleResetDemoDataset;

async function previewAssignmentConfigScoring() {
  const s = parseInt($("config-skill-slider").value, 10) || 0;
  const w = parseInt($("config-workload-slider").value, 10) || 0;
  const a = parseInt($("config-avail-slider").value, 10) || 0;
  const r = parseInt($("config-rel-slider").value, 10) || 0;

  if (s + w + a + r !== 100) {
    showToast(`Cannot simulate invalid weights (${s + w + a + r}%). Please adjust sliders to sum to 100%.`, "warning");
    return;
  }

  try {
    const payload = {
      skillWeight: s / 100.0,
      workloadWeight: w / 100.0,
      availabilityWeight: a / 100.0,
      reliabilityWeight: r / 100.0
    };
    const response = await apiRequest("/config/assignment/preview", {
      method: "POST",
      body: JSON.stringify(payload)
    });

    $("simulation-weights-summary").textContent = `Simulated Weights: Skill ${s}% · Workload ${w}% · Availability ${a}% · Reliability ${r}%`;

    const tbody = $("simulation-table-body");
    const previews = response.taskPreviews || [];

    if (previews.length === 0) {
      tbody.innerHTML = `<tr><td colspan="9" class="empty-data-state">No pending tasks available for scoring simulation. Add pending tasks to preview weight impact.</td></tr>`;
    } else {
      let rowsHtml = "";
      previews.forEach(p => {
        (p.candidateSimulations || []).forEach(c => {
          const delta = Math.round((c.simulatedScore - c.currentScore) * 10) / 10;
          const deltaClass = delta > 0 ? "text-success" : (delta < 0 ? "text-danger" : "");
          const deltaStr = delta > 0 ? `+${delta.toFixed(1)}` : delta.toFixed(1);

          let shiftBadge = `<span class="badge neutral">= No Change</span>`;
          if (c.outcomeShift && c.outcomeShift.includes("NEW WINNER")) {
            shiftBadge = `<span class="badge inprogress" style="background:#22c55e;color:#fff;">★ NEW WINNER</span>`;
          } else if (c.outcomeShift && c.outcomeShift.includes("PREVIOUS WINNER")) {
            shiftBadge = `<span class="badge completed">★ PREVIOUS WINNER</span>`;
          } else if (c.simulatedRank < c.currentRank) {
            shiftBadge = `<span class="badge inprogress">▲ Rank +${c.currentRank - c.simulatedRank}</span>`;
          } else if (c.simulatedRank > c.currentRank) {
            shiftBadge = `<span class="badge paused">▼ Rank -${c.simulatedRank - c.currentRank}</span>`;
          }

          rowsHtml += `
            <tr>
              <td><strong>${escapeHTML(p.taskTitle)}</strong> <span class="monospace" style="color:var(--text-muted);font-size:11px;">#${p.taskId}</span></td>
              <td><strong>${escapeHTML(c.employeeName)}</strong></td>
              <td><span class="skill-chip">${escapeHTML(c.skillProficiency)}</span></td>
              <td class="monospace">${c.currentScore.toFixed(1)}</td>
              <td class="monospace font-bold">${c.simulatedScore.toFixed(1)}</td>
              <td class="monospace font-bold ${deltaClass}">${deltaStr}</td>
              <td class="monospace">#${c.currentRank}</td>
              <td class="monospace font-bold">#${c.simulatedRank}</td>
              <td>${shiftBadge}</td>
            </tr>
          `;
        });
      });
      tbody.innerHTML = rowsHtml;
    }

    $("config-preview-modal").classList.add("active");
  } catch (err) {
    showToast("Failed to preview scoring simulation: " + err.message, "danger");
  }
}

function renderSettingsPage() {
  fetchAssignmentConfig();
}

// =========================================================================
// EMPLOYEE PORTAL RENDERERS
// =========================================================================

function renderEmployeeDashboard() {
  if (!state.currentUser || !state.currentUser.employeeId) return;

  const myId = state.currentUser.employeeId;
  const me = state.employees.find(e => e.id === myId) || { workloadHours: 0, maxWorkload: 40, available: true, role: "Software Developer" };

  const myTasks = state.tasks.filter(t => t.assignedEmployeeId === myId);
  const activeTasks = myTasks.filter(t => t.status !== "Completed");
  const pendingTasks = myTasks.filter(t => t.status === "Assigned" || t.status === "Pending");
  const inProgressTasks = myTasks.filter(t => t.status === "In Progress");
  const completedTasks = myTasks.filter(t => t.status === "Completed");

  const load = me.workloadHours || 0;
  const max = me.maxWorkload || 40;
  const pct = Math.min(100, Math.round((load / max) * 100));

  if ($("emp-stat-total-tasks")) $("emp-stat-total-tasks").textContent = myTasks.length;
  if ($("emp-stat-pending-tasks")) $("emp-stat-pending-tasks").textContent = pendingTasks.length;
  if ($("emp-stat-inprogress-tasks")) $("emp-stat-inprogress-tasks").textContent = inProgressTasks.length;
  if ($("emp-stat-active-tasks")) $("emp-stat-active-tasks").textContent = activeTasks.length;
  if ($("emp-stat-completed-tasks")) $("emp-stat-completed-tasks").textContent = completedTasks.length;
  if ($("emp-stat-workload")) $("emp-stat-workload").textContent = `${load}h`;
  if ($("emp-stat-capacity-subtext")) $("emp-stat-capacity-subtext").textContent = `Cap: ${max}h (${pct}% used)`;
  if ($("emp-stat-avail-text")) {
    $("emp-stat-avail-text").textContent = me.available ? "Available" : "Unavailable";
    $("emp-stat-avail-text").style.color = me.available ? "var(--success)" : "var(--danger)";
  }
  if ($("emp-stat-role-text")) $("emp-stat-role-text").textContent = me.role || "Software Developer";

  // Greeting
  const greetingEl = $("emp-dash-greeting-name");
  if (greetingEl) greetingEl.textContent = me.name || "Team Member";

  // Quick Action Required tasks
  const quickTbody = $("emp-quick-tasks-body");
  if (activeTasks.length === 0) {
    quickTbody.innerHTML = `<tr><td colspan="5" class="empty-data-state">🎉 You have no pending tasks! Great job.</td></tr>`;
  } else {
    quickTbody.innerHTML = activeTasks.slice(0, 4).map(t => `
      <tr>
        <td><strong>${escapeHTML(t.title)}</strong></td>
        <td><span class="priority-tag priority-${(t.priority || "medium").toLowerCase()}">${escapeHTML(t.priority)}</span></td>
        <td>${t.durationHours} hrs</td>
        <td>
          <div>${escapeHTML(t.deadline || "None")}</div>
          <div style="margin-top:2px;">${renderDeadlineRiskBadge(t)}</div>
        </td>
        <td>
          <div style="display:flex; gap:6px;">
            ${t.status === "Assigned" ? `<button class="btn btn-sm btn-primary" onclick="window.startTask(${t.id})">Start</button>` : ""}
            <button class="btn btn-sm btn-success" onclick="window.openCompleteTaskModal(${t.id}, '${escapeHTML(t.title)}')">Complete</button>
          </div>
        </td>
      </tr>
    `).join("");
  }

  // Quick Emergencies
  const myEmergencies = state.emergencies.filter(e => e.employeeId === myId);
  const quickEmergTbody = $("emp-quick-emergencies-body");
  if (myEmergencies.length === 0) {
    quickEmergTbody.innerHTML = `<tr><td colspan="4" class="empty-data-state">No emergency incidents reported.</td></tr>`;
  } else {
    quickEmergTbody.innerHTML = myEmergencies.slice(0, 4).map(e => `
      <tr>
        <td><strong>${escapeHTML(e.type)}</strong></td>
        <td><span class="badge ${e.status === "RESOLVED" ? "completed" : "pending"}">${escapeHTML(e.status)}</span></td>
        <td style="max-width:200px; font-size:12px;">${escapeHTML(e.managerResponse || "Pending manager review")}</td>
        <td>${formatDate(e.createdAt)}</td>
      </tr>
    `).join("");
  }

  // Render Paused Tasks
  renderEmployeePausedTasks();
}

function renderEmployeePausedTasks() {
  if (!state.currentUser || !state.currentUser.employeeId) return;
  const myId = state.currentUser.employeeId;
  const myPausedTasks = state.tasks.filter(t => t.assignedEmployeeId === myId && t.status === "Paused");

  const panel = $("emp-paused-tasks-panel");
  const tbody = $("emp-paused-tasks-tbody");
  if (!panel || !tbody) return;

  if (myPausedTasks.length === 0) {
    panel.style.display = "none";
    tbody.innerHTML = "";
    return;
  }

  panel.style.display = "block";
  tbody.innerHTML = myPausedTasks.map(t => {
    const prio = (t.priority || "Medium").toLowerCase();
    const progress = t.progressPercentage || 0;
    const remaining = (t.remainingDurationHours !== null && t.remainingDurationHours !== undefined) ? t.remainingDurationHours : t.durationHours;
    return `
      <tr>
        <td>
          <strong>${escapeHTML(t.title)}</strong>
          ${t.description ? `<div style="font-size:11px; color:var(--text-muted);">${escapeHTML(t.description)}</div>` : ""}
        </td>
        <td><span class="priority-tag priority-${prio}">${escapeHTML(t.priority || "Medium")}</span></td>
        <td>
          <div style="display:flex; align-items:center; gap:8px;">
            <div class="progress-container" style="width:80px; margin:0;">
              <div class="progress-bar-fill" style="width:${progress}%;"></div>
            </div>
            <strong>${progress}%</strong>
          </div>
        </td>
        <td><strong>${remaining} hrs</strong></td>
        <td><span style="color:#9a3412; font-weight:600;">⚡ ${escapeHTML(t.preemptedByTaskTitle || "Higher-Priority Task")}</span></td>
        <td>
          <span class="badge inprogress">
            <span class="badge-dot"></span>Auto-resumes on completion
          </span>
        </td>
      </tr>
    `;
  }).join("");
}

function renderEmployeeTasks() {
  if (!state.currentUser || !state.currentUser.employeeId) return;
  const myId = state.currentUser.employeeId;
  const myTasks = state.tasks.filter(t => t.assignedEmployeeId === myId && t.status !== "Completed");

  const tbody = $("my-assigned-tasks-body");
  if (myTasks.length === 0) {
    tbody.innerHTML = `<tr><td colspan="8" class="empty-data-state">No active assigned tasks right now. You're completely caught up!</td></tr>`;
    return;
  }

  tbody.innerHTML = myTasks.map(t => {
    let prioClass = `priority-${(t.priority || "medium").toLowerCase()}`;
    let statusClass = "assigned";
    if (t.status === "In Progress") statusClass = "inprogress";
    if (t.status === "Paused") statusClass = "paused";

    return `
      <tr>
        <td><strong>#${t.id}</strong></td>
        <td>
          <strong>${escapeHTML(t.title)}</strong>
          ${t.description ? `<div style="font-size:11px; color:var(--text-muted);">${escapeHTML(t.description)}</div>` : ""}
        </td>
        <td><span class="skill-chip">${escapeHTML(t.requiredSkill)}</span></td>
        <td><span class="priority-tag ${prioClass}">${escapeHTML(t.priority)}</span></td>
        <td><strong>${t.durationHours} hrs</strong></td>
        <td>${escapeHTML(t.deadline || "Not set")}</td>
        <td>
          <span class="badge ${statusClass}"><span class="badge-dot"></span>${escapeHTML(t.status)}</span>
          ${t.status === "Paused" ? `<div style="font-size:10px; color:#c2410c; margin-top:2px;">${t.progressPercentage || 0}% saved (${t.remainingDurationHours !== null ? t.remainingDurationHours : t.durationHours}h left)</div>` : ""}
        </td>
        <td>
          <div style="display:flex; gap:6px; align-items:center;">
            ${t.status === "Assigned" ? `<button class="btn btn-sm btn-primary" onclick="window.startTask(${t.id})">Start Task</button>` : ""}
            ${t.status === "Paused" ? `<span style="font-size:11px; color:#c2410c; font-weight:600;">⏸️ Paused</span>` : ""}
            <button class="btn btn-sm btn-success" onclick="window.openCompleteTaskModal(${t.id}, '${escapeHTML(t.title)}')">Mark Completed</button>
            <button class="btn btn-sm btn-danger" onclick="window.openReportEmergencyForTask(${t.id})">Report Roadblock</button>
          </div>
        </td>
      </tr>
    `;
  }).join("");
}

function renderEmployeeHistory() {
  if (!state.currentUser || !state.currentUser.employeeId) return;
  const myId = state.currentUser.employeeId;
  const completed = state.tasks.filter(t => t.assignedEmployeeId === myId && t.status === "Completed");

  const tbody = $("my-task-history-body");
  if (completed.length === 0) {
    tbody.innerHTML = `<tr><td colspan="5" class="empty-data-state">No completed tasks yet. Tasks you complete will show up here.</td></tr>`;
    return;
  }

  tbody.innerHTML = completed.map(t => `
    <tr>
      <td><strong>${escapeHTML(t.title)}</strong></td>
      <td><span class="skill-chip">${escapeHTML(t.requiredSkill)}</span></td>
      <td><strong>${t.durationHours} hrs</strong></td>
      <td>${formatDate(t.completedAt)}</td>
      <td style="max-width:320px; font-size:12px;">${escapeHTML(t.completionNotes || "No completion notes submitted.")}</td>
    </tr>
  `).join("");
}

function renderEmployeeEmergencies() {
  if (!state.currentUser || !state.currentUser.employeeId) return;
  const myId = state.currentUser.employeeId;

  // Populate related tasks select
  const taskSelect = $("emp-emergency-task");
  const myActiveTasks = state.tasks.filter(t => t.assignedEmployeeId === myId && t.status !== "Completed");
  taskSelect.innerHTML = `<option value="">-- No specific task --</option>` +
    myActiveTasks.map(t => `<option value="${t.id}">${escapeHTML(t.title)} (${t.durationHours}h)</option>`).join("");

  // History table
  const myEmergencies = state.emergencies.filter(e => e.employeeId === myId);
  const tbody = $("emp-emergencies-history-table");

  if (myEmergencies.length === 0) {
    tbody.innerHTML = `<tr><td colspan="4" class="empty-data-state">No emergency reports submitted.</td></tr>`;
    return;
  }

  tbody.innerHTML = myEmergencies.map(e => `
    <tr>
      <td><strong>${escapeHTML(e.type)}</strong></td>
      <td>${e.taskTitle ? escapeHTML(e.taskTitle) : "General"}</td>
      <td><span class="badge ${e.status === "RESOLVED" ? "completed" : "pending"}">${escapeHTML(e.status)}</span></td>
      <td style="max-width:240px; font-size:12px;">${escapeHTML(e.managerResponse || "Pending manager action")}</td>
    </tr>
  `).join("");
}

// =========================================================================
// ACTION HANDLERS & MODAL CONTROLLERS
// =========================================================================

// Helper: Calculate Deadline Feasibility Status Badge
function getDeadlineFeasibilityBadge(task) {
  if (!task.deadline) {
    return `<div class="feasibility-tag nodeadline" style="margin-top:4px;">No Deadline</div>`;
  }
  const todayStr = new Date().toISOString().slice(0, 10);
  if (task.deadline < todayStr) {
    return `<div class="feasibility-tag expired" style="margin-top:4px;" title="Deadline expired on ${task.deadline}">✕ Expired</div>`;
  }
  const days = Math.max(1, Math.ceil((new Date(task.deadline) - new Date(todayStr)) / (1000 * 60 * 60 * 24)));
  const availHours = days * 8;
  if (task.durationHours > availHours) {
    return `<div class="feasibility-tag infeasible" style="margin-top:4px;" title="Requires ${task.durationHours}h, but only ${availHours}h work time remains before ${task.deadline}">✕ Infeasible</div>`;
  }
  return `<div class="feasibility-tag feasible" style="margin-top:4px;" title="${availHours}h available before ${task.deadline}">✓ Feasible</div>`;
}

// Helper: Get Unassigned Reason Snippet
function getUnassignedReasonSnippet(taskId) {
  let reason = "";
  if (state.lastAssignmentResults && state.lastAssignmentResults.length > 0) {
    const found = state.lastAssignmentResults.find(r => r.taskId === taskId && r.status === "Unassigned");
    if (found && found.reason) reason = found.reason;
  }
  if (!reason && state.assignmentsHistory && state.assignmentsHistory.length > 0) {
    const found = state.assignmentsHistory.find(a => a.taskId === taskId && a.outcome === "FAILED");
    if (found && found.reason) reason = found.reason;
  }
  if (reason) {
    const shortReason = reason.length > 38 ? reason.slice(0, 35) + "..." : reason;
    return `<div style="font-size:10px; color:#b91c1c; margin-top:3px;" title="${escapeHTML(reason)}">⚠️ ${escapeHTML(shortReason)}</div>`;
  }
  return "";
}

// Helper: Short human-friendly review reason for unassigned tasks
function getShortReviewReason(result) {
  if (!result) return "Requires manager review.";
  if (result.deadlineStatus === "EXPIRED") return "Deadline expired.";
  if (result.deadlineStatus === "INFEASIBLE") return "Deadline cannot be met.";
  const r = (result.reason || "").toLowerCase();
  if (r.includes("missing required skills") || r.includes("no employee with the required skill")) {
    return "Required skill unavailable.";
  }
  if (r.includes("unavailable") || r.includes("unavailability")) {
    return "No employee available.";
  }
  if (r.includes("capacity") || r.includes("workload")) {
    return "Workload capacity exceeded.";
  }
  return "No eligible candidate found.";
}

// Render Assignment Results Modal (Clean Professional White UI)
function renderAssignmentResultsModal(results) {
  const safeResults = results || [];
  const total = safeResults.length;
  const assignedList = safeResults.filter(r => r.status === "Assigned");
  const reviewList = safeResults.filter(r => r.status !== "Assigned");

  const statTotal = $("res-stat-total");
  const statAssigned = $("res-stat-assigned");
  const statUnassigned = $("res-stat-unassigned");
  if (statTotal) statTotal.textContent = total;
  if (statAssigned) statAssigned.textContent = assignedList.length;
  if (statUnassigned) statUnassigned.textContent = reviewList.length;

  const listContainer = $("assignment-results-list");
  if (!listContainer) return;

  if (total === 0) {
    listContainer.innerHTML = `
      <div class="clean-task-card" style="text-align:center; padding:32px 20px;">
        <div style="font-size:28px; margin-bottom:8px;">📋</div>
        <h4 style="margin:0 0 6px 0; color:#1e293b; font-size:15px;">No Pending Tasks Processed</h4>
        <p style="margin:0; color:#64748b; font-size:13px;">All current tasks are already Assigned, In Progress, Paused, or Completed.</p>
      </div>
    `;
    const modal = $("assignment-results-modal");
    if (modal) modal.classList.add("active");
    return;
  }

  let html = "";

  // 1. Successfully Assigned Tasks Section (Clean Green with Suitability Explanation)
  if (assignedList.length > 0) {
    html += `
      <div class="clean-section-header success">
        <div style="display:flex; align-items:center; gap:8px;">
          <span style="background:#16a34a; color:#ffffff; font-size:12px; font-weight:700; padding:2px 8px; border-radius:999px;">${assignedList.length}</span>
          <h4 style="margin:0; font-size:14px; font-weight:700; color:#166534;">Successfully Assigned Tasks</h4>
        </div>
        <span style="font-size:12px; color:#15803d; font-weight:600;">Weighted Suitability Heuristic (Skill 40% · Workload 30% · Avail 20% · Reliab 10%)</span>
      </div>
    `;

    html += assignedList.map(r => {
      const prio = (r.priority || "Medium").toLowerCase();
      const prioLabel = escapeHTML(r.priority || "Medium");
      const eligibleCount = (r.eligibleCandidates || []).length;
      const winner = (r.eligibleCandidates || []).find(c => c.selected || c.employeeId === r.employeeId) || {
        employeeId: r.employeeId,
        name: r.employeeName,
        suitabilityScore: 85.0,
        skillScore: 100.0,
        workloadScore: 80.0,
        availabilityScore: 75.0,
        reliabilityScore: 75.0,
        skillProficiency: "Advanced",
        maxWorkload: 40
      };

      const winnerScore = winner.suitabilityScore !== undefined && winner.suitabilityScore !== null ? Number(winner.suitabilityScore).toFixed(1) : "N/A";
      const winnerProf = winner.skillProficiency || "Proficient";

      let eligibleTableHtml = "";
      if (eligibleCount > 0) {
        eligibleTableHtml = `
          <table class="candidate-table" style="margin-top:8px;">
            <thead>
              <tr>
                <th style="width:22%;">Candidate</th>
                <th style="width:14%;">Proficiency</th>
                <th style="width:12%;">Skill (40%)</th>
                <th style="width:12%;">Workload (30%)</th>
                <th style="width:12%;">Avail (20%)</th>
                <th style="width:12%;">Reliab (10%)</th>
                <th style="width:16%;">Suitability Score</th>
                <th>Status</th>
              </tr>
            </thead>
            <tbody>
              ${r.eligibleCandidates.map(c => {
                const isWinner = c.selected === true || c.employeeId === r.employeeId;
                const rowStyle = isWinner ? `style="background:#f0fdf4;"` : "";
                const statusBadge = isWinner
                  ? `<span class="badge" style="background:#dcfce7; color:#15803d; border:1px solid #86efac; font-weight:700;">✓ SELECTED</span>`
                  : `<span class="badge" style="background:#f1f5f9; color:#64748b; border:1px solid #cbd5e1; font-weight:600;">ELIGIBLE</span>`;
                const prof = c.skillProficiency || "Intermediate";

                return `
                  <tr ${rowStyle}>
                    <td><strong>${escapeHTML(c.name)}</strong> <span style="font-size:11px; color:#64748b;">(#${c.employeeId})</span></td>
                    <td><span class="prof-tag ${prof.toLowerCase()}">${prof}</span></td>
                    <td>${Number(c.skillScore || 0).toFixed(1)}</td>
                    <td>${Number(c.workloadScore || 0).toFixed(1)} <small>(${c.workloadHours}h)</small></td>
                    <td>${Number(c.availabilityScore || 0).toFixed(1)}</td>
                    <td>${Number(c.reliabilityScore || 75.0).toFixed(1)}</td>
                    <td><strong style="color:${isWinner ? '#15803d' : '#0f172a'}; font-size:13px;">${Number(c.suitabilityScore || 0).toFixed(1)}</strong></td>
                    <td>${statusBadge}</td>
                  </tr>
                `;
              }).join("")}
            </tbody>
          </table>
        `;
      }

      return `
        <div class="clean-task-card assigned">
          <div style="display:flex; justify-content:space-between; align-items:flex-start; flex-wrap:wrap; gap:10px; margin-bottom:12px;">
            <div>
              <div style="display:flex; align-items:center; gap:8px; flex-wrap:wrap; margin-bottom:4px;">
                <span style="font-size:12px; font-weight:700; color:#64748b;">#${r.taskId}</span>
                <strong style="font-size:15px; color:#0f172a;">${escapeHTML(r.taskTitle)}</strong>
                <span class="priority-tag priority-${prio}">${prioLabel}</span>
                <span class="badge assigned" style="font-size:11px;">Assigned</span>
              </div>
              <div style="font-size:12px; color:#64748b; display:flex; gap:14px; flex-wrap:wrap;">
                <span><strong>Required Skill:</strong> ${escapeHTML(r.requiredSkill || "None")}</span>
                <span><strong>Duration:</strong> ${r.durationHours}h</span>
                <span><strong>Deadline:</strong> ${escapeHTML(r.deadline || "No deadline")}</span>
              </div>
            </div>

            <!-- Winner & Suitability Score Pill -->
            <div style="display:flex; flex-direction:column; align-items:flex-end; gap:6px;">
              <div class="clean-assigned-pill">
                <span>👤 <strong>${escapeHTML(r.employeeName)}</strong></span>
                <span style="font-size:11px; font-weight:500; color:#15803d;">(${r.workloadBefore}h &rarr; ${r.workloadAfter}h)</span>
              </div>
              <div class="suitability-badge">
                <span>Suitability Score:</span>
                <span class="score-val">${winnerScore}</span>
                <span style="font-size:10px; color:#93c5fd;">/ 100</span>
              </div>
            </div>
          </div>

          <!-- Assignment Decision Explanation Rationale -->
          <div class="suitability-breakdown-card">
            <div style="font-weight:700; font-size:12px; color:#0f172a; margin-bottom:4px;">
              Assignment Decision Reasons for ${escapeHTML(r.employeeName)}:
            </div>
            <ul class="decision-checklist">
              <li>Required <strong>${escapeHTML(r.requiredSkill)}</strong> skill matched (${winnerProf} proficiency level).</li>
              <li>Employee is available and ready for assignments.</li>
              <li>Workload is within maximum capacity limit (${r.workloadBefore}h + ${r.durationHours}h = ${r.workloadAfter}h &le; ${winner.maxWorkload || 40}h).</li>
              <li>Deadline is feasible based on standard working day capacity (8h/day).</li>
              <li>Highest overall suitability score (${winnerScore} / 100) among all eligible candidates (tie-breaker: minimum current workload).</li>
            </ul>

            <!-- 4 Weighted Score Sub-components -->
            <div style="display:grid; grid-template-columns:repeat(4, 1fr); gap:8px; margin-top:10px; padding-top:10px; border-top:1px solid #e2e8f0;">
              <div style="background:#f8fafc; padding:6px 8px; border-radius:6px; text-align:center;">
                <div style="font-size:10px; color:#64748b; font-weight:600;">Skill Score (40%)</div>
                <div style="font-size:13px; font-weight:700; color:#1d4ed8;">${Number(winner.skillScore || 0).toFixed(1)}</div>
                <div style="font-size:10px; color:#64748b;">${winnerProf} level</div>
              </div>
              <div style="background:#f8fafc; padding:6px 8px; border-radius:6px; text-align:center;">
                <div style="font-size:10px; color:#64748b; font-weight:600;">Workload Score (30%)</div>
                <div style="font-size:13px; font-weight:700; color:#0f172a;">${Number(winner.workloadScore || 0).toFixed(1)}</div>
                <div style="font-size:10px; color:#64748b;">${r.workloadBefore}h active load</div>
              </div>
              <div style="background:#f8fafc; padding:6px 8px; border-radius:6px; text-align:center;">
                <div style="font-size:10px; color:#64748b; font-weight:600;">Availability Score (20%)</div>
                <div style="font-size:13px; font-weight:700; color:#15803d;">${Number(winner.availabilityScore || 0).toFixed(1)}</div>
                <div style="font-size:10px; color:#64748b;">Capacity margin</div>
              </div>
              <div style="background:#f8fafc; padding:6px 8px; border-radius:6px; text-align:center;">
                <div style="font-size:10px; color:#64748b; font-weight:600;">Reliability Score (10%)</div>
                <div style="font-size:13px; font-weight:700; color:#7c3aed;">${Number(winner.reliabilityScore || 75.0).toFixed(1)}</div>
                <div style="font-size:10px; color:#64748b;">Historical / baseline</div>
              </div>
            </div>
          </div>

          ${eligibleCount > 0 ? `
            <details class="clean-details-toggle" open style="margin-top:10px;">
              <summary>View eligible candidate suitability ranking (${eligibleCount} evaluated)</summary>
              ${eligibleTableHtml}
            </details>
          ` : ""}
        </div>
      `;
    }).join("");
  }

  // 2. Tasks Requiring Manager Review Section (Clean Orange with Rejection Categories)
  if (reviewList.length > 0) {
    html += `
      <div class="clean-section-header warning" style="margin-top:${assignedList.length > 0 ? '20px' : '0'};">
        <div style="display:flex; align-items:center; gap:8px;">
          <span style="background:#ea580c; color:#ffffff; font-size:12px; font-weight:700; padding:2px 8px; border-radius:999px;">${reviewList.length}</span>
          <h4 style="margin:0; font-size:14px; font-weight:700; color:#9a3412;">Tasks Requiring Manager Review</h4>
        </div>
        <span style="font-size:12px; color:#c2410c;">Hard constraints failed · Status remains Pending</span>
      </div>
    `;

    html += reviewList.map(r => {
      const prio = (r.priority || "Medium").toLowerCase();
      const prioLabel = escapeHTML(r.priority || "Medium");
      const shortReason = getShortReviewReason(r);
      const rejectedCount = (r.rejectedCandidates || []).length;

      let rejectedHtml = "";
      if (rejectedCount > 0) {
        rejectedHtml = `
          <table class="candidate-table" style="margin-top:8px;">
            <thead>
              <tr><th>Candidate</th><th>Constraint Category</th><th>Detailed Rejection Reason</th></tr>
            </thead>
            <tbody>
              ${r.rejectedCandidates.map(c => {
                let catClass = "skill";
                let catLabel = "Missing Required Skill";
                if (c.rejectionCategory === "UNAVAILABLE") { catClass = "avail"; catLabel = "Employee Unavailable"; }
                else if (c.rejectionCategory === "CAPACITY_EXCEEDED") { catClass = "cap"; catLabel = "Maximum Capacity Exceeded"; }
                else if (c.rejectionCategory === "DEADLINE_INFEASIBLE") { catClass = "deadline"; catLabel = "Deadline Infeasible"; }
                return `
                  <tr>
                    <td><strong>${escapeHTML(c.name)}</strong> <span style="font-size:11px; color:#64748b;">(#${c.employeeId})</span></td>
                    <td><span class="badge-rejection-cat ${catClass}">${catLabel}</span></td>
                    <td style="color:#475569;">${escapeHTML(c.rejectionReason)}</td>
                  </tr>
                `;
              }).join("")}
            </tbody>
          </table>
        `;
      }

      return `
        <div class="clean-task-card review">
          <div style="display:flex; justify-content:space-between; align-items:flex-start; flex-wrap:wrap; gap:10px; margin-bottom:8px;">
            <div>
              <div style="display:flex; align-items:center; gap:8px; flex-wrap:wrap; margin-bottom:4px;">
                <span style="font-size:12px; font-weight:700; color:#64748b;">#${r.taskId}</span>
                <strong style="font-size:14px; color:#0f172a;">${escapeHTML(r.taskTitle)}</strong>
                <span class="priority-tag priority-${prio}">${prioLabel}</span>
              </div>
              <div style="font-size:12px; color:#64748b; display:flex; gap:14px; flex-wrap:wrap;">
                <span><strong>Required Skill:</strong> ${escapeHTML(r.requiredSkill || "None")}</span>
                <span><strong>Duration:</strong> ${r.durationHours}h</span>
                <span><strong>Deadline:</strong> ${escapeHTML(r.deadline || "No deadline")}</span>
              </div>
            </div>
            <div class="clean-review-pill">
              <span>⚠️ ${escapeHTML(shortReason)}</span>
            </div>
          </div>

          <details class="clean-details-toggle" open>
            <summary>View constraint evaluation &amp; candidate rejection diagnostics</summary>
            <div style="margin-top:8px; padding:10px 12px; background:#f8fafc; border-radius:6px; border:1px solid #e2e8f0; font-size:12px; color:#475569;">
              <div style="margin-bottom:6px;"><strong>Failure Diagnostic:</strong> ${escapeHTML(r.reason)}</div>
              ${rejectedHtml}
            </div>
          </details>
        </div>
      `;
    }).join("");
  }

  listContainer.innerHTML = html;

  const modal = $("assignment-results-modal");
  if (modal) modal.classList.add("active");
  const openBtn = $("open-assignment-results-btn");
  if (openBtn) openBtn.style.display = "inline-flex";
}

// Automatic Heuristic Assignment Run
async function runAutomaticAssignment() {
  if (state.isAssigning) return;
  state.isAssigning = true;
  state.suppressAssignmentSseToast = true;

  const heroBtn = $("hero-run-assignment-btn");
  const tableBtn = $("tasks-run-assignment-btn");
  const origHeroText = heroBtn ? heroBtn.innerHTML : "";
  const origTableText = tableBtn ? tableBtn.innerHTML : "";

  if (heroBtn) { heroBtn.disabled = true; heroBtn.textContent = "Processing..."; }
  if (tableBtn) { tableBtn.disabled = true; tableBtn.textContent = "Processing..."; }

  try {
    const results = await apiRequest("/assignments/run", { method: "POST" });
    state.lastAssignmentResults = results || [];

    const total = state.lastAssignmentResults.length;
    const assignedTasks = state.lastAssignmentResults.filter(r => r.status === "Assigned");
    const assigned = assignedTasks.length;
    const unassigned = total - assigned;

    // Display ONLY ONE consolidated summary notification
    if (total === 0) {
      showToast("Automatic assignment: No pending tasks found to process.", "info");
    } else if (assigned > 0 && unassigned === 0) {
      const whoText = assigned === 1 ? ` (Assigned to ${assignedTasks[0].employeeName})` : "";
      showToast(`Automatic assignment completed successfully.${whoText}\nTotal pending processed: ${total} | Assigned: ${assigned} | Unassigned: 0`, "success");
    } else {
      showToast(`Automatic assignment completed.\nTotal pending processed: ${total} | Assigned: ${assigned} | Remaining unassigned: ${unassigned}`, "warning");
    }

    renderAssignmentResultsModal(state.lastAssignmentResults);
    await loadAllData(false);
  } catch (err) {
    showToast("Assignment failed: " + err.message, "error");
  } finally {
    state.isAssigning = false;
    setTimeout(() => { state.suppressAssignmentSseToast = false; }, 1500);
    if (heroBtn) { heroBtn.disabled = false; heroBtn.innerHTML = origHeroText; }
    if (tableBtn) { tableBtn.disabled = false; tableBtn.innerHTML = origTableText; }
  }
}

// Start Task
async function startTask(taskId) {
  try {
    await apiRequest(`/tasks/${taskId}/start`, { method: "PATCH" });
    showToast("Task marked as In Progress!", "info");
    await loadAllData(false);
  } catch (err) {
    showToast("Failed to start task: " + err.message, "error");
  }
}

// Complete Task
function openCompleteTaskModal(taskId, taskTitle) {
  $("complete-task-id").value = taskId;
  $("complete-task-title-display").innerHTML = `Completing: <strong>${escapeHTML(taskTitle)}</strong>`;
  $("complete-task-notes").value = "";
  $("complete-task-modal").classList.add("active");
}

async function submitCompleteTask(e) {
  e.preventDefault();
  const taskId = $("complete-task-id").value;
  const notes = $("complete-task-notes").value.trim();

  try {
    await apiRequest(`/tasks/${taskId}/complete`, {
      method: "PATCH",
      body: JSON.stringify({ notes })
    });
    $("complete-task-modal").classList.remove("active");
    showToast("Task completed successfully! Workload recalculated.", "success");
    await loadAllData(false);
  } catch (err) {
    showToast("Failed to complete task: " + err.message, "error");
  }
}

// Emergency Submissions
function openReportEmergencyForTask(taskId) {
  navigateToPage("employee-emergencies");
  $("emp-emergency-task").value = String(taskId);
}

async function submitEmployeeEmergency(e) {
  e.preventDefault();
  if (!state.currentUser || !state.currentUser.employeeId) return;

  const type = $("emp-emergency-type").value;
  const taskIdVal = $("emp-emergency-task").value;
  const desc = $("emp-emergency-desc").value.trim();
  const duration = $("emp-emergency-duration").value.trim();

  const payload = {
    employeeId: state.currentUser.employeeId,
    type,
    description: desc,
    taskId: taskIdVal ? parseInt(taskIdVal) : null,
    expectedUnavailability: duration || null
  };

  try {
    await apiRequest("/emergencies", {
      method: "POST",
      body: JSON.stringify(payload)
    });

    $("emp-emergency-desc").value = "";
    $("emp-emergency-duration").value = "";
    showToast("Emergency report transmitted to manager immediately.", "success");
    await loadAllData(false);
  } catch (err) {
    showToast("Failed to submit emergency: " + err.message, "error");
  }
}

async function acknowledgeEmergency(id) {
  try {
    await apiRequest(`/emergencies/${id}/acknowledge`, { method: "PATCH" });
    showToast("Emergency report acknowledged.", "info");
    await loadAllData(false);
  } catch (err) {
    showToast("Failed to acknowledge: " + err.message, "error");
  }
}

function openResolveEmergencyModal(id, employeeName) {
  $("resolve-emergency-id").value = id;
  $("resolve-emergency-info").innerHTML = `Resolving emergency incident for <strong>${escapeHTML(employeeName)}</strong>`;
  $("resolve-emergency-response").value = "";
  $("resolve-emergency-modal").classList.add("active");
}

async function submitResolveEmergency(e) {
  e.preventDefault();
  const id = $("resolve-emergency-id").value;
  const responseText = $("resolve-emergency-response").value.trim();

  try {
    await apiRequest(`/emergencies/${id}/resolve`, {
      method: "PATCH",
      body: JSON.stringify({ response: responseText })
    });
    $("resolve-emergency-modal").classList.remove("active");
    showToast("Emergency incident resolved successfully.", "success");
    await loadAllData(false);
  } catch (err) {
    showToast("Failed to resolve emergency: " + err.message, "error");
  }
}

// Task Reassignment Modal
async function openReassignModalForTask(taskId) {
  state.reassignSelectedTaskId = taskId;
  state.reassignSelectedEmpId = null;

  try {
    const data = await apiRequest(`/assignments/reassign-candidates/${taskId}`);
    const task = data.task;
    const candidates = data.candidates || [];
    const recommended = data.recommended;

    $("reassign-task-summary").innerHTML = `
      <div style="font-size: 13px; font-weight:700; margin-bottom:4px;">${escapeHTML(task.title)}</div>
      <div style="font-size: 12px; color:var(--text-muted);">
        Required Skill: <span class="skill-chip">${escapeHTML(task.requiredSkill)}</span> ·
        Duration: <strong>${task.durationHours}h</strong> ·
        Currently: <strong>${escapeHTML(task.assignedEmployeeName || "Unassigned")}</strong>
      </div>
    `;

    const tbody = $("reassign-candidates-tbody");
    if (candidates.length === 0) {
      const reasonMsg = data.failureReason ? `Reason: <strong>${escapeHTML(data.failureReason)}</strong>` : "No eligible personnel with required skill and available capacity.";
      tbody.innerHTML = `<tr><td colspan="5" class="empty-data-state" style="padding:24px; color:#b91c1c;">⚠️ No eligible personnel found.<br><span style="font-size:12px; color:var(--text-muted);">${reasonMsg}</span></td></tr>`;
      $("confirm-reassign-btn").disabled = true;
    } else {
      tbody.innerHTML = candidates.map((c, idx) => {
        const isRec = recommended && recommended.id === c.id;
        return `
          <tr style="${isRec ? "background:#f0fdf4;" : ""}">
            <td>
              <strong>${escapeHTML(c.name)}</strong>
              ${isRec ? `<span class="badge completed" style="margin-left:6px;">BEST MATCH</span>` : ""}
            </td>
            <td>${(c.skills || []).map(s => `<span class="skill-chip">${escapeHTML(s)}</span>`).join("")}</td>
            <td><strong>${c.workloadHours} hrs</strong></td>
            <td>${c.maxWorkload} hrs</td>
            <td>
              <input type="radio" name="reassign-candidate-radio" value="${c.id}" ${isRec ? "checked" : ""} onchange="window.selectReassignCandidate(${c.id})">
            </td>
          </tr>
        `;
      }).join("");

      state.reassignSelectedEmpId = recommended ? recommended.id : candidates[0].id;
      $("confirm-reassign-btn").disabled = false;
    }

    $("reassign-modal").classList.add("active");
  } catch (err) {
    showToast("Error retrieving replacement candidates: " + err.message, "error");
  }
}

function selectReassignCandidate(empId) {
  state.reassignSelectedEmpId = empId;
  $("confirm-reassign-btn").disabled = false;
}

async function confirmReassignTask() {
  if (!state.reassignSelectedTaskId || !state.reassignSelectedEmpId) return;

  const reason = $("reassign-reason-input").value.trim() || "Manual reassignment via Greedy Heuristic";

  try {
    await apiRequest("/assignments/reassign", {
      method: "POST",
      body: JSON.stringify({
        taskId: state.reassignSelectedTaskId,
        newEmployeeId: state.reassignSelectedEmpId,
        reason
      })
    });

    $("reassign-modal").classList.remove("active");
    showToast("Task successfully reassigned and workloads updated!", "success");
    await loadAllData(false);
  } catch (err) {
    showToast("Failed to reassign task: " + err.message, "error");
  }
}

let currentEmployeeModalSkills = [];

function renderEmployeeModalSkillChips() {
  const container = $("modal-skill-chips-container");
  if (!container) return;
  if (!currentEmployeeModalSkills || currentEmployeeModalSkills.length === 0) {
    container.innerHTML = `<span style="font-size:12px; color:var(--text-muted); padding:4px;">No skills added yet. Add a skill and proficiency level above.</span>`;
    return;
  }
  container.innerHTML = currentEmployeeModalSkills.map((item, idx) => `
    <span class="skill-chip-editable">
      <strong>${escapeHTML(item.name)}</strong>
      <span class="prof-tag ${item.proficiency.toLowerCase()}">${escapeHTML(item.proficiency)}</span>
      <button type="button" class="btn-remove-skill" onclick="window.removeSkillFromModal(${idx})">&times;</button>
    </span>
  `).join("");
}

function addSkillToModal() {
  const input = $("modal-skill-name-input");
  const profSelect = $("modal-skill-prof-select");
  if (!input || !profSelect) return;
  const name = input.value.trim();
  const proficiency = profSelect.value || "Intermediate";
  if (!name) {
    input.focus();
    return;
  }
  const existingIdx = currentEmployeeModalSkills.findIndex(s => s.name.equalsIgnoreCase(name));
  if (existingIdx >= 0) {
    currentEmployeeModalSkills[existingIdx].proficiency = proficiency;
  } else {
    currentEmployeeModalSkills.push({ name, proficiency });
  }
  input.value = "";
  input.focus();
  renderEmployeeModalSkillChips();
}

function removeSkillFromModal(index) {
  if (index >= 0 && index < currentEmployeeModalSkills.length) {
    currentEmployeeModalSkills.splice(index, 1);
    renderEmployeeModalSkillChips();
  }
}

window.addSkillToModal = addSkillToModal;
window.removeSkillFromModal = removeSkillFromModal;

// Employee Add / Edit / Delete
function openAddEmployeeModal() {
  $("employee-modal-title").textContent = "Add Employee";
  $("modal-employee-id").value = "";
  $("modal-employee-name").value = "";
  $("modal-employee-email").value = "";
  $("modal-employee-role").value = "";
  $("modal-employee-max-workload").value = "40";
  $("modal-employee-avail").value = "true";
  currentEmployeeModalSkills = [];
  renderEmployeeModalSkillChips();
  $("employee-modal").classList.add("active");
}

function openEditEmployeeModal(id) {
  const emp = state.employees.find(e => e.id === id);
  if (!emp) return;

  $("employee-modal-title").textContent = "Edit Employee";
  $("modal-employee-id").value = emp.id;
  $("modal-employee-name").value = emp.name || "";
  $("modal-employee-email").value = emp.email || "";
  $("modal-employee-role").value = emp.role || "";
  $("modal-employee-max-workload").value = emp.maxWorkload || 40;
  $("modal-employee-avail").value = emp.available ? "true" : "false";

  currentEmployeeModalSkills = (emp.skills || []).map(s => ({
    name: s,
    proficiency: (emp.skillProficiencies && emp.skillProficiencies[s]) || "Intermediate"
  }));
  renderEmployeeModalSkillChips();
  $("employee-modal").classList.add("active");
}

async function saveEmployee(e) {
  e.preventDefault();
  const id = $("modal-employee-id").value;
  const name = $("modal-employee-name").value.trim();
  const email = $("modal-employee-email").value.trim();
  const role = $("modal-employee-role").value.trim();
  const maxWorkload = parseInt($("modal-employee-max-workload").value) || 40;
  const available = $("modal-employee-avail").value === "true";

  // Check if user entered something in the skill input but forgot to click Add
  const pendInput = $("modal-skill-name-input");
  if (pendInput && pendInput.value.trim()) {
    addSkillToModal();
  }

  if (currentEmployeeModalSkills.length === 0) {
    showToast("Please add at least one skill with a proficiency level for this employee.", "warning");
    return;
  }

  const skills = currentEmployeeModalSkills.map(s => s.name);
  const skillProficiencies = {};
  currentEmployeeModalSkills.forEach(s => {
    skillProficiencies[s.name] = s.proficiency;
  });

  const payload = { name, email, role, skills, skillProficiencies, maxWorkload, available };

  try {
    if (id) {
      await apiRequest(`/employees/${id}`, { method: "PUT", body: JSON.stringify(payload) });
      showToast("Employee details and skill proficiencies updated.", "success");
    } else {
      await apiRequest("/employees", { method: "POST", body: JSON.stringify(payload) });
      showToast("New employee added to workforce.", "success");
    }
    $("employee-modal").classList.remove("active");
    await loadAllData(false);
  } catch (err) {
    showToast("Error saving employee: " + err.message, "error");
  }
}

async function toggleEmployeeAvailability(id, newStatus) {
  try {
    await apiRequest(`/employees/${id}/availability`, {
      method: "PATCH",
      body: JSON.stringify({ available: newStatus })
    });
    showToast("Employee availability updated.", "info");
    await loadAllData(false);
  } catch (err) {
    showToast("Failed to update availability: " + err.message, "error");
  }
}

async function confirmDeleteEmployee(id, name) {
  if (!confirm(`Are you sure you want to remove employee "${name}"? This action cannot be undone.`)) return;

  try {
    await apiRequest(`/employees/${id}`, { method: "DELETE" });
    showToast(`Employee "${name}" removed.`, "info");
    await loadAllData(false);
  } catch (err) {
    showToast("Cannot delete employee: " + err.message, "error");
  }
}

// Task Add / Edit / Delete
function openAddTaskModal() {
  $("task-modal-title").textContent = "Create New Task";
  $("modal-task-id").value = "";
  $("modal-task-title").value = "";
  $("modal-task-desc").value = "";
  $("modal-task-skill").value = "";
  $("modal-task-duration").value = "3";
  $("modal-task-priority").value = "Medium";

  // Default deadline: 7 days from now
  const d = new Date();
  d.setDate(d.getDate() + 7);
  $("modal-task-deadline").value = d.toISOString().split("T")[0];

  $("task-modal").classList.add("active");
}

function openEditTaskModal(id) {
  const task = state.tasks.find(t => t.id === id);
  if (!task) return;

  $("task-modal-title").textContent = "Edit Task";
  $("modal-task-id").value = task.id;
  $("modal-task-title").value = task.title || "";
  $("modal-task-desc").value = task.description || "";
  $("modal-task-skill").value = task.requiredSkill || "";
  $("modal-task-duration").value = task.durationHours || 2;
  $("modal-task-priority").value = task.priority || "Medium";
  $("modal-task-deadline").value = task.deadline || "";
  if ($("modal-task-interruptible")) $("modal-task-interruptible").checked = task.interruptible !== false;
  $("task-modal").classList.add("active");
}

async function saveTask(e) {
  e.preventDefault();
  const id = $("modal-task-id").value;
  const title = $("modal-task-title").value.trim();
  const desc = $("modal-task-desc").value.trim();
  const requiredSkill = $("modal-task-skill").value.trim();
  const rawDuration = parseInt($("modal-task-duration").value, 10);
  const priority = $("modal-task-priority").value;
  const deadline = $("modal-task-deadline").value;
  const interruptible = $("modal-task-interruptible") ? $("modal-task-interruptible").checked : true;

  if (!title || title.length < 2) {
    showToast("Task title must be at least 2 characters.", "error");
    return;
  }
  if (!requiredSkill) {
    showToast("Required skill cannot be empty.", "error");
    return;
  }
  if (isNaN(rawDuration) || rawDuration < 1 || rawDuration > 200) {
    showToast("Estimated duration must be between 1 and 200 hours.", "error");
    return;
  }

  const payload = { title, description: desc, requiredSkill, durationHours: rawDuration, priority, deadline, interruptible };

  try {
    if (id) {
      await apiRequest(`/tasks/${id}`, { method: "PUT", body: JSON.stringify(payload) });
      showToast("Task updated.", "success");
    } else {
      const created = await apiRequest("/tasks", { method: "POST", body: JSON.stringify(payload) });
      if (created && created.schedulingOutcome === "ASSIGNED") {
        showToast(created.schedulingMessage || `Task #${created.id} successfully assigned to ${created.assignedEmployeeName}.`, "success");
      } else {
        showToast((created && created.schedulingMessage) || `Task #${created ? created.id : ""} added to the scheduling queue. No eligible employee is currently available.`, "warning");
      }
    }
    $("task-modal").classList.remove("active");
    await loadAllData(false);
  } catch (err) {
    showToast("Error saving task: " + err.message, "error");
  }
}

async function confirmDeleteTask(id, title) {
  if (!confirm(`Are you sure you want to delete task "${title}"?`)) return;

  try {
    await apiRequest(`/tasks/${id}`, { method: "DELETE" });
    showToast(`Task "${title}" deleted.`, "info");
    await loadAllData(false);
  } catch (err) {
    showToast("Failed to delete task: " + err.message, "error");
  }
}

// Bulk Import Modal Controller
function openImportModal(type = "employees") {
  state.importType = type;
  state.selectedImportFile = null;

  $("import-modal-title").textContent = type === "employees" ? "Bulk Import Employees" : "Bulk Import Tasks";
  $("import-modal-desc").textContent = type === "employees"
    ? "Upload CSV or Excel (.xlsx) with Name, Email, Role, Skills, Availability, MaxWorkload columns."
    : "Upload CSV or Excel (.xlsx) with Title, Description, RequiredSkill, DurationHours, Priority, Deadline.";

  $("import-download-template-btn").href = `${API_BASE}/import/template/${type}`;
  $("import-selected-file-name").style.display = "none";
  $("import-results-box").style.display = "none";
  $("import-error-list").style.display = "none";
  $("submit-import-btn").disabled = true;

  $("import-modal").classList.add("active");
}

async function submitBulkImport() {
  if (!state.selectedImportFile) return;

  const btn = $("submit-import-btn");
  btn.disabled = true;
  btn.textContent = state.importType === "tasks" ? "Importing & Auto-Assigning..." : "Processing...";

  const formData = new FormData();
  formData.append("file", state.selectedImportFile);

  try {
    const res = await apiRequest(`/import/${state.importType}`, {
      method: "POST",
      body: formData
    });

    $("import-results-box").style.display = "block";
    $("imp-total").textContent = res.totalRecords || 0;
    $("imp-success").textContent = res.successfulRecords || 0;
    $("imp-duplicates").textContent = res.duplicateRecords || 0;
    $("imp-invalid").textContent = (res.invalidRecords || 0) + (res.failedRecords || 0);

    const errBox = $("import-error-list");
    if (res.errorMessages && res.errorMessages.length > 0) {
      errBox.innerHTML = res.errorMessages.map(m => `<div>• ${escapeHTML(m)}</div>`).join("");
      errBox.style.display = "block";
    } else {
      errBox.style.display = "none";
    }

    if (state.importType === "tasks" && res.successfulRecords > 0) {
      showToast(`Imported ${res.successfulRecords} tasks! Running Assignment Engine automatically...`, "success");
      // Close import modal so the user seamlessly transitions to engine execution
      $("import-modal").classList.remove("active");
      // Switch view to Assignment Engine console
      navigateToPage("manager-assignment");
      // Automatically execute assignment engine on the newly imported tasks
      await runAutomaticAssignment();
    } else {
      showToast(`Import processed: ${res.successfulRecords} records saved.`, "success");
      await loadAllData(false);
    }
  } catch (err) {
    showToast("Import failed: " + err.message, "error");
  } finally {
    btn.disabled = false;
    btn.textContent = "Upload & Process";
  }
}

// Export Report / History to CSV
function exportHistoryToCSV() {
  if (state.currentReportData && state.currentReportData.records && state.currentReportData.records.length > 0) {
    const report = state.currentReportData;
    const type = report.reportType || "HISTORY";
    let headers = [];
    let rows = [];

    if (type === "WORKFORCE" || type === "WORKLOAD") {
      headers = ["Employee ID", "Name", "Role", "Status", "Workload (Hours)", "Max Workload", "Utilization %", "Skills"];
      rows = report.records.map(r => [
        r.id,
        `"${(r.name || "").replace(/"/g, '""')}"`,
        `"${(r.role || "").replace(/"/g, '""')}"`,
        r.status,
        r.workloadHours,
        r.maxWorkload,
        r.utilization,
        `"${(r.skills || "").replace(/"/g, '""')}"`
      ]);
    } else if (type === "INCIDENTS") {
      headers = ["Incident ID", "Timestamp", "Employee", "Type", "Affected Task", "Expected Duration", "Status"];
      rows = report.records.map(r => [
        r.id,
        `"${r.timestamp || ""}"`,
        `"${(r.employee || "").replace(/"/g, '""')}"`,
        `"${(r.type || "").replace(/"/g, '""')}"`,
        `"${(r.affectedTask || "").replace(/"/g, '""')}"`,
        `"${(r.expectedDuration || "").replace(/"/g, '""')}"`,
        r.status
      ]);
    } else {
      headers = ["Timestamp", "Task Title", "Employee", "Workload Delta", "Algorithm", "Outcome", "Reason / Details"];
      rows = report.records.map(r => [
        `"${r.timestamp || ""}"`,
        `"${(r.taskTitle || "").replace(/"/g, '""')}"`,
        `"${(r.employee || "").replace(/"/g, '""')}"`,
        `"${r.workloadDelta || ""}"`,
        `"${(r.algorithm || "Greedy Heuristic").replace(/"/g, '""')}"`,
        r.outcome || "",
        `"${(r.reason || "").replace(/"/g, '""')}"`
      ]);
    }

    const csvContent = [headers.join(","), ...rows.map(r => r.join(","))].join("\n");
    const blob = new Blob([csvContent], { type: "text/csv;charset=utf-8;" });
    const url = URL.createObjectURL(blob);
    const link = document.createElement("a");
    link.setAttribute("href", url);
    link.setAttribute("download", `TaskFlow_${type}_Report_${new Date().toISOString().slice(0, 10)}.csv`);
    document.body.appendChild(link);
    link.click();
    document.body.removeChild(link);
    showToast(`Exported ${rows.length} filtered report records to CSV.`, "success");
    return;
  }

  if (state.assignmentsHistory.length === 0) {
    showToast("No assignment history to export.", "warning");
    return;
  }

  const headers = ["Assignment ID", "Timestamp", "Task ID", "Task Title", "Employee ID", "Employee Name", "Workload Before", "Workload After", "Algorithm", "Outcome", "Reason", "Reassigned"];
  const rows = state.assignmentsHistory.map(a => [
    a.id,
    `"${a.assignmentTime || ""}"`,
    a.taskId || "",
    `"${(a.taskTitle || "").replace(/"/g, '""')}"`,
    a.employeeId || "",
    `"${(a.employeeName || "").replace(/"/g, '""')}"`,
    a.workloadBefore !== null ? a.workloadBefore : "",
    a.workloadAfter !== null ? a.workloadAfter : "",
    `"${a.algorithm || "Greedy Minimum Workload"}"`,
    a.outcome || "",
    `"${(a.reason || "").replace(/"/g, '""')}"`,
    a.reassigned ? "YES" : "NO"
  ]);

  const csvContent = [headers.join(","), ...rows.map(r => r.join(","))].join("\n");
  const blob = new Blob([csvContent], { type: "text/csv;charset=utf-8;" });
  const url = URL.createObjectURL(blob);
  const link = document.createElement("a");
  link.setAttribute("href", url);
  link.setAttribute("download", `assignment_history_${new Date().toISOString().slice(0, 10)}.csv`);
  document.body.appendChild(link);
  link.click();
  document.body.removeChild(link);
  showToast("Assignment history exported to CSV.", "success");
}

// Notification Drawer Toggle
function toggleNotificationDropdown() {
  const dropdown = $("notification-dropdown");
  dropdown.classList.toggle("active");
  if (dropdown.classList.contains("active")) {
    renderNotificationList();
  }
}

function renderNotificationList() {
  const container = $("notif-list-container");
  if (state.notifications.length === 0) {
    container.innerHTML = `<div class="empty-data-state" style="padding:20px;">No notifications yet.</div>`;
    return;
  }

  container.innerHTML = state.notifications.map(n => {
    let circleClass = "info";
    let icon = "ℹ️";
    if (n.type === "EMERGENCY") { circleClass = "emergency"; icon = "🚨"; }
    else if (n.type === "ALERT") { circleClass = "alert"; icon = "⚠️"; }
    else if (n.type === "TASK_ASSIGNED" || n.type === "TASK_COMPLETED") { circleClass = "task"; icon = "📋"; }

    return `
      <div class="notif-item ${n.read ? "" : "unread"}" onclick="window.markNotificationRead(${n.id})">
        <div class="notif-icon-circle ${circleClass}">${icon}</div>
        <div class="notif-content">
          <p>${escapeHTML(n.message)}</p>
          <time>${formatDate(n.createdAt)}</time>
        </div>
      </div>
    `;
  }).join("");
}

async function markNotificationRead(id) {
  try {
    await apiRequest(`/notifications/${id}/read`, { method: "PATCH" });
    const notif = state.notifications.find(n => n.id === id);
    if (notif) notif.read = true;
    updateNotificationBadge();
    renderNotificationList();
  } catch (err) {
    console.error("Failed to mark notification read", err);
  }
}

async function markAllNotificationsRead() {
  try {
    const empId = (state.currentUser && state.currentUser.role === "EMPLOYEE") ? state.currentUser.employeeId : null;
    const url = empId ? `/notifications/read-all?employeeId=${empId}` : "/notifications/read-all";
    await apiRequest(url, { method: "POST" });
    state.notifications.forEach(n => n.read = true);
    updateNotificationBadge();
    renderNotificationList();
    showToast("All notifications marked as read.", "info");
  } catch (err) {
    console.error("Failed to mark all read", err);
  }
}

// Window attachments for inline event handlers & global access
window.toggleEmployeeAvailability = toggleEmployeeAvailability;
window.openEditEmployeeModal = openEditEmployeeModal;
window.confirmDeleteEmployee = confirmDeleteEmployee;
window.openEditTaskModal = openEditTaskModal;
window.confirmDeleteTask = confirmDeleteTask;
window.openReassignModalForTask = openReassignModalForTask;
window.selectReassignCandidate = selectReassignCandidate;
window.openCompleteTaskModal = openCompleteTaskModal;
window.openReportEmergencyForTask = openReportEmergencyForTask;
window.startTask = startTask;
window.acknowledgeEmergency = acknowledgeEmergency;
window.openResolveEmergencyModal = openResolveEmergencyModal;
window.markNotificationRead = markNotificationRead;
window.runAutomaticAssignment = runAutomaticAssignment;
window.openAddEmployeeModal = openAddEmployeeModal;
window.openAddTaskModal = openAddTaskModal;
window.openImportModal = openImportModal;
window.exportHistoryToCSV = exportHistoryToCSV;
window.loginUser = loginUser;
window.logoutUser = logoutUser;
window.loadAllData = loadAllData;
window.navigateToPage = navigateToPage;

// =========================================================================
// EVENT LISTENERS & INITIALIZATION
// =========================================================================
document.addEventListener("DOMContentLoaded", async () => {
  // 1. Navigation Click Handlers
  $$(".nav-btn").forEach(btn => {
    btn.addEventListener("click", () => navigateToPage(btn.dataset.page));
  });

  // 2. Role Switcher in Topbar
  $("header-role-switcher").addEventListener("change", (e) => {
    const selected = e.target.value;
    if (selected === "MANAGER") {
      loginUser("manager", "manager123");
    } else {
      // Switch to first employee or Alsaba
      const emp = state.employees.find(e => e.email) || { email: "emp1@company.com" };
      loginUser(emp.email, "employee123");
    }
  });

  // 3. Login Form Submit
  $("login-form").addEventListener("submit", (e) => {
    e.preventDefault();
    const u = $("login-username").value.trim();
    const p = $("login-password").value.trim();
    loginUser(u, p);
  });

  // 4. Quick Demo Switcher Buttons
  $("quick-login-manager").addEventListener("click", () => loginUser("manager", "manager123"));
  $("quick-login-emp1").addEventListener("click", () => loginUser("alsaba@company.com", "employee123"));
  $("quick-login-emp2").addEventListener("click", () => loginUser("emp2@company.com", "employee123"));
  $("logout-button").addEventListener("click", logoutUser);

  // 5. Automatic Assignment Buttons
  $("hero-run-assignment-btn").addEventListener("click", runAutomaticAssignment);
  $("tasks-run-assignment-btn").addEventListener("click", runAutomaticAssignment);
  const openResBtn = $("open-assignment-results-btn");
  if (openResBtn) {
    openResBtn.addEventListener("click", () => {
      if (state.lastAssignmentResults && state.lastAssignmentResults.length > 0) {
        renderAssignmentResultsModal(state.lastAssignmentResults);
      } else {
        showToast("No assignment results to display yet. Run Automatic Assignment first.", "info");
      }
    });
  }

  // 6. Modal Openers
  $("open-add-employee-modal").addEventListener("click", openAddEmployeeModal);
  $("open-add-task-modal").addEventListener("click", openAddTaskModal);
  $("bulk-import-emp-btn").addEventListener("click", () => openImportModal("employees"));
  $("bulk-import-tasks-btn").addEventListener("click", () => openImportModal("tasks"));
  $("export-history-csv-btn").addEventListener("click", exportHistoryToCSV);

  // 7. Modal Closers
  $$("[data-close]").forEach(btn => {
    btn.addEventListener("click", () => {
      const modal = $(btn.dataset.close);
      if (modal) modal.classList.remove("active");
    });
  });

  // 8. Form Submissions & Interactive Builders
  const addSkillBtn = $("btn-add-skill-prof");
  if (addSkillBtn) {
    addSkillBtn.addEventListener("click", addSkillToModal);
  }
  const skillNameInput = $("modal-skill-name-input");
  if (skillNameInput) {
    skillNameInput.addEventListener("keydown", (e) => {
      if (e.key === "Enter") {
        e.preventDefault();
        addSkillToModal();
      }
    });
  }

  $("employee-form").addEventListener("submit", saveEmployee);
  $("task-form").addEventListener("submit", saveTask);
  $("complete-task-form").addEventListener("submit", submitCompleteTask);
  $("employee-report-emergency-form").addEventListener("submit", submitEmployeeEmergency);
  $("resolve-emergency-form").addEventListener("submit", submitResolveEmergency);
  $("confirm-reassign-btn").addEventListener("click", confirmReassignTask);

  // 9. File Dropzone & Import
  const dropzone = $("file-dropzone");
  const fileInput = $("import-file-input");
  dropzone.addEventListener("click", () => fileInput.click());
  fileInput.addEventListener("change", (e) => {
    if (e.target.files.length > 0) {
      state.selectedImportFile = e.target.files[0];
      $("import-selected-file-name").textContent = `Selected: ${state.selectedImportFile.name} (${(state.selectedImportFile.size / 1024).toFixed(1)} KB)`;
      $("import-selected-file-name").style.display = "block";
      $("submit-import-btn").disabled = false;
    }
  });

  dropzone.addEventListener("dragover", (e) => { e.preventDefault(); dropzone.classList.add("dragover"); });
  dropzone.addEventListener("dragleave", () => dropzone.classList.remove("dragover"));
  dropzone.addEventListener("drop", (e) => {
    e.preventDefault();
    dropzone.classList.remove("dragover");
    if (e.dataTransfer.files.length > 0) {
      state.selectedImportFile = e.dataTransfer.files[0];
      $("import-selected-file-name").textContent = `Selected: ${state.selectedImportFile.name}`;
      $("import-selected-file-name").style.display = "block";
      $("submit-import-btn").disabled = false;
    }
  });

  $("submit-import-btn").addEventListener("click", submitBulkImport);

  // 10. Filters & Search Inputs
  $("employee-search-input").addEventListener("input", renderEmployeesPage);
  $("employee-skill-filter").addEventListener("change", renderEmployeesPage);
  $("employee-avail-filter").addEventListener("change", renderEmployeesPage);

  $("task-search-input").addEventListener("input", renderTasksPage);
  $("task-status-filter").addEventListener("change", renderTasksPage);
  $("task-priority-filter").addEventListener("change", renderTasksPage);
  $("task-skill-filter").addEventListener("change", renderTasksPage);

  // 11. Notification Bell & Dropdown
  $("notif-bell-btn").addEventListener("click", toggleNotificationDropdown);
  $("mark-all-read-btn").addEventListener("click", markAllNotificationsRead);

  // 11b. Settings: Heuristic Weight Configuration Listeners
  const skillSlider = $("config-skill-slider");
  const workloadSlider = $("config-workload-slider");
  const availSlider = $("config-avail-slider");
  const relSlider = $("config-rel-slider");

  if (skillSlider) skillSlider.addEventListener("input", recalculateWeightsUI);
  if (workloadSlider) workloadSlider.addEventListener("input", recalculateWeightsUI);
  if (availSlider) availSlider.addEventListener("input", recalculateWeightsUI);
  if (relSlider) relSlider.addEventListener("input", recalculateWeightsUI);

  const resetBtn = $("config-reset-defaults-btn");
  if (resetBtn) resetBtn.addEventListener("click", resetAssignmentConfigDefaults);

  const saveConfigBtn = $("config-save-btn");
  if (saveConfigBtn) saveConfigBtn.addEventListener("click", saveAssignmentConfig);

  const previewConfigBtn = $("config-preview-btn");
  if (previewConfigBtn) previewConfigBtn.addEventListener("click", previewAssignmentConfigScoring);

  // 11c. Reports: Filtering & Official PDF Download Listeners
  const reportTypeSel = $("report-type-select");
  if (reportTypeSel) reportTypeSel.addEventListener("change", fetchReportData);

  const applyReportFiltersBtn = $("apply-report-filters-btn");
  if (applyReportFiltersBtn) applyReportFiltersBtn.addEventListener("click", fetchReportData);

  const resetReportFiltersBtn = $("reset-report-filters-btn");
  if (resetReportFiltersBtn) resetReportFiltersBtn.addEventListener("click", resetReportFilters);

  const reportStartDate = $("report-start-date");
  if (reportStartDate) reportStartDate.addEventListener("change", fetchReportData);

  const reportEndDate = $("report-end-date");
  if (reportEndDate) reportEndDate.addEventListener("change", fetchReportData);

  const downloadPdfBtn = $("download-official-pdf-btn");
  if (downloadPdfBtn) downloadPdfBtn.addEventListener("click", downloadOfficialPdfReport);

  // 11d. Dashboard Workload & Dedicated Pending Queue Interactive Listeners
  const empSearchInput = $("dashboard-emp-search-input");
  if (empSearchInput) empSearchInput.addEventListener("input", renderDashboardEmployeeWorkload);

  const empAvailFilter = $("dashboard-emp-avail-filter");
  if (empAvailFilter) empAvailFilter.addEventListener("change", renderDashboardEmployeeWorkload);

  const empSortSelect = $("dashboard-emp-sort-select");
  if (empSortSelect) empSortSelect.addEventListener("change", renderDashboardEmployeeWorkload);

  const pendingSearch = $("dashboard-pending-search");
  if (pendingSearch) pendingSearch.addEventListener("input", renderDashboardPendingQueue);

  const pendingPriority = $("dashboard-pending-priority-filter");
  if (pendingPriority) pendingPriority.addEventListener("change", renderDashboardPendingQueue);

  const pendingAging = $("dashboard-pending-aging-filter");
  if (pendingAging) pendingAging.addEventListener("change", renderDashboardPendingQueue);

  const pendingSort = $("dashboard-pending-sort");
  if (pendingSort) pendingSort.addEventListener("change", renderDashboardPendingQueue);

  // Close notification dropdown when clicking outside
  document.addEventListener("click", (e) => {
    const dropdown = $("notification-dropdown");
    const bell = $("notif-bell-btn");
    if (dropdown && !dropdown.contains(e.target) && !bell.contains(e.target)) {
      dropdown.classList.remove("active");
    }
  });

  // 12. Check Stored Auth Session
  const savedAuth = localStorage.getItem("taskflow_auth");
  if (savedAuth) {
    try {
      state.currentUser = JSON.parse(savedAuth);
      if (!state.currentUser.authHeader) {
        state.currentUser.authHeader = "Basic " + btoa(
          (state.currentUser.username || "manager") + ":" +
          (state.currentUser.role === "EMPLOYEE" ? "employee123" : "manager123")
        );
        localStorage.setItem("taskflow_auth", JSON.stringify(state.currentUser));
      }
      applyUserSession();
    } catch (e) {
      await loginUser("manager", "manager123");
    }
  } else {
    // Default to manager for easy immediate review
    await loginUser("manager", "manager123");
  }

  // 13. Initialize Realtime Stream & Initial Data Fetch
  initRealtimeStream();
  await fetchAssignmentConfig();
  await loadAllData();
});

// =========================================================================
// PREEMPTED TASKS & AUTOMATIC REASSIGNMENT VIEW LOGIC
// =========================================================================

async function fetchPreemptedQueue(showToastNotice = false) {
  try {
    const queue = await apiRequest("/scheduling/preempted-queue");
    state.preemptedQueue = queue || [];
    renderPreemptedTasksPage();
    if (showToastNotice) showToast("Preempted tasks queue refreshed.", "info");
  } catch (err) {
    console.error("Failed to fetch preempted queue:", err);
  }
}
window.fetchPreemptedQueue = fetchPreemptedQueue;

function formatCountdownFromDeadline(deadlineStr, status) {
  if (status && status.toLowerCase() !== "paused") return "-";
  if (!deadlineStr) return "-";
  const target = new Date(deadlineStr).getTime();
  if (isNaN(target)) return "-";
  const diffSec = Math.floor((target - Date.now()) / 1000);
  if (diffSec <= 0) return "Expired (Auto-Reassigning)";
  const mins = Math.floor(diffSec / 60);
  const secs = diffSec % 60;
  if (mins < 60) {
    return `${String(mins).padStart(2, "0")}m ${String(secs).padStart(2, "0")}s`;
  }
  const hrs = Math.floor(mins / 60);
  const remMins = mins % 60;
  return `${String(hrs).padStart(2, "0")}h ${String(remMins).padStart(2, "0")}m`;
}

function getPreemptionUiStatus(t) {
  if (t.preemptionDisplayStatus) return t.preemptionDisplayStatus;
  const rs = (t.reassignmentStatus || "").toUpperCase();
  const st = (t.status || "").toLowerCase();
  if (rs === "REASSIGNING") return "Reassignment in Progress";
  if (rs === "REASSIGNED") return "Reassigned";
  if (rs === "RESUMED_ORIGINAL" || st === "in progress" || st === "completed") return "Resumed";
  if (rs === "NO_REPLACEMENT") return "Awaiting Reassignment";
  return "Waiting to Resume";
}

function renderPreemptedTasksPage() {
  const queue = state.preemptedQueue || [];
  if ($("preempted-configured-timeout")) {
    $("preempted-configured-timeout").textContent = state.config.preemptionTimeoutMinutes || 30;
  }

  // Update 4 Status Cards using unified status labels
  const waitingCount = queue.filter(t => getPreemptionUiStatus(t) === "Waiting to Resume").length;
  const reassignedCount = queue.filter(t => getPreemptionUiStatus(t) === "Reassigned").length;
  const resumedCount = queue.filter(t => getPreemptionUiStatus(t) === "Resumed").length;
  const failedCount = queue.filter(t => {
    const s = getPreemptionUiStatus(t);
    return s === "Awaiting Reassignment" || s === "Reassignment in Progress";
  }).length;

  if ($("preempted-stat-waiting")) $("preempted-stat-waiting").textContent = waitingCount;
  if ($("preempted-stat-reassigned")) $("preempted-stat-reassigned").textContent = reassignedCount;
  if ($("preempted-stat-resumed")) $("preempted-stat-resumed").textContent = resumedCount;
  if ($("preempted-stat-failed")) $("preempted-stat-failed").textContent = failedCount;

  filterPreemptedTable();

  // Start live countdown ticker if not already running
  if (!state.preemptedCountdownInterval) {
    state.preemptedCountdownInterval = setInterval(() => {
      if (state.activePage === "manager-preempted") {
        document.querySelectorAll(".preempted-live-countdown").forEach(el => {
          const dl = el.getAttribute("data-deadline");
          const st = el.getAttribute("data-status");
          el.textContent = formatCountdownFromDeadline(dl, st);
        });
      }
    }, 1000);
  }
}

function filterPreemptedTable() {
  const tbody = $("preempted-queue-tbody");
  if (!tbody) return;

  const search = ($("preempted-search-input")?.value || "").toLowerCase().trim();
  const statusFilter = $("preempted-filter-status")?.value || "ALL";
  const prioFilter = $("preempted-filter-priority")?.value || "ALL";
  const reasonFilter = $("preempted-filter-reason")?.value || "ALL";
  const sortBy = $("preempted-sort-select")?.value || "countdown";

  let list = state.preemptedQueue || [];

  list = list.filter(t => {
    const dStatus = getPreemptionUiStatus(t);
    if (statusFilter !== "ALL" && dStatus !== statusFilter) return false;
    if (prioFilter !== "ALL" && (t.priority || "Medium").toUpperCase() !== prioFilter) return false;
    if (reasonFilter !== "ALL" && (t.reassignmentReason || "TIMEOUT").toUpperCase() !== reasonFilter) return false;
    if (search) {
      const hay = `${t.id} ${t.title} ${t.originalEmployeeName || ""} ${t.replacementEmployeeName || ""} ${t.assignedEmployeeName || ""} ${t.requiredSkill || ""}`.toLowerCase();
      if (!hay.includes(search)) return false;
    }
    return true;
  });

  const pRank = { critical: 0, high: 1, medium: 2, low: 3 };
  list.sort((a, b) => {
    if (sortBy === "waiting") {
      return (b.preemptionWaitingMinutes || 0) - (a.preemptionWaitingMinutes || 0);
    }
    if (sortBy === "priority") {
      return (pRank[(a.priority || "medium").toLowerCase()] ?? 2) - (pRank[(b.priority || "medium").toLowerCase()] ?? 2);
    }
    if (sortBy === "lastAction") {
      return (b.lastActionAt || b.preemptedAt || "").localeCompare(a.lastActionAt || a.preemptedAt || "");
    }
    return (a.reassignmentDeadline || "9999").localeCompare(b.reassignmentDeadline || "9999");
  });

  if (list.length === 0) {
    tbody.innerHTML = `<tr><td colspan="11" class="empty-data-state" style="padding: 28px; text-align: center; color: var(--text-muted);">No preempted tasks match the active filter criteria.</td></tr>`;
    return;
  }

  tbody.innerHTML = list.map(t => {
    const prioClass = (t.priority || "Medium").toLowerCase();
    const dStatus = getPreemptionUiStatus(t);
    let statusBadge = `<span class="badge pending">Waiting to Resume</span>`;
    if (dStatus === "Reassigned") statusBadge = `<span class="badge completed">Reassigned</span>`;
    else if (dStatus === "Resumed") statusBadge = `<span class="badge inprogress">Resumed</span>`;
    else if (dStatus === "Reassignment in Progress") statusBadge = `<span class="badge assigned">Reassignment in Progress</span>`;
    else if (dStatus === "Awaiting Reassignment") statusBadge = `<span class="badge critical">Awaiting Reassignment</span>`;

    const origEmp = t.originalEmployeeName || t.assignedEmployeeName || "Unassigned";
    const replEmp = t.replacementEmployeeName ? `<span style="font-weight:600; color:var(--primary);">${escapeHTML(t.replacementEmployeeName)}</span>` : `<span style="color:var(--text-muted);">-</span>`;
    const reason = t.reassignmentReason || "TIMEOUT";
    let reasonBadge = `<span class="badge" style="font-size:11px;">${escapeHTML(reason)}</span>`;
    if (reason === "EMERGENCY") reasonBadge = `<span class="badge critical" style="font-size:11px;">EMERGENCY</span>`;

    const progress = t.progressPercentage || 0;
    const remHours = t.remainingDurationHours !== null && t.remainingDurationHours !== undefined ? t.remainingDurationHours : (t.durationHours || 2);
    const countdownText = formatCountdownFromDeadline(t.reassignmentDeadline, t.status);

    const isPaused = t.status && (t.status.toLowerCase() === "paused" || t.status.toLowerCase() === "preempted");
    const canReassign = isPaused && dStatus !== "Reassignment in Progress";

    return `
      <tr>
        <td>
          <div style="font-weight:600; color:var(--text-main);">#${t.id} · ${escapeHTML(t.title)}</div>
          <div style="font-size:11px; color:var(--text-muted);">Skill: ${escapeHTML(t.requiredSkill)}</div>
        </td>
        <td>${escapeHTML(origEmp)}</td>
        <td><span class="priority-tag priority-${prioClass}">${escapeHTML(t.priority || "Medium")}</span></td>
        <td>
          <div style="display:flex; align-items:center; gap:8px;">
            <div style="width:64px; height:6px; background:#e2e8f0; border-radius:4px; overflow:hidden;">
              <div style="width:${progress}%; height:100%; background:var(--accent-lime-bright);"></div>
            </div>
            <span class="monospace" style="font-size:12px;">${progress}%</span>
          </div>
        </td>
        <td class="monospace">${remHours}h</td>
        <td>
          <div class="monospace" style="font-size:12px; font-weight:600;">${escapeHTML(t.preemptionWaitingFormatted || "-")}</div>
          <div style="font-size:10.5px; color:var(--text-muted);">${t.preemptedAt ? formatDate(t.preemptedAt) : "-"}</div>
        </td>
        <td>
          <span class="monospace preempted-live-countdown" data-deadline="${escapeHTML(t.reassignmentDeadline || "")}" data-status="${escapeHTML(t.status || "")}" style="font-weight:600; color:${countdownText.includes("Expired") ? "var(--danger)" : "var(--text-main)"};">
            ${escapeHTML(countdownText)}
          </span>
        </td>
        <td>${statusBadge}</td>
        <td>
          <div>${replEmp}</div>
          <div style="font-size:10.5px; color:var(--text-muted);">${t.lastActionAt ? formatDate(t.lastActionAt) : "-"}</div>
        </td>
        <td>${reasonBadge}</td>
        <td style="text-align: right; white-space: nowrap;">
          <button class="btn btn-sm btn-secondary" onclick="window.openPreemptedTaskDetail(${t.id})">View Details</button>
          ${canReassign ? `<button class="btn btn-sm btn-primary" style="margin-left:6px;" onclick="window.triggerImmediateReassignment(${t.id})">Reassign Now</button>` : ""}
        </td>
      </tr>
    `;
  }).join("");
}
window.filterPreemptedTable = filterPreemptedTable;

function openPreemptedTaskDetail(taskId) {
  const t = (state.preemptedQueue || []).find(x => x.id === taskId) || (state.tasks || []).find(x => x.id === taskId);
  if (!t) return;
  state.selectedPreemptedTaskId = taskId;

  const dStatus = getPreemptionUiStatus(t);
  if ($("ptd-title")) $("ptd-title").textContent = `Task #${t.id}: ${t.title}`;
  if ($("ptd-subtitle")) $("ptd-subtitle").textContent = `Priority: ${t.priority} · Skill: ${t.requiredSkill} · Workflow: ${dStatus}`;

  const reassignBtn = $("ptd-reassign-btn");
  if (reassignBtn) {
    const isPaused = t.status && (t.status.toLowerCase() === "paused" || t.status.toLowerCase() === "preempted");
    reassignBtn.style.display = isPaused ? "inline-flex" : "none";
  }

  const origEmp = t.originalEmployeeName || t.assignedEmployeeName || "None";
  const replEmp = t.replacementEmployeeName || "Pending Assignment";
  const progress = t.progressPercentage || 0;
  const remHours = t.remainingDurationHours !== null && t.remainingDurationHours !== undefined ? t.remainingDurationHours : (t.durationHours || 2);
  const preemptedAtFormatted = t.preemptedAt ? formatDate(t.preemptedAt) : "Not recorded";
  const deadlineFormatted = t.reassignmentDeadline ? formatDate(t.reassignmentDeadline) : "Cleared / Completed";

  const prRecord = (state.preemptions || []).find(p => p.preemptedTaskId === taskId);
  const reassignedAtFormatted = prRecord && prRecord.reassignedAt ? formatDate(prRecord.reassignedAt) : (dStatus === "Reassigned" ? "Just completed" : "-");
  const historyRows = (state.assignmentsHistory || []).filter(a => a.taskId === taskId).slice(0, 6);
  const historyHtml = historyRows.length > 0
    ? historyRows.map(a => `
        <tr>
          <td>${formatDate(a.assignmentTime)}</td>
          <td>${a.previousEmployeeName ? `${escapeHTML(a.previousEmployeeName)} &rarr; ` : ""}${escapeHTML(a.employeeName || "Unassigned")}</td>
          <td><span class="badge ${a.outcome === "REASSIGNED" ? "assigned" : (a.outcome === "PREEMPTED" ? "paused" : "completed")}">${escapeHTML(a.statusTransition || a.outcome)}</span></td>
          <td style="font-size:12px;">${escapeHTML(a.reason || "-")}</td>
        </tr>
      `).join("")
    : `<tr><td colspan="4" class="empty-data-state">No task history events recorded yet.</td></tr>`;

  const body = $("ptd-body");
  if (body) {
    body.innerHTML = `
      <div class="grid-2" style="gap: 12px; margin-bottom: 14px;">
        <div style="background:#f8fafc; padding:12px; border-radius:6px; border:1px solid var(--border);">
          <div style="font-size:11px; color:var(--text-muted); font-weight:600; text-transform:uppercase;">Original Assignee</div>
          <div style="font-size:14px; font-weight:700; margin-top:4px;">${escapeHTML(origEmp)}</div>
        </div>
        <div style="background:#f8fafc; padding:12px; border-radius:6px; border:1px solid var(--border);">
          <div style="font-size:11px; color:var(--text-muted); font-weight:600; text-transform:uppercase;">Replacement Employee</div>
          <div style="font-size:14px; font-weight:700; margin-top:4px; color:var(--primary);">${escapeHTML(replEmp)}</div>
        </div>
        <div style="background:#f8fafc; padding:12px; border-radius:6px; border:1px solid var(--border);">
          <div style="font-size:11px; color:var(--text-muted); font-weight:600; text-transform:uppercase;">Previous Checkpoint &amp; Remaining</div>
          <div style="font-size:14px; font-weight:700; margin-top:4px;">${progress}% saved · ${remHours}h remaining</div>
        </div>
        <div style="background:#f8fafc; padding:12px; border-radius:6px; border:1px solid var(--border);">
          <div style="font-size:11px; color:var(--text-muted); font-weight:600; text-transform:uppercase;">Trigger &amp; Workflow Status</div>
          <div style="font-size:13px; font-weight:600; margin-top:4px;">${escapeHTML(t.reassignmentReason || "TIMEOUT")} · ${escapeHTML(dStatus)}</div>
        </div>
        <div style="background:#f8fafc; padding:12px; border-radius:6px; border:1px solid var(--border);">
          <div style="font-size:11px; color:var(--text-muted); font-weight:600; text-transform:uppercase;">Preemption Timestamp</div>
          <div style="font-size:13px; font-weight:600; margin-top:4px;">${escapeHTML(preemptedAtFormatted)}</div>
        </div>
        <div style="background:#f8fafc; padding:12px; border-radius:6px; border:1px solid var(--border);">
          <div style="font-size:11px; color:var(--text-muted); font-weight:600; text-transform:uppercase;">Reassignment Timestamp / Deadline</div>
          <div style="font-size:13px; font-weight:600; margin-top:4px;">${escapeHTML(reassignedAtFormatted)} <span style="color:var(--text-muted); font-weight:400;">(DL: ${escapeHTML(deadlineFormatted)})</span></div>
        </div>
      </div>
      <div style="background:#fffbeb; border:1px solid #fde68a; border-radius:6px; padding:12px; font-size:13px; color:#92400e; margin-bottom:14px;">
        <strong>Diagnostic Note:</strong> ${escapeHTML(t.preemptionMessage || (prRecord ? prRecord.reason : "") || "Task paused by higher-priority preemption and scheduled for reassignment evaluation.")}
      </div>
      <div>
        <div style="font-size:11px; color:var(--text-muted); font-weight:700; text-transform:uppercase; margin-bottom:6px;">Task Ownership &amp; Preemption History</div>
        <div class="table-responsive"><table class="custom-table"><thead><tr><th>Timestamp</th><th>Ownership</th><th>Transition</th><th>Reason</th></tr></thead><tbody>${historyHtml}</tbody></table></div>
      </div>
    `;
  }

  openModal("preempted-task-detail-modal");
}
window.openPreemptedTaskDetail = openPreemptedTaskDetail;

function renderActivityHistoryPage() {
  const tbody = $("activity-history-tbody");
  if (!tbody) return;

  const search = ($("activity-search-input")?.value || "").toLowerCase().trim();
  const outcomeFilter = ($("activity-outcome-filter")?.value || "ALL").toUpperCase();

  const filtered = (state.assignmentsHistory || []).filter(a => {
    if (outcomeFilter !== "ALL" && (a.outcome || "").toUpperCase() !== outcomeFilter) return false;
    if (search) {
      const hay = `${a.taskId || ""} ${a.taskTitle || ""} ${a.previousEmployeeName || ""} ${a.employeeName || ""} ${a.reason || ""} ${a.statusTransition || ""}`.toLowerCase();
      if (!hay.includes(search)) return false;
    }
    return true;
  });

  if (filtered.length === 0) {
    tbody.innerHTML = `<tr><td colspan="8" class="empty-data-state">No audit trail records match the selected filters.</td></tr>`;
    return;
  }

  tbody.innerHTML = filtered.slice(0, 150).map(a => {
    const out = (a.outcome || "").toUpperCase();
    let badgeCls = "pending";
    if (out === "SUCCESS" || out === "COMPLETED") badgeCls = "completed";
    else if (out === "REASSIGNED") badgeCls = "assigned";
    else if (out === "PREEMPTED") badgeCls = "paused";
    else if (out === "FAILED") badgeCls = "critical";

    const transitionLabel = a.statusTransition || a.outcome || "LOGGED";
    const prevProg = a.previousProgress !== null && a.previousProgress !== undefined ? `${a.previousProgress}%` : "-";
    const qInfo = a.queuePosition ? `<span class="badge pending" style="font-size:10px; margin-left:4px;">Q#${a.queuePosition}</span>` : "";
    const reasonText = a.conflictReason ? `[Conflict/Retry] ${a.conflictReason}` : (a.reason || "-");

    return `
      <tr>
        <td class="monospace"><strong>#${a.taskId || "-"}</strong>${qInfo}</td>
        <td><strong>${escapeHTML(a.taskTitle || "Task")}</strong></td>
        <td>${escapeHTML(a.previousEmployeeName || "-")}</td>
        <td><strong>${escapeHTML(a.employeeName || "Unassigned")}</strong></td>
        <td class="monospace">${prevProg}</td>
        <td><span class="badge ${badgeCls}"><span class="badge-dot"></span>${escapeHTML(transitionLabel)}</span></td>
        <td style="max-width:300px; white-space:normal; font-size:12px;">${escapeHTML(reasonText)}</td>
        <td class="monospace" style="font-size:11px;">${formatDate(a.assignmentTime)}</td>
      </tr>
    `;
  }).join("");
}
window.renderActivityHistoryPage = renderActivityHistoryPage;

async function triggerImmediateReassignment(taskId) {
  try {
    const res = await apiRequest(`/scheduling/preempted/${taskId}/reassign`, {
      method: "POST",
      body: JSON.stringify({ reason: "MANUAL" })
    });
    if (res && res.success) {
      showToast(res.message || "Task reassigned successfully!", "success");
    } else {
      showToast((res && res.message) || "No eligible replacement employee available.", "warning");
    }
    closeModal("preempted-task-detail-modal");
    await loadAllData(false);
  } catch (err) {
    showToast("Reassignment failed: " + err.message, "danger");
  }
}
window.triggerImmediateReassignment = triggerImmediateReassignment;

window.triggerImmediateReassignmentFromModal = function() {
  if (state.selectedPreemptedTaskId) {
    triggerImmediateReassignment(state.selectedPreemptedTaskId);
  }
};
