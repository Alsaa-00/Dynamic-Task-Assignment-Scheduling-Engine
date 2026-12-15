package com.taskengine.service;

import com.taskengine.config.AssignmentScoringConfig;
import com.taskengine.controller.AssignmentConfigurationController;
import com.taskengine.dto.AssignmentConfigurationDto;
import com.taskengine.model.AssignmentConfiguration;
import com.taskengine.repository.AssignmentConfigurationRepository;
import com.taskengine.repository.EmployeeRepository;
import com.taskengine.repository.TaskItemRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
public class ConfigurationTest {

    @Mock
    private AssignmentConfigurationRepository repository;

    @Mock
    private TaskItemRepository taskRepository;

    @Mock
    private EmployeeRepository employeeRepository;

    @Mock
    private StreamService streamService;

    private AssignmentScoringConfig scoringConfig;
    private AssignmentConfigurationService configurationService;
    private AssignmentConfigurationController controller;

    @BeforeEach
    void setUp() {
        scoringConfig = new AssignmentScoringConfig();
        configurationService = new AssignmentConfigurationService(
                repository,
                scoringConfig,
                taskRepository,
                employeeRepository,
                streamService
        );
        controller = new AssignmentConfigurationController(configurationService);
    }

    @Test
    @DisplayName("Configuration: Default configuration loads with 40/30/20/10 weights")
    void testConfiguration_DefaultWeightsLoaded() {
        when(repository.findById(1)).thenReturn(Optional.empty());

        configurationService.init();

        assertEquals(0.40, scoringConfig.getSkillWeight());
        assertEquals(0.30, scoringConfig.getWorkloadWeight());
        assertEquals(0.20, scoringConfig.getAvailabilityWeight());
        assertEquals(0.10, scoringConfig.getReliabilityWeight());
        verify(repository, times(1)).save(any(AssignmentConfiguration.class));
    }

    @Test
    @DisplayName("Configuration: Valid custom weights are normalized, persisted, and update in-memory engine")
    void testConfiguration_ValidWeightsSaved() {
        // Manager provides 50%, 25%, 15%, 10%
        AssignmentConfigurationDto dto = new AssignmentConfigurationDto(
                50.0, 25.0, 15.0, 10.0, LocalDateTime.now(), "manager"
        );

        when(repository.findById(1)).thenReturn(Optional.of(new AssignmentConfiguration()));
        when(repository.save(any(AssignmentConfiguration.class))).thenAnswer(inv -> inv.getArgument(0));

        Authentication managerAuth = new TestingAuthenticationToken("manager", "pwd", "ROLE_MANAGER");
        ResponseEntity<AssignmentConfigurationDto> response = controller.updateConfiguration(dto, managerAuth);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(0.50, scoringConfig.getSkillWeight(), 0.001);
        assertEquals(0.25, scoringConfig.getWorkloadWeight(), 0.001);
        assertEquals(0.15, scoringConfig.getAvailabilityWeight(), 0.001);
        assertEquals(0.10, scoringConfig.getReliabilityWeight(), 0.001);
    }

    @Test
    @DisplayName("Configuration: Invalid weight total (not summing to 100% or 1.0) is rejected")
    void testConfiguration_InvalidWeightTotalRejected() {
        // Sums to 120%
        AssignmentConfigurationDto invalidDto = new AssignmentConfigurationDto(
                50.0, 30.0, 20.0, 20.0, LocalDateTime.now(), "manager"
        );

        Authentication managerAuth = new TestingAuthenticationToken("manager", "pwd", "ROLE_MANAGER");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                controller.updateConfiguration(invalidDto, managerAuth));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatus());
        assertTrue(ex.getReason().contains("sum to 100%"));
    }

    @Test
    @DisplayName("Configuration: Negative weights are rejected")
    void testConfiguration_NegativeWeightsRejected() {
        AssignmentConfigurationDto negativeDto = new AssignmentConfigurationDto(
                -10.0, 50.0, 30.0, 30.0, LocalDateTime.now(), "manager"
        );

        Authentication managerAuth = new TestingAuthenticationToken("manager", "pwd", "ROLE_MANAGER");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                controller.updateConfiguration(negativeDto, managerAuth));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatus());
    }

    @Test
    @DisplayName("Security: Unauthorized employee role cannot modify heuristic configuration")
    void testConfiguration_EmployeeRoleForbidden() {
        AssignmentConfigurationDto dto = new AssignmentConfigurationDto(
                40.0, 30.0, 20.0, 10.0, LocalDateTime.now(), "employee"
        );

        Authentication employeeAuth = new TestingAuthenticationToken("alsaba@company.com", "pwd", "ROLE_EMPLOYEE");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () ->
                controller.updateConfiguration(dto, employeeAuth));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatus());
        assertTrue(ex.getReason().contains("Only managers"));
    }

    @Test
    @DisplayName("Configuration: Reset endpoint restores 40/30/20/10 defaults")
    void testConfiguration_ResetRestoresDefaults() {
        // Change weights first
        scoringConfig.setSkillWeight(0.60);
        scoringConfig.setWorkloadWeight(0.20);
        scoringConfig.setAvailabilityWeight(0.10);
        scoringConfig.setReliabilityWeight(0.10);

        when(repository.findById(1)).thenReturn(Optional.of(new AssignmentConfiguration()));
        when(repository.save(any(AssignmentConfiguration.class))).thenAnswer(inv -> inv.getArgument(0));

        Authentication managerAuth = new TestingAuthenticationToken("manager", "pwd", "ROLE_MANAGER");
        ResponseEntity<AssignmentConfigurationDto> response = controller.resetConfiguration(managerAuth);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(0.40, scoringConfig.getSkillWeight());
        assertEquals(0.30, scoringConfig.getWorkloadWeight());
        assertEquals(0.20, scoringConfig.getAvailabilityWeight());
        assertEquals(0.10, scoringConfig.getReliabilityWeight());
    }
}
