package org.hobbit.controller.tools;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.gitlab.api.GitlabAPI;
import org.gitlab.api.GitlabAPIException;
import org.gitlab.api.models.GitlabBranch;
import org.gitlab.api.models.GitlabProject;
import org.gitlab.api.models.GitlabRepositoryFile;
import org.gitlab.api.models.GitlabRepositoryTree;
import org.gitlab.api.models.GitlabTag;
import org.hobbit.controller.tools.GitlabCleaner.RegistryRepository;
import org.hobbit.controller.tools.GitlabCleaner.RegistryTag;

final class StubGitlabCleaner extends GitlabCleaner {

    private static final long NOW_MILLIS = 1735689600000L;

    private final List<GitlabProject> projects;
    final Set<Integer> projectsWithSystemDescriptor = new HashSet<>();
    final Set<Integer> projectsWithBenchmarkDescriptor = new HashSet<>();
    final Set<Integer> projectsWithBranchFailure = new HashSet<>();
    final Set<Integer> projectsWithMissingReportedDefaultBranch = new HashSet<>();
    final Set<Integer> projectsWithFileFailure = new HashSet<>();
    final Set<Integer> projectsWithFileNotFound = new HashSet<>();
    final Set<Integer> projectsWithFileAuthorizationFailure = new HashSet<>();
    final Set<Integer> projectsWithMismatchedFileName = new HashSet<>();
    final Set<Integer> projectsWithReferenceFailure = new HashSet<>();
    final Set<Integer> projectsWithTagFailure = new HashSet<>();
    final Set<Integer> projectsWithNullReferenceInformation = new HashSet<>();
    final Set<Integer> projectsWithRepositoryTag = new HashSet<>();
    final Set<Integer> projectsWithDeletionFailure = new HashSet<>();
    final Set<Integer> projectsWithContainerImages = new HashSet<>();
    final Set<Integer> projectsWithUntaggedRegistryRepository = new HashSet<>();
    final Set<Integer> projectsWithEmptyRepository = new HashSet<>();
    final Set<Integer> projectsWithRegistryFailure = new HashSet<>();
    final List<Integer> deleteRequests = new ArrayList<>();
    boolean projectListFailure;
    int projectRequests;
    int branchRequests;

    StubGitlabCleaner(GitlabProject... projects) {
        this.projects = Arrays.asList(projects);
    }

    @Override
    protected GitlabAPI connect(String url, String token) {
        return null;
    }

    @Override
    protected List<GitlabProject> getProjects(GitlabAPI api) throws IOException {
        ++projectRequests;
        if (projectListFailure) {
            throw new IOException("simulated project list failure");
        }
        return projects;
    }

    @Override
    protected GitlabBranch getBranch(GitlabProject project, String branchName, GitlabAPI api) throws IOException {
        ++branchRequests;
        if (projectsWithBranchFailure.contains(project.getId())) {
            throw new IOException("simulated branch lookup failure");
        }
        if (projectsWithMissingReportedDefaultBranch.contains(project.getId())) {
            throw new FileNotFoundException("simulated missing reported default branch");
        }
        GitlabBranch branch = new GitlabBranch();
        branch.setName(branchName);
        return branch;
    }

    @Override
    protected GitlabRepositoryFile getRepositoryFile(GitlabProject project, String fileName, String branchName,
            GitlabAPI api) throws IOException {
        if (projectsWithFileFailure.contains(project.getId())) {
            throw new IOException("simulated file lookup failure");
        }
        if (projectsWithFileNotFound.contains(project.getId())) {
            throw new FileNotFoundException("simulated HTTP 404");
        }
        if (projectsWithFileAuthorizationFailure.contains(project.getId())) {
            throw new GitlabAPIException("forbidden", 403, null);
        }
        if (projectsWithMismatchedFileName.contains(project.getId())) {
            GitlabRepositoryFile file = new GitlabRepositoryFile();
            file.setFileName("not-" + fileName);
            return file;
        }
        if (projectsWithSystemDescriptor.contains(project.getId()) && "system.ttl".equals(fileName)) {
            GitlabRepositoryFile file = new GitlabRepositoryFile();
            file.setFileName(fileName);
            return file;
        }
        if (projectsWithBenchmarkDescriptor.contains(project.getId()) && "benchmark.ttl".equals(fileName)) {
            GitlabRepositoryFile file = new GitlabRepositoryFile();
            file.setFileName(fileName);
            return file;
        }
        throw new GitlabAPIException("file not found", 404, null);
    }

    @Override
    protected List<GitlabRepositoryTree> getRepositoryTree(GitlabProject project, String branchName,
            GitlabAPI api) {
        if (projectsWithEmptyRepository.contains(project.getId())) {
            return Collections.emptyList();
        }
        return Arrays.asList(new GitlabRepositoryTree());
    }

    @Override
    protected List<GitlabBranch> getBranches(GitlabProject project, GitlabAPI api) throws IOException {
        ++branchRequests;
        if (projectsWithReferenceFailure.contains(project.getId())) {
            throw new IOException("simulated repository reference lookup failure");
        }
        if (projectsWithNullReferenceInformation.contains(project.getId())) {
            return null;
        }
        if (projectsWithEmptyRepository.contains(project.getId())) {
            return Collections.emptyList();
        }
        GitlabBranch branch = new GitlabBranch();
        branch.setName("main");
        return Arrays.asList(branch);
    }

    @Override
    protected List<GitlabTag> getTags(GitlabProject project, GitlabAPI api) throws IOException {
        if (projectsWithTagFailure.contains(project.getId())) {
            throw new IOException("simulated tag lookup failure");
        }
        if (projectsWithNullReferenceInformation.contains(project.getId())) {
            return null;
        }
        if (projectsWithRepositoryTag.contains(project.getId())) {
            GitlabTag tag = new GitlabTag();
            tag.setName("v1");
            return Arrays.asList(tag);
        }
        return Collections.emptyList();
    }

    @Override
    protected List<RegistryRepository> getRegistryRepositories(GitlabProject project, GitlabAPI api)
            throws IOException {
        if (projectsWithRegistryFailure.contains(project.getId())) {
            throw new IOException("simulated registry lookup failure");
        }
        if (projectsWithContainerImages.contains(project.getId())
                || projectsWithUntaggedRegistryRepository.contains(project.getId())) {
            RegistryRepository repository = new RegistryRepository();
            repository.setId(project.getId());
            return Arrays.asList(repository);
        }
        return Collections.emptyList();
    }

    @Override
    protected List<RegistryTag> getRegistryTags(GitlabProject project, RegistryRepository repository,
            GitlabAPI api) {
        if (projectsWithUntaggedRegistryRepository.contains(project.getId())) {
            return Collections.emptyList();
        }
        RegistryTag tag = new RegistryTag();
        tag.setName("latest");
        return Arrays.asList(tag);
    }

    @Override
    protected long currentTimeMillis() {
        return NOW_MILLIS;
    }

    @Override
    protected void deleteProject(GitlabProject project, GitlabAPI api) throws IOException {
        deleteRequests.add(project.getId());
        if (projectsWithDeletionFailure.contains(project.getId())) {
            throw new IOException("simulated deletion failure");
        }
    }
}
