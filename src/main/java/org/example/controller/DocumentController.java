package org.example.controller;

import org.example.group.ChatRequest;
import org.example.group.ChatMessageResponse;
import org.example.group.DocumentResponse;
import org.example.group.MessageResponse;
import org.example.group.StudyMode;
import org.example.entity.Role;
import org.example.repository.DocumentRepository;
import org.example.repository.UserRepository;
import org.example.service.AuthService;
import org.example.service.DocumentService;
import org.example.service.EmbeddingService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

@RestController
@CrossOrigin(origins = {
        "http://localhost:3001",
        "https://1e27-2405-201-5803-9887-f09f-e037-ca69-f5e6.ngrok-free.app"
})
@RequestMapping("/documents")
public class DocumentController {

    private static final org.slf4j.Logger logger = 
        org.slf4j.LoggerFactory.getLogger(DocumentController.class);

    @Autowired
    private DocumentService documentService;

    @Autowired
    private AuthService authService;

    @Autowired
    private UserRepository userRepository;
    
    @Autowired
    private EmbeddingService embeddingService;

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private org.example.service.RAGEvaluationService ragEvaluationService;

    /**
     * ======================================
     * Upload document (Synchronous)
     * ======================================
     */
    @PostMapping("/upload")
    public ResponseEntity<?> uploadDocument(
            @RequestParam("file") MultipartFile file,
            @RequestParam("projectId") Long projectId,
            @RequestHeader("Authorization") String authHeader
    ) {
        try {
            String token = authHeader.substring(7);
            String userEmail = authService.getEmailFromToken(token);

            DocumentResponse response =
                    documentService.uploadDocumentToProject(file, userEmail, projectId);

            return ResponseEntity.ok(
                    Map.of(
                            "documentId", response.getId(),
                            "status", "PROCESSING",
                            "message", "Document uploaded! RAG indexing is running in the background. Poll /documents/{id}/status for updates."
                    )
            );

        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(new org.example.group.ErrorResponse(e.getMessage()));
        }
    }

    /**
     * Re-trigger RAG indexing for a document (e.g., after FAILED status).
     * Publishes to document.reprocess Kafka topic — returns immediately.
     */
    @PostMapping("/{documentId}/reprocess")
    public ResponseEntity<?> reprocessDocument(
            @PathVariable Long documentId,
            @RequestHeader("Authorization") String authHeader
    ) {
        try {
            String token = authHeader.substring(7);
            String userEmail = authService.getEmailFromToken(token);

            org.example.entity.Document doc = documentRepository.findById(documentId)
                    .orElseThrow(() -> new RuntimeException("Document not found"));

            // Authorization: only uploader or admin can reprocess
            boolean isAdmin = userRepository.findByEmail(userEmail)
                    .map(u -> u.getRole() == Role.ROLE_ADMIN)
                    .orElse(false);
            boolean isUploader = doc.getUploadedBy() != null
                    && doc.getUploadedBy().getEmail().equals(userEmail);
            if (!isUploader && !isAdmin) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN)
                        .body(new org.example.group.ErrorResponse("Access denied"));
            }

            documentService.reprocessDocument(documentId, userEmail);

            return ResponseEntity.ok(
                    Map.of(
                            "documentId", documentId,
                            "status", "PROCESSING",
                            "message", "Reprocessing triggered. Poll /documents/" + documentId + "/status for updates."
                    )
            );

        } catch (Exception e) {
            return ResponseEntity.badRequest()
                    .body(new org.example.group.ErrorResponse(e.getMessage()));
        }
    }

    /**
     * Check processing status
     */
    @GetMapping("/{documentId}/status")
    public ResponseEntity<?> getProcessingStatus(
            @PathVariable Long documentId,
            @RequestHeader("Authorization") String authHeader
    ) {
        try {
            String token = authHeader.substring(7);
            String userEmail = authService.getEmailFromToken(token);
            boolean isAdmin = userRepository.findByEmail(userEmail)
                    .map(u -> u.getRole() == Role.ROLE_ADMIN)
                    .orElse(false);

            return documentRepository.findById(documentId)
                    .map(document -> {
                        // Authorization: must be uploader or admin
                        boolean isUploader = document.getUploadedBy() != null
                                && document.getUploadedBy().getEmail().equals(userEmail);
                        if (!isUploader && !isAdmin) {
                            return ResponseEntity.status(org.springframework.http.HttpStatus.FORBIDDEN)
                                    .<Object>body(new org.example.group.ErrorResponse("Access denied"));
                        }
                        return ResponseEntity.<Object>ok(
                                Map.of(
                                        "documentId", documentId,
                                        "status", document.getProcessingStatus(),
                                        "fileName", document.getFileName()
                                )
                        );
                    })
                    .orElseThrow(() -> new RuntimeException("Document not found"));

        } catch (Exception e) {
            return ResponseEntity.badRequest()
                    .body(new org.example.group.ErrorResponse(e.getMessage()));
        }
    }

    @GetMapping("/project/{projectId}")
    public ResponseEntity<?> getProjectDocs(
            @PathVariable Long projectId,
            @RequestHeader("Authorization") String authHeader
    ) {
        try {
            String token = authHeader.substring(7);
            String userEmail = authService.getEmailFromToken(token);

            List<DocumentResponse> docs =
                    documentService.getProjectDocuments(projectId, userEmail);

            return ResponseEntity.ok(docs);

        } catch (Exception e) {
            return ResponseEntity.badRequest()
                    .body(new org.example.group.ErrorResponse(e.getMessage()));
        }
    }

    @GetMapping
    public ResponseEntity<?> getUserDocuments(
            @RequestHeader("Authorization") String authHeader
    ) {
        try {
            String token = authHeader.substring(7);
            String userEmail = authService.getEmailFromToken(token);

            List<DocumentResponse> documents =
                    documentService.getUserDocuments(userEmail);

            return ResponseEntity.ok(documents);

        } catch (Exception e) {
            return ResponseEntity.badRequest()
                    .body(new org.example.group.ErrorResponse(e.getMessage()));
        }
    }

    @GetMapping("/{documentId}")
    public ResponseEntity<?> getDocumentById(
            @PathVariable Long documentId,
            @RequestHeader("Authorization") String authHeader
    ) {
        try {
            String token = authHeader.substring(7);
            String userEmail = authService.getEmailFromToken(token);

            DocumentResponse document =
                    documentService.getDocumentById(documentId, userEmail);

            return ResponseEntity.ok(document);

        } catch (Exception e) {
            return ResponseEntity.badRequest()
                    .body(new org.example.group.ErrorResponse(e.getMessage()));
        }
    }

    @DeleteMapping("/{documentId}")
    public ResponseEntity<?> deleteDocument(
            @PathVariable Long documentId,
            @RequestHeader("Authorization") String authHeader
    ) {
        try {
            String token = authHeader.substring(7);
            String userEmail = authService.getEmailFromToken(token);

            documentService.deleteDocument(documentId, userEmail);

            return ResponseEntity.ok(
                    new MessageResponse("Document deleted successfully")
            );

        } catch (Exception e) {
            return ResponseEntity.badRequest()
                    .body(new org.example.group.ErrorResponse(e.getMessage()));
        }
    }

    @PostMapping("/{documentId}/chat")
    public ResponseEntity<?> chatWithDocument(
            @PathVariable Long documentId,
            @RequestBody ChatRequest request,
            @RequestHeader("Authorization") String authHeader
    ) {
        try {
            String token = authHeader.substring(7);
            String userEmail = authService.getEmailFromToken(token);

            // Check document exists (allow chat even if still processing - fallback to full text)
            documentRepository.findById(documentId)
                    .orElseThrow(() -> new RuntimeException("Document not found"));

            ChatMessageResponse response =
                    documentService.sendMessage(
                            documentId,
                            request.getMessage(),
                            request.isAiMode(),
                            StudyMode.fromRequest(request.getStudyMode(), request.isWebSearch()),
                            userEmail
                    );

            return ResponseEntity.ok(response);

        } catch (Exception e) {
            return ResponseEntity.badRequest()
                    .body(new org.example.group.ErrorResponse(e.getMessage()));
        }
    }

    @GetMapping("/{documentId}/chat/history")
    public ResponseEntity<?> getChatHistory(
            @PathVariable Long documentId,
            @RequestHeader("Authorization") String authHeader
    ) {
        try {
            String token = authHeader.substring(7);
            String userEmail = authService.getEmailFromToken(token);

            List<ChatMessageResponse> history =
                    documentService.getChatHistory(documentId, userEmail);

            return ResponseEntity.ok(history);

        } catch (Exception e) {
            return ResponseEntity.badRequest()
                    .body(new org.example.group.ErrorResponse(e.getMessage()));
        }
    }

    /**
     * 🧪 Test HuggingFace API connection — ADMIN ONLY
     */
    @GetMapping("/test-embedding")
    public ResponseEntity<?> testEmbedding(
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        try {
            // Require authentication and admin role
            if (authHeader == null || !authHeader.startsWith("Bearer ")) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                        .body(new org.example.group.ErrorResponse("Authentication required"));
            }
            String token = authHeader.substring(7);
            String email = authService.getEmailFromToken(token);
            org.example.entity.User user = userRepository.findByEmail(email)
                    .orElseThrow(() -> new RuntimeException("User not found"));
            if (user.getRole() != org.example.entity.Role.ROLE_ADMIN) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN)
                        .body(new org.example.group.ErrorResponse("Admin access required"));
            }

            logger.info("🧪 Testing HuggingFace API...");
            float[] embedding = embeddingService.getEmbedding("test connection");

            return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "message", "HuggingFace API is working!",
                "embeddingDimensions", embedding.length,
                "sampleValues", new float[]{embedding[0], embedding[1], embedding[2]}
            ));
        } catch (Exception e) {
            logger.error("❌ HuggingFace API test failed", e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of(
                    "status", "FAILED",
                    "error", e.getMessage(),
                    "hint", "Check your HuggingFace API key or wait 2-3 minutes for model to load"
                ));
        }
    }

    /**
     * 🧪 Run RAG evaluation suite against the document
     */
    @GetMapping("/{documentId}/eval")
    public ResponseEntity<?> evaluateDocumentRAG(
            @PathVariable Long documentId,
            @RequestHeader("Authorization") String authHeader
    ) {
        try {
            String token = authHeader.substring(7);
            String userEmail = authService.getEmailFromToken(token);

            org.example.service.RAGEvaluationService.EvalReport report =
                    ragEvaluationService.evaluateDocumentRAG(documentId, userEmail);

            return ResponseEntity.ok(report);

        } catch (Exception e) {
            return ResponseEntity.badRequest()
                    .body(new org.example.group.ErrorResponse(e.getMessage()));
        }
    }
}
