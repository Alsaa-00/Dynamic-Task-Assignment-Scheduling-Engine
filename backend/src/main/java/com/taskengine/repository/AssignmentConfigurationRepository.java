package com.taskengine.repository;

import com.taskengine.model.AssignmentConfiguration;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface AssignmentConfigurationRepository extends JpaRepository<AssignmentConfiguration, Integer> {
}
