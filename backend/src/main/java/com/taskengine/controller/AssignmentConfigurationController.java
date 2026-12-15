package com.taskengine.controller;

import com.taskengine.dto.AssignmentConfigurationDto;
import com.taskengine.dto.PreviewScoringResponseDto;
import com.taskengine.service.AssignmentConfigurationService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@RestController
@RequestMapping("/api/config/assignment")
@CrossOrigin(origins = "*")
public class AssignmentConfigurationController {

    private final AssignmentConfigurationService configurationService;

    public AssignmentConfigurationController(AssignmentConfigurationService configurationService) {
        this.configurationService = configurationService;
    }

    @GetMapping
    public ResponseEntity<AssignmentConfigurationDto> getConfiguration() {
        return ResponseEntity.ok(configurationService.getActiveConfiguration());
    }

    @PutMapping
    public ResponseEntity<AssignmentConfigurationDto> updateConfiguration(
            @RequestBody AssignmentConfigurationDto dto,
            Authentication authentication) {
        
        verifyManagerAuthorization(authentication);

        try {
            String username = authentication != null ? authentication.getName() : "manager";
            AssignmentConfigurationDto updated = configurationService.updateConfiguration(dto, username);
            return ResponseEntity.ok(updated);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @PostMapping("/reset")
    public ResponseEntity<AssignmentConfigurationDto> resetConfiguration(Authentication authentication) {
        verifyManagerAuthorization(authentication);
        String username = authentication != null ? authentication.getName() : "manager";
        return ResponseEntity.ok(configurationService.resetToDefaults(username));
    }

    @PostMapping("/preview")
    public ResponseEntity<List<PreviewScoringResponseDto>> previewConfiguration(
            @RequestBody AssignmentConfigurationDto dto) {
        try {
            return ResponseEntity.ok(configurationService.previewScoring(dto));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    private void verifyManagerAuthorization(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required.");
        }
        boolean isEmployee = authentication.getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equalsIgnoreCase("ROLE_EMPLOYEE"));
        if (isEmployee) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied: Only managers can configure assignment algorithm weights.");
        }
    }
}
