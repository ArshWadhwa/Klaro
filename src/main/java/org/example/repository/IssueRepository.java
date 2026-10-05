package org.example.repository;

import org.example.entity.Issue;
import org.example.entity.Project;
import org.example.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface IssueRepository extends JpaRepository<Issue,Long> {

    List<Issue> findByProject(Project project);

    List<Issue> findByProjectId(Long projectId);

    List<Issue> findByStatus(Issue.Status status);

    List<Issue> findByAssignedTo(User user);

    List<Issue> findByCreatedBy(User user);

    /**
     * Returns all issues from projects that the given user has access to:
     * - Projects in groups where the user is a member
     * - Projects created by the user directly
     */
    @Query("""
        SELECT DISTINCT i FROM Issue i
        WHERE i.project IN (
            SELECT p FROM Project p
            WHERE p.createdBy.id = :userId
               OR (p.group IS NOT NULL AND :userId IN (
                   SELECT m.id FROM p.group.members m
               ))
        )
    """)
    List<Issue> findIssuesAccessibleByUser(@Param("userId") Long userId);

}

