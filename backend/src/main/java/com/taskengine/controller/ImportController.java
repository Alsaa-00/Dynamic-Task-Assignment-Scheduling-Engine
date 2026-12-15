package com.taskengine.controller;

import com.taskengine.dto.ImportResponseDto;
import com.taskengine.service.ImportService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

@RestController
@RequestMapping("/api/import")
@CrossOrigin(origins = "*")
public class ImportController {

    private final ImportService importService;

    public ImportController(ImportService importService) {
        this.importService = importService;
    }

    @PostMapping(value = "/employees", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ImportResponseDto importEmployees(@RequestParam("file") MultipartFile file) {
        return importService.importEmployees(file);
    }

    @PostMapping(value = "/tasks", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ImportResponseDto importTasks(@RequestParam("file") MultipartFile file) {
        return importService.importTasks(file);
    }

    @GetMapping("/template/employees")
    public ResponseEntity<byte[]> getEmployeeTemplate() {
        String csv = "Name,Email,Role,Skills,Availability,MaxWorkload\n" +
                "Asha Rao,asha.rao@company.com,Backend Developer,\"Java, Spring Boot, SQL\",true,40\n" +
                "Riya Sen,riya.sen@company.com,Frontend Developer,\"React, JavaScript, CSS\",true,40\n" +
                "Kiran Kumar,kiran.kumar@company.com,Full Stack Developer,\"Java, React, SQL\",true,40\n" +
                "Dev Patel,dev.patel@company.com,DevOps Engineer,\"Docker, Kubernetes, AWS\",true,40\n";

        byte[] bytes = csv.getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"employees_template.csv\"")
                .contentType(MediaType.parseMediaType("text/csv"))
                .body(bytes);
    }

    @GetMapping("/template/tasks")
    public ResponseEntity<byte[]> getTaskTemplate() {
        LocalDate now = LocalDate.now();
        String csv = "Title,Description,RequiredSkill,DurationHours,Priority,Deadline\n" +
                "Implement JWT Authentication,Implement user login and token generation,Java,4,High," + now.plusDays(7) + "\n" +
                "Design Navigation Sidebar,Create responsive collapsible navigation,React js,3,Medium," + now.plusDays(10) + "\n" +
                "Build REST Endpoints,Develop CRUD APIs with Spring Boot,Spring Boot,4,High," + now.plusDays(8) + "\n" +
                "Database Index Optimization,Add composite indices to query tables,SQL,2,Low," + now.plusDays(12) + "\n" +
                "Security Vulnerability Audit,Perform pen-testing and code security scanning,Security,3,Critical," + now.plusDays(5) + "\n" +
                "DevOps Container Deployment,Deploy Kubernetes pods and configure ingress,DevOps,5,High," + now.plusDays(9) + "\n";

        byte[] bytes = csv.getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"tasks_template.csv\"")
                .contentType(MediaType.parseMediaType("text/csv"))
                .body(bytes);
    }
}
