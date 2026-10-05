package org.example.service;

import org.example.entity.Issue;
import org.example.entity.Role;
import org.example.entity.User;
import org.example.group.DashboardAnalytics;
import org.example.repository.IssueRepository;
import org.example.repository.ProjectRepository;
import org.example.repository.UserRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class AnalyticsService {

    @Autowired
    private IssueRepository issueRepository;

    @Autowired
    private ProjectRepository projectRepository;

    @Autowired
    private UserRepository userRepository;

    /**
     * Returns dashboard analytics scoped to the requesting user.
     * Admins see global counts; regular users see only their accessible data.
     */
    public DashboardAnalytics getDashboardAnalytics(String userEmail) {
        User user = userRepository.findByEmail(userEmail)
                .orElseThrow(() -> new RuntimeException("User not found"));

        boolean isAdmin = user.getRole() == Role.ROLE_ADMIN;

        DashboardAnalytics analytics = new DashboardAnalytics();

        List<Issue> scopedIssues;
        if (isAdmin) {
            analytics.setTotalIssues(issueRepository.count());
            analytics.setTotalProjects(projectRepository.count());
            analytics.setTotalUsers(userRepository.count());
            scopedIssues = issueRepository.findAll();
        } else {
            // Scope to issues/projects accessible by user
            scopedIssues = issueRepository.findIssuesAccessibleByUser(user.getId());
            List<org.example.entity.Project> userProjects = projectRepository.findByGroupMembersContaining(user);
            analytics.setTotalIssues((long) scopedIssues.size());
            analytics.setTotalProjects((long) userProjects.size());
            analytics.setTotalUsers(null); // not exposed to non-admins
        }

        // Count issues by status
        Map<String, Long> statusMap = new HashMap<>();
        statusMap.put("TO_DO", scopedIssues.stream().filter(i -> i.getStatus() == Issue.Status.TO_DO).count());
        statusMap.put("IN_PROGRESS", scopedIssues.stream().filter(i -> i.getStatus() == Issue.Status.IN_PROGRESS).count());
        statusMap.put("DONE", scopedIssues.stream().filter(i -> i.getStatus() == Issue.Status.DONE).count());
        analytics.setIssuesByStatus(statusMap);

        // Count issues by priority
        Map<String, Long> priorityMap = new HashMap<>();
        priorityMap.put("LOW", scopedIssues.stream().filter(i -> i.getPriority() == Issue.Priority.LOW).count());
        priorityMap.put("MEDIUM", scopedIssues.stream().filter(i -> i.getPriority() == Issue.Priority.MEDIUM).count());
        priorityMap.put("HIGH", scopedIssues.stream().filter(i -> i.getPriority() == Issue.Priority.HIGH).count());
        analytics.setIssuesByPriority(priorityMap);

        // Count issues by type
        Map<String, Long> typeMap = new HashMap<>();
        typeMap.put("BUG", scopedIssues.stream().filter(i -> i.getType() == Issue.IssueType.BUG).count());
        typeMap.put("FEATURE", scopedIssues.stream().filter(i -> i.getType() == Issue.IssueType.FEATURE).count());
        typeMap.put("TASK", scopedIssues.stream().filter(i -> i.getType() == Issue.IssueType.TASK).count());
        analytics.setIssuesByType(typeMap);

        return analytics;
    }
}

