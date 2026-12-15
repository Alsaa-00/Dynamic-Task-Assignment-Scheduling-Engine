package com.taskengine.repository;

import com.taskengine.model.TaskItem;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import javax.persistence.LockModeType;
import java.util.List;
import java.util.Optional;

@Repository
public interface TaskItemRepository extends JpaRepository<TaskItem, Integer> {
    List<TaskItem> findByAssignedEmployeeId(Integer employeeId);
    List<TaskItem> findByStatus(String status);
    List<TaskItem> findByPriority(String priority);
    List<TaskItem> findByRequiredSkill(String requiredSkill);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM TaskItem t WHERE t.id = :id")
    Optional<TaskItem> findByIdForUpdate(@Param("id") int id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM TaskItem t WHERE t.assignedEmployeeId IS NULL AND (UPPER(t.status) = 'PENDING' OR UPPER(t.status) = 'UNASSIGNED') ORDER BY t.id ASC")
    List<TaskItem> findQueuedTasksForUpdate();
}
