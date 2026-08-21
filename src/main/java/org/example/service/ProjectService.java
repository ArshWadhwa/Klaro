package org.example.service;

import org.example.entity.Organization;
import org.example.entity.User;
import org.example.entity.Group;
import org.example.group.CreateProjectRequest;
import org.example.entity.Project;
import org.example.group.ProjectResponse;
import org.example.repository.OrganizationRepository;
import org.example.repository.ProjectRepository;
import org.example.repository.UserRepository;
import org.example.security.TenantContext;
import org.example.repository.GroupRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@Transactional
public class ProjectService {

    @Autowired private UserRepository userRepository;
    @Autowired private ProjectRepository projectRepository;
    @Autowired private GroupRepository groupRepository;
    @Autowired private OrganizationRepository organizationRepository;

    public ProjectResponse createProject(CreateProjectRequest request, String currentUserEmail){
        User user = userRepository.findByEmail(currentUserEmail)
                .orElseThrow(() -> new RuntimeException("User not found"));

        Group group = null;
        if (request.getGroupId() != null) {
            group = groupRepository.findById(request.getGroupId())
                    .orElseThrow(() -> new RuntimeException("Group not found"));
        }

        Project project = new Project();
        project.setName(request.getName());
        project.setDescription(request.getDescription());
        project.setCreatedBy(user);
        project.setGroup(group);

        Project saved = projectRepository.save(project);
        return mapToResponse(saved);
    }

    public List<ProjectResponse> getProjectsByUser(String userEmail) {
        User user = userRepository.findByEmail(userEmail)
                .orElseThrow(() -> new RuntimeException("User not found"));
        
        // Return projects created by user AND projects from groups user belongs to
        List<Project> createdProjects = projectRepository.findByCreatedBy(user);
        List<Project> groupProjects = projectRepository.findByGroupMembersContaining(user);

        Set<Project> allProjects = new LinkedHashSet<>();
        allProjects.addAll(createdProjects);
        allProjects.addAll(groupProjects);

        return allProjects.stream()
                .map(this::mapToResponse)
                .collect(Collectors.toList());
    }

    public List<ProjectResponse> getAllProjects() {
        List<Project> projects = projectRepository.findAll();
        return projects.stream()
                .map(this::mapToResponse)
                .collect(Collectors.toList());
    }

    public List<ProjectResponse> getProjectsByGroup(Long groupId) {
        List<Project> projects = projectRepository.findByGroupId(groupId);
        return projects.stream()
                .map(this::mapToResponse)
                .collect(Collectors.toList());
    }

    public List<ProjectResponse> getProjectsByUserGroups(String userEmail) {
        User user = userRepository.findByEmail(userEmail)
                .orElseThrow(() -> new RuntimeException("User not found"));
        
        List<Project> createdProjects = projectRepository.findByCreatedBy(user);
        List<Project> groupProjects = projectRepository.findByGroupMembersContaining(user);

        Set<Project> allProjects = new LinkedHashSet<>();
        allProjects.addAll(createdProjects);
        allProjects.addAll(groupProjects);

        return allProjects.stream()
                .map(this::mapToResponse)
                .collect(Collectors.toList());
    }

    public ProjectResponse getProjectById(Long projectId, String userEmail) {
        User user = userRepository.findByEmail(userEmail)
                .orElseThrow(() -> new RuntimeException("User not found"));

        Project project = projectRepository.findByIdWithGroupMembers(projectId)
                .orElseGet(() -> projectRepository.findById(projectId)
                        .orElseThrow(() -> new RuntimeException("Project not found: " + projectId)));

        boolean hasAccess = projectRepository.userHasAccessToProject(projectId, user.getId())
                || "ROLE_ADMIN".equals(user.getRole().toString())
                || (project.getCreatedBy() != null && project.getCreatedBy().getId().equals(user.getId()));

        if (!hasAccess) {
            throw new RuntimeException("Access denied to project");
        }

        return mapToResponse(project);
    }

    private ProjectResponse mapToResponse(Project project) {
        ProjectResponse response = new ProjectResponse();
        response.setId(project.getId());
        response.setName(project.getName());
        response.setDescription(project.getDescription());
        response.setCreatedBy(project.getCreatedBy() != null ? project.getCreatedBy().getFullName() : null);
        response.setCreatedAt(project.getCreatedAt());
        response.setGroupName(project.getGroup() != null ? project.getGroup().getName() : null);
        return response;
    }
}
