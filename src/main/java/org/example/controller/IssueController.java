package org.example.controller;

import org.example.entity.Issue;
import org.example.entity.User;
import org.example.group.AIResponse;
import org.example.group.CreateIssueRequest;
import org.example.group.IssueResponse;
import org.example.group.UpdateIssuePriorityRequest;
import org.example.group.UpdateIssueStatusRequest;
import org.example.repository.IssueRepository;
import org.example.repository.ProjectRepository;
import org.example.repository.UserRepository;
import org.example.service.AuthService;
import org.example.service.GroupService;
import org.example.service.IssueService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/issues")
public class IssueController {
    @Autowired private IssueService issueService;
    @Autowired private IssueRepository issueRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private AuthService authService;
    @Autowired private GroupService groupService;
    @Autowired private ProjectRepository projectRepository;

@PostMapping
    public ResponseEntity<?> createIssue(
        @RequestBody CreateIssueRequest request,
        @RequestHeader("Authorization") String authHeader
        ){
    try {
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            String token = authHeader.substring(7);
            String email = authService.getEmailFromToken(token);

            // Authorization: user must be able to create issues in this project
            boolean canCreate = authService.isAdmin(token)
                    || issueService.canUserCreateIssueInProject(email, request.getProjectId());
            if (!canCreate) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN)
                        .body("You don't have permission to create issues in this project");
            }

            IssueResponse response = issueService.createIssue(request, email);
            return ResponseEntity.ok(response);
        }
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("Missing or invalid authorization header");
    } catch (RuntimeException e) {
        return ResponseEntity.badRequest().body(e.getMessage());
    }
}

@GetMapping("/projects/{projectId}/issues")
    public ResponseEntity<?> getIssueByProject(
            @PathVariable Long projectId,
            @RequestHeader("Authorization") String authHeader) {
    try {
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("Missing or invalid authorization header");
        }
        String token = authHeader.substring(7);
        String email = authService.getEmailFromToken(token);

        // Authorization: user must have access to this project
        boolean hasAccess = authService.isAdmin(token)
                || issueService.canUserCreateIssueInProject(email, projectId);
        if (!hasAccess) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body("You don't have access to this project's issues");
        }

        List<Issue> issues = issueRepository.findByProjectId(projectId);
        return ResponseEntity.ok(issues.stream().map(issueService::toResponse).toList());
    } catch (RuntimeException e) {
        return ResponseEntity.badRequest().body(e.getMessage());
    }
}



@GetMapping("/issues")
    public ResponseEntity<?> getIssueByStatus(
            @RequestParam(required = false) String status,
            @RequestHeader("Authorization") String authHeader) {
    try {
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("Missing or invalid authorization header");
        }
        String token = authHeader.substring(7);
        String email = authService.getEmailFromToken(token);
        boolean isAdmin = authService.isAdmin(token);

        List<Issue> issues;
        if (isAdmin) {
            issues = (status != null)
                    ? issueRepository.findByStatus(Issue.Status.valueOf(status.toUpperCase()))
                    : issueRepository.findAll();
        } else {
            // Non-admins only see issues in projects they have access to
            User user = userRepository.findByEmail(email)
                    .orElseThrow(() -> new RuntimeException("User not found"));
            issues = issueRepository.findIssuesAccessibleByUser(user.getId());
            if (status != null) {
                Issue.Status st = Issue.Status.valueOf(status.toUpperCase());
                issues = issues.stream().filter(i -> i.getStatus() == st).toList();
            }
        }
        return ResponseEntity.ok(issues.stream().map(issueService::toResponse).toList());
    } catch (IllegalArgumentException e) {
        return ResponseEntity.badRequest().body("Invalid status value: " + e.getMessage());
    } catch (RuntimeException e) {
        return ResponseEntity.badRequest().body(e.getMessage());
    }
}


    @GetMapping("/issues/assigned-to/me")
    public ResponseEntity<?> issueAssignedToMe(@RequestHeader("Authorization") String authHeader){
        try {
            if (authHeader != null && authHeader.startsWith("Bearer ")) {
                String token = authHeader.substring(7);
                String email = authService.getEmailFromToken(token);
                
                User currentUser = userRepository.findByEmail(email)
                        .orElseThrow(() -> new RuntimeException("User not found"));
                List<Issue> issues = issueRepository.findByAssignedTo(currentUser);
                List<IssueResponse> response = issues.stream().map(issueService::toResponse).toList();
                return ResponseEntity.ok(response);
            }
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("Missing or invalid authorization header");
        } catch (RuntimeException e) {
            return ResponseEntity.badRequest().body(e.getMessage());
        }
    }

    // Get AI recommendation for an issue
    @GetMapping("/{issueId}/ai-recommendation")
    public ResponseEntity<?> getAIRecommendation(
            @PathVariable Long issueId,
            @RequestHeader("Authorization") String authHeader) {
        try {
            if (authHeader == null || !authHeader.startsWith("Bearer ")) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("Missing or invalid authorization header");
            }
            String token = authHeader.substring(7);
            String email = authService.getEmailFromToken(token);

            // Authorization: user must have access to this issue's project
            Issue issue = issueRepository.findById(issueId)
                    .orElseThrow(() -> new RuntimeException("Issue not found"));
            boolean hasAccess = authService.isAdmin(token)
                    || issueService.canUserCreateIssueInProject(email, issue.getProject().getId());
            if (!hasAccess) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN)
                        .body("You don't have access to this issue");
            }

            AIResponse recommendation = issueService.getAIRecommendationForIssue(issueId);
            return ResponseEntity.ok(recommendation);
        } catch (RuntimeException e) {
            return ResponseEntity.badRequest().body(e.getMessage());
        }
    }

    // Update issue status
    @PatchMapping("/{issueId}/status")
    public ResponseEntity<?> updateIssueStatus(
            @PathVariable Long issueId,
            @RequestBody UpdateIssueStatusRequest request,
            @RequestHeader("Authorization") String authHeader) {
        try {
            if (authHeader == null || !authHeader.startsWith("Bearer ")) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("Missing or invalid authorization header");
            }
            String token = authHeader.substring(7);
            String email = authService.getEmailFromToken(token);

            // Authorization: user must be in the project's group
            Issue issue = issueRepository.findById(issueId)
                    .orElseThrow(() -> new RuntimeException("Issue not found"));
            boolean hasAccess = authService.isAdmin(token)
                    || issueService.canUserCreateIssueInProject(email, issue.getProject().getId());
            if (!hasAccess) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN)
                        .body("You don't have permission to update this issue");
            }

            IssueResponse response = issueService.updateIssueStatus(issueId, request.getStatus(), email);
            return ResponseEntity.ok(response);
        } catch (RuntimeException e) {
            return ResponseEntity.badRequest().body(e.getMessage());
        }
    }

    // Update issue priority
    @PatchMapping("/{issueId}/priority")
    public ResponseEntity<?> updateIssuePriority(
            @PathVariable Long issueId,
            @RequestBody UpdateIssuePriorityRequest request,
            @RequestHeader("Authorization") String authHeader) {
        try {
            if (authHeader == null || !authHeader.startsWith("Bearer ")) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("Missing or invalid authorization header");
            }
            String token = authHeader.substring(7);
            String email = authService.getEmailFromToken(token);

            // Authorization: user must be in the project's group
            Issue issue = issueRepository.findById(issueId)
                    .orElseThrow(() -> new RuntimeException("Issue not found"));
            boolean hasAccess = authService.isAdmin(token)
                    || issueService.canUserCreateIssueInProject(email, issue.getProject().getId());
            if (!hasAccess) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN)
                        .body("You don't have permission to update this issue");
            }

            IssueResponse response = issueService.updateIssuePriority(issueId, request.getPriority(), email);
            return ResponseEntity.ok(response);
        } catch (RuntimeException e) {
            return ResponseEntity.badRequest().body(e.getMessage());
        }
    }


    @DeleteMapping("/{issueId}/delete")
    public ResponseEntity<?> deleteIssue(@PathVariable Long issueId,
                                         @RequestHeader("Authorization") String authHeader) {
        try {
            if (authHeader == null || !authHeader.startsWith("Bearer ")) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                        .body("Missing or invalid authorization header");
            }
            String token = authHeader.substring(7);
            String email = authService.getEmailFromToken(token);

            // Authorization: only the creator or admin can delete an issue
            Issue issue = issueRepository.findById(issueId)
                    .orElseThrow(() -> new RuntimeException("Issue not found"));
            boolean isAdmin = authService.isAdmin(token);
            boolean isCreator = issue.getCreatedBy().getEmail().equals(email);
            if (!isAdmin && !isCreator) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN)
                        .body("Only the issue creator or an admin can delete this issue");
            }

            issueService.deleteIssue(issueId, email);
            return ResponseEntity.ok("Issue deleted successfully");
        } catch (RuntimeException e) {
            return ResponseEntity.badRequest().body(e.getMessage());
        }
    }

    // Search and filter issues
    @GetMapping("/search")
    public ResponseEntity<?> searchIssues(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String priority,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) Long projectId,
            @RequestParam(required = false) Long assigneeId,
            @RequestHeader("Authorization") String authHeader) {
        try {
            if (authHeader == null || !authHeader.startsWith("Bearer ")) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("Missing or invalid authorization header");
            }
            String token = authHeader.substring(7);
            String email = authService.getEmailFromToken(token);
            boolean isAdmin = authService.isAdmin(token);

            // Start from issues the user can actually access
            List<Issue> issues;
            if (isAdmin) {
                issues = issueRepository.findAll();
            } else {
                User user = userRepository.findByEmail(email)
                        .orElseThrow(() -> new RuntimeException("User not found"));
                issues = issueRepository.findIssuesAccessibleByUser(user.getId());

                // If a specific projectId was requested, verify user has access to it
                if (projectId != null) {
                    boolean hasProjectAccess = issueService.canUserCreateIssueInProject(email, projectId);
                    if (!hasProjectAccess) {
                        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                                .body("You don't have access to this project");
                    }
                }
            }

            // Filter by status if provided
            if (status != null && !status.isEmpty()) {
                Issue.Status statusEnum = Issue.Status.valueOf(status.toUpperCase());
                issues = issues.stream().filter(i -> i.getStatus() == statusEnum).toList();
            }

            // Filter by priority if provided
            if (priority != null && !priority.isEmpty()) {
                Issue.Priority priorityEnum = Issue.Priority.valueOf(priority.toUpperCase());
                issues = issues.stream().filter(i -> i.getPriority() == priorityEnum).toList();
            }

            // Filter by type if provided
            if (type != null && !type.isEmpty()) {
                Issue.IssueType typeEnum = Issue.IssueType.valueOf(type.toUpperCase());
                issues = issues.stream().filter(i -> i.getType() == typeEnum).toList();
            }

            // Filter by project if provided
            if (projectId != null) {
                issues = issues.stream().filter(i -> i.getProject().getId().equals(projectId)).toList();
            }

            // Filter by assignee if provided
            if (assigneeId != null) {
                issues = issues.stream()
                        .filter(i -> i.getAssignedTo() != null && i.getAssignedTo().getId().equals(assigneeId))
                        .toList();
            }

            List<IssueResponse> response = issues.stream().map(issueService::toResponse).toList();
            return ResponseEntity.ok(response);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body("Invalid filter value: " + e.getMessage());
        } catch (RuntimeException e) {
            return ResponseEntity.badRequest().body(e.getMessage());
        }
    }

}


