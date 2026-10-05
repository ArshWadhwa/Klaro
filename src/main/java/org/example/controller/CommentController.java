package org.example.controller;

import org.example.entity.Comment;
import org.example.entity.Issue;
import org.example.group.CommentResponse;
import org.example.group.CreateCommentRequest;
import org.example.repository.CommentRepository;
import org.example.repository.IssueRepository;
import org.example.repository.UserRepository;
import org.example.service.AuthService;
import org.example.service.CommentService;
import org.example.service.IssueService;
import lombok.RequiredArgsConstructor;
import org.example.entity.User;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.List;

@RestController
@RequiredArgsConstructor
@RequestMapping("/comments")
public class CommentController {

    @Autowired private CommentService commentService;
    @Autowired private IssueService issueService;
    @Autowired private CommentRepository commentRepository;
    @Autowired private IssueRepository issueRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private AuthService authService;


    @PostMapping("/issue/{issueId}")
    public ResponseEntity<?> addComment(
            @PathVariable Long issueId,
            @RequestBody CreateCommentRequest request,
            @RequestHeader("Authorization") String authHeader) {
        try {
            if (authHeader == null || !authHeader.startsWith("Bearer ")) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("Missing or invalid authorization header");
            }
            String token = authHeader.substring(7);
            String email = authService.getEmailFromToken(token);

            Issue issue = issueRepository.findById(issueId)
                    .orElseThrow(() -> new RuntimeException("Issue not found"));

            // Authorization: only project members or admins can comment
            boolean hasAccess = authService.isAdmin(token)
                    || issueService.canUserCreateIssueInProject(email, issue.getProject().getId());
            if (!hasAccess) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN)
                        .body("You don't have permission to comment on this issue");
            }

            User user = userRepository.findByEmail(email)
                    .orElseThrow(() -> new RuntimeException("User not found"));

            Comment comment = new Comment();
            comment.setContent(request.getContent());
            comment.setIssue(issue);
            comment.setAuthor(user);
            comment.setCreatedAt(LocalDateTime.now());

            return ResponseEntity.ok(commentService.toResponse(commentRepository.save(comment)));
        } catch (RuntimeException e) {
            return ResponseEntity.badRequest().body(e.getMessage());
        }
    }

    @GetMapping("/issue/{issueId}")
    public ResponseEntity<?> getResponse(
            @PathVariable Long issueId,
            @RequestHeader("Authorization") String authHeader) {
        try {
            if (authHeader == null || !authHeader.startsWith("Bearer ")) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("Missing or invalid authorization header");
            }
            String token = authHeader.substring(7);
            String email = authService.getEmailFromToken(token);

            Issue issue = issueRepository.findById(issueId)
                    .orElseThrow(() -> new RuntimeException("Issue not found"));

            // Authorization: only project members or admins can see comments
            boolean hasAccess = authService.isAdmin(token)
                    || issueService.canUserCreateIssueInProject(email, issue.getProject().getId());
            if (!hasAccess) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN)
                        .body("You don't have access to this issue's comments");
            }

            List<CommentResponse> comments = commentRepository.findByIssueId(issueId)
                    .stream().map(commentService::toResponse).toList();
            return ResponseEntity.ok(comments);
        } catch (RuntimeException e) {
            return ResponseEntity.badRequest().body(e.getMessage());
        }
    }
}
