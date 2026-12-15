package com.taskengine.controller;

import com.taskengine.service.PdfReportService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;

@RestController
@RequestMapping("/api/reports")
@CrossOrigin(origins = "*")
public class ReportController {

    private final PdfReportService reportService;

    public ReportController(PdfReportService reportService) {
        this.reportService = reportService;
    }

    @GetMapping("/data")
    public ResponseEntity<Map<String, Object>> getReportData(
            @RequestParam(name = "type", required = false, defaultValue = "SUMMARY") String type,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "priority", required = false) String priority,
            @RequestParam(name = "employeeId", required = false) String employeeId,
            @RequestParam(name = "startDate", required = false) String startDate,
            @RequestParam(name = "endDate", required = false) String endDate) {

        Integer empId = parseEmployeeId(employeeId);
        return ResponseEntity.ok(reportService.getReportData(type, status, priority, empId, startDate, endDate));
    }

    @GetMapping("/pdf")
    public ResponseEntity<byte[]> downloadPdfReport(
            @RequestParam(name = "type", required = false, defaultValue = "SUMMARY") String type,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "priority", required = false) String priority,
            @RequestParam(name = "employeeId", required = false) String employeeId,
            @RequestParam(name = "startDate", required = false) String startDate,
            @RequestParam(name = "endDate", required = false) String endDate) {

        Integer empId = parseEmployeeId(employeeId);
        byte[] pdfBytes = reportService.generatePdfReport(type, status, priority, empId, startDate, endDate);

        String timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmm"));
        String filename = String.format("TaskFlow_%s_Report_%s.pdf", type.toUpperCase(), timestamp);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_PDF);
        headers.setContentDispositionFormData("attachment", filename);
        headers.setContentLength(pdfBytes.length);
        headers.setCacheControl("must-revalidate, post-check=0, pre-check=0");

        return new ResponseEntity<>(pdfBytes, headers, HttpStatus.OK);
    }

    private Integer parseEmployeeId(String employeeId) {
        if (employeeId == null || employeeId.trim().isEmpty() || employeeId.equalsIgnoreCase("ALL")) {
            return null;
        }
        try {
            return Integer.parseInt(employeeId.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
