package org.hobbit.controller.tools;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.FileNotFoundException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.Date;

import com.sun.net.httpserver.HttpServer;
import org.gitlab.api.GitlabAPI;
import org.gitlab.api.models.GitlabProject;
import org.hobbit.controller.tools.GitlabCleaner.Classification;
import org.hobbit.controller.tools.GitlabCleaner.CleanupReport;
import org.hobbit.controller.tools.GitlabCleaner.ScanStatus;
import org.junit.Test;

public class GitlabCleanerTest {

    private static final long DAY_MILLIS = 24L * 60L * 60L * 1000L;
    private static final long NOW_MILLIS = 1735689600000L;

    @Test
    public void dryRunIsEnabledByDefaultAndNeverInvokesDeletionApi() {
        // This project is intentionally a candidate so the test exercises the deletion boundary, not just retention.
        StubGitlabCleaner cleaner = new StubGitlabCleaner(project(1, "missing-files", "main", false));

        GitlabCleaner.runFromCommandLine(new String[] { "unused", "unused" }, cleaner);

        CleanupReport report = cleaner.getLastReport();
        assertTrue(cleaner.isDryRun());
        assertTrue(report.isDryRun());
        assertEquals(1, report.getDeletionCandidateCount());
        assertEquals(0, report.getRetainedCount());
        assertEquals(0, report.getDeletedCount());
        assertTrue("dry-run must never call deleteProject", cleaner.deleteRequests.isEmpty());
    }

    @Test
    public void executeModeDeletesOnlyProjectsClassifiedAsCandidates() {
        // Execute mode receives one candidate and two independently protected projects.
        StubGitlabCleaner cleaner = new StubGitlabCleaner(
                project(1, "missing-files", "main", false),
                project(2, "image", null, true),
                project(3, "system", "main", false));
        cleaner.projectsWithContainerImages.add(2);
        cleaner.projectsWithSystemDescriptor.add(3);
        GitlabCleaner.runFromCommandLine(new String[] { "unused", "unused", "--execute" }, cleaner);

        CleanupReport report = cleaner.getLastReport();
        assertFalse(report.isDryRun());
        assertEquals(1, report.getDeletionCandidateCount());
        assertEquals(2, report.getRetainedCount());
        assertEquals(Arrays.asList(1), cleaner.deleteRequests);
        assertEquals(1, report.getDeletedCount());
        assertEquals(0, report.getDeletionFailureCount());
        assertEquals(Classification.RETAINED_CONTAINER_IMAGES,
                report.getProjectsToRetain().get(0).getClassification());
        assertEquals(Classification.RETAINED_DESCRIPTOR,
                report.getProjectsToRetain().get(1).getClassification());
    }

    @Test
    public void missingDescriptorsReportedByGitlabAreDeletionCandidates() {
        StubGitlabCleaner cleaner = new StubGitlabCleaner(project(7, "missing-files", "main", false));

        cleaner.run("unused", "unused");

        CleanupReport report = cleaner.getLastReport();
        assertEquals(1, report.getDeletionCandidateCount());
        assertEquals(Integer.valueOf(7), report.getProjectsForDeletion().get(0).getProjectId());
        assertEquals("group/missing-files", report.getProjectsForDeletion().get(0).getProjectName());
        assertEquals(Classification.DELETION_CANDIDATE,
                report.getProjectsForDeletion().get(0).getClassification());
    }

    @Test
    public void fileNotFoundExceptionMeansDescriptorIsAbsent() {
        StubGitlabCleaner cleaner = new StubGitlabCleaner(project(9, "file-not-found", "main", false));
        cleaner.projectsWithFileNotFound.add(9);

        cleaner.run("unused", "unused");

        CleanupReport report = cleaner.getLastReport();
        assertEquals(1, report.getDeletionCandidateCount());
        assertEquals(Integer.valueOf(9), report.getProjectsForDeletion().get(0).getProjectId());
    }

    @Test
    public void realGitlabClientMapsHttp404AccordingToRequestType() throws Exception {
        // java-gitlab-api 4.1.1 passes through direct-request 404s but wraps paginated-request 404s.
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        server.start();

        try {
            GitlabAPI api = GitlabAPI.connect("http://127.0.0.1:" + server.getAddress().getPort(), "test-token");
            GitlabProject project = project(90, "http-404", "main", false);

            try {
                api.getRepositoryFile(project, "system.ttl", "main");
                fail("Expected a direct file request to pass through FileNotFoundException");
            } catch (FileNotFoundException expected) {
                // Expected for a direct HTTP 404 in java-gitlab-api 4.1.1.
            }

            assertPaginated404IsWrapped(() -> api.getBranches(project));
            assertPaginated404IsWrapped(() -> api.getTags(project));
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void benchmarkDescriptorIsRetainedInExecuteMode() {
        StubGitlabCleaner cleaner = new StubGitlabCleaner(project(8, "benchmark", "main", false));
        cleaner.projectsWithBenchmarkDescriptor.add(8);

        GitlabCleaner.runFromCommandLine(new String[] { "unused", "unused", "--execute" }, cleaner);

        CleanupReport report = cleaner.getLastReport();
        assertEquals(0, report.getDeletionCandidateCount());
        assertEquals(1, report.getRetainedCount());
        assertEquals(Classification.RETAINED_DESCRIPTOR,
                report.getProjectsToRetain().get(0).getClassification());
        assertTrue("benchmark projects must never call deleteProject", cleaner.deleteRequests.isEmpty());
    }

    @Test
    public void apiFailureProducesUncertainRetentionEvenInExecuteMode() {
        // Both failure points must stop execute mode before it can call the deletion API.
        StubGitlabCleaner cleaner = new StubGitlabCleaner(
                project(10, "branch-error", "main", false),
                project(11, "file-error", "main", false));
        cleaner.projectsWithBranchFailure.add(10);
        cleaner.projectsWithFileFailure.add(11);
        GitlabCleaner.runFromCommandLine(new String[] { "unused", "unused", "--execute" }, cleaner);

        CleanupReport report = cleaner.getLastReport();
        assertEquals(0, report.getDeletionCandidateCount());
        assertEquals(2, report.getRetainedCount());
        assertEquals(Classification.RETAINED_UNCERTAIN,
                report.getProjectsToRetain().get(0).getClassification());
        assertEquals(Classification.RETAINED_UNCERTAIN,
                report.getProjectsToRetain().get(1).getClassification());
        assertTrue("uncertain projects must never call deleteProject", cleaner.deleteRequests.isEmpty());
    }

    @Test
    public void descriptorAuthorizationFailureIsUncertain() {
        // A 403 must not be confused with a 404 and therefore cannot prove descriptor absence.
        StubGitlabCleaner cleaner = new StubGitlabCleaner(project(33, "forbidden-file", "main", false));
        cleaner.projectsWithFileAuthorizationFailure.add(33);

        GitlabCleaner.runFromCommandLine(new String[] { "unused", "unused", "--execute" }, cleaner);

        CleanupReport report = cleaner.getLastReport();
        assertEquals(Classification.RETAINED_UNCERTAIN,
                report.getProjectsToRetain().get(0).getClassification());
        assertTrue(cleaner.deleteRequests.isEmpty());
    }

    @Test
    public void mismatchedDescriptorFilenameIsUncertainAndNeverDeleted() {
        StubGitlabCleaner cleaner = new StubGitlabCleaner(project(41, "mismatched-file", "main", false));
        cleaner.projectsWithMismatchedFileName.add(41);

        GitlabCleaner.runFromCommandLine(new String[] { "unused", "unused", "--execute" }, cleaner);

        CleanupReport report = cleaner.getLastReport();
        assertEquals(0, report.getDeletionCandidateCount());
        assertEquals(Classification.RETAINED_UNCERTAIN,
                report.getProjectsToRetain().get(0).getClassification());
        assertTrue("a mismatched descriptor response must never call deleteProject", cleaner.deleteRequests.isEmpty());
    }

    @Test
    public void uploadedContainerImagesAreRetainedEvenWhenRegistryFlagIsDisabled() {
        StubGitlabCleaner cleaner = new StubGitlabCleaner(project(20, "container-image", "main", false));
        cleaner.projectsWithContainerImages.add(20);
        GitlabCleaner.runFromCommandLine(new String[] { "unused", "unused", "--execute" }, cleaner);

        CleanupReport report = cleaner.getLastReport();
        assertEquals(1, report.getRetainedCount());
        assertEquals(Classification.RETAINED_CONTAINER_IMAGES,
                report.getProjectsToRetain().get(0).getClassification());
        assertTrue(cleaner.deleteRequests.isEmpty());
    }

    @Test
    public void verifiedEmptyRepositoryIsDeletionCandidate() {
        StubGitlabCleaner cleaner = new StubGitlabCleaner(project(23, "empty", null, false));
        cleaner.projectsWithEmptyRepository.add(23);

        GitlabCleaner.runFromCommandLine(new String[] { "unused", "unused", "--execute" }, cleaner);

        CleanupReport report = cleaner.getLastReport();
        assertEquals(1, report.getDeletionCandidateCount());
        assertEquals(Arrays.asList(23), cleaner.deleteRequests);
    }

    @Test
    public void missingReportedDefaultBranchWithNoRefsIsVerifiedEmpty() {
        // Empty GitLab projects may still report "main" even though that branch does not exist.
        StubGitlabCleaner cleaner = new StubGitlabCleaner(project(34, "stale-default-branch", "main", false));
        cleaner.projectsWithMissingReportedDefaultBranch.add(34);
        cleaner.projectsWithEmptyRepository.add(34);

        GitlabCleaner.runFromCommandLine(new String[] { "unused", "unused", "--execute" }, cleaner);

        CleanupReport report = cleaner.getLastReport();
        assertEquals(1, report.getDeletionCandidateCount());
        assertEquals(Arrays.asList(34), cleaner.deleteRequests);
    }

    @Test
    public void missingReportedDefaultBranchWithBranchesOrTagsIsUncertain() {
        StubGitlabCleaner cleaner = new StubGitlabCleaner(
                project(35, "branch-exists", "main", false),
                project(36, "tag-exists", "main", false));
        cleaner.projectsWithMissingReportedDefaultBranch.add(35);
        cleaner.projectsWithMissingReportedDefaultBranch.add(36);
        cleaner.projectsWithEmptyRepository.add(36);
        cleaner.projectsWithRepositoryTag.add(36);

        GitlabCleaner.runFromCommandLine(new String[] { "unused", "unused", "--execute" }, cleaner);

        CleanupReport report = cleaner.getLastReport();
        assertEquals(0, report.getDeletionCandidateCount());
        assertEquals(2, report.getRetainedCount());
        assertEquals(Classification.RETAINED_UNCERTAIN,
                report.getProjectsToRetain().get(0).getClassification());
        assertEquals(Classification.RETAINED_UNCERTAIN,
                report.getProjectsToRetain().get(1).getClassification());
        assertTrue(cleaner.deleteRequests.isEmpty());
    }

    @Test
    public void missingReportedDefaultBranchVerificationFailureIsUncertain() {
        StubGitlabCleaner cleaner = new StubGitlabCleaner(
                project(37, "reference-failure", "main", false),
                project(38, "null-references", "main", false),
                project(39, "tag-failure", "main", false));
        cleaner.projectsWithMissingReportedDefaultBranch.add(37);
        cleaner.projectsWithMissingReportedDefaultBranch.add(38);
        cleaner.projectsWithMissingReportedDefaultBranch.add(39);
        cleaner.projectsWithReferenceFailure.add(37);
        cleaner.projectsWithNullReferenceInformation.add(38);
        cleaner.projectsWithEmptyRepository.add(39);
        cleaner.projectsWithTagFailure.add(39);

        GitlabCleaner.runFromCommandLine(new String[] { "unused", "unused", "--execute" }, cleaner);

        CleanupReport report = cleaner.getLastReport();
        assertEquals(0, report.getDeletionCandidateCount());
        assertEquals(3, report.getRetainedCount());
        assertEquals(Classification.RETAINED_UNCERTAIN,
                report.getProjectsToRetain().get(0).getClassification());
        assertEquals(Classification.RETAINED_UNCERTAIN,
                report.getProjectsToRetain().get(1).getClassification());
        assertEquals(Classification.RETAINED_UNCERTAIN,
                report.getProjectsToRetain().get(2).getClassification());
        assertTrue(cleaner.deleteRequests.isEmpty());
    }

    @Test
    public void recentProjectIsRetainedAndOldProjectCanBeDeleted() {
        GitlabProject recentProject = project(24, "recent", "main", false);
        recentProject.setCreatedAt(new Date(NOW_MILLIS - (6L * DAY_MILLIS)));
        GitlabProject oldProject = project(25, "old", "main", true);
        StubGitlabCleaner cleaner = new StubGitlabCleaner(recentProject, oldProject);

        GitlabCleaner.runFromCommandLine(new String[] { "unused", "unused", "--execute" }, cleaner);

        CleanupReport report = cleaner.getLastReport();
        assertEquals(1, report.getDeletionCandidateCount());
        assertEquals(1, report.getRetainedCount());
        assertEquals(Classification.RETAINED_RECENT,
                report.getProjectsToRetain().get(0).getClassification());
        assertEquals(Arrays.asList(25), cleaner.deleteRequests);
    }

    @Test
    public void missingOrInvalidCreationTimestampIsUncertain() {
        GitlabProject missingTimestamp = project(26, "missing-created-at", "main", false);
        missingTimestamp.setCreatedAt(null);
        GitlabProject futureTimestamp = project(27, "future-created-at", "main", false);
        futureTimestamp.setCreatedAt(new Date(NOW_MILLIS + DAY_MILLIS));
        StubGitlabCleaner cleaner = new StubGitlabCleaner(missingTimestamp, futureTimestamp);

        GitlabCleaner.runFromCommandLine(new String[] { "unused", "unused", "--execute" }, cleaner);

        CleanupReport report = cleaner.getLastReport();
        assertEquals(0, report.getDeletionCandidateCount());
        assertEquals(2, report.getRetainedCount());
        assertEquals(Classification.RETAINED_UNCERTAIN,
                report.getProjectsToRetain().get(0).getClassification());
        assertEquals(Classification.RETAINED_UNCERTAIN,
                report.getProjectsToRetain().get(1).getClassification());
        assertTrue(cleaner.deleteRequests.isEmpty());
    }

    @Test
    public void registryApiFailureIsUncertain() {
        StubGitlabCleaner cleaner = new StubGitlabCleaner(project(28, "registry-error", "main", false));
        cleaner.projectsWithRegistryFailure.add(28);

        GitlabCleaner.runFromCommandLine(new String[] { "unused", "unused", "--execute" }, cleaner);

        CleanupReport report = cleaner.getLastReport();
        assertEquals(Classification.RETAINED_UNCERTAIN,
                report.getProjectsToRetain().get(0).getClassification());
        assertTrue(cleaner.deleteRequests.isEmpty());
    }

    @Test
    public void registryRepositoryWithoutVisibleTagsIsUncertain() {
        // An existing registry repository is retained when the API cannot conclusively prove image absence.
        StubGitlabCleaner cleaner = new StubGitlabCleaner(project(29, "untagged-registry", "main", true));
        cleaner.projectsWithUntaggedRegistryRepository.add(29);

        GitlabCleaner.runFromCommandLine(new String[] { "unused", "unused", "--execute" }, cleaner);

        CleanupReport report = cleaner.getLastReport();
        assertEquals(Classification.RETAINED_UNCERTAIN,
                report.getProjectsToRetain().get(0).getClassification());
        assertTrue(cleaner.deleteRequests.isEmpty());
    }

    @Test
    public void missingDefaultBranchIsUncertainAndNeverDeleted() {
        StubGitlabCleaner cleaner = new StubGitlabCleaner(
                project(21, "null-branch", null, false),
                project(22, "blank-branch", "  ", false));

        GitlabCleaner.runFromCommandLine(new String[] { "unused", "unused", "--execute" }, cleaner);

        CleanupReport report = cleaner.getLastReport();
        assertEquals(0, report.getDeletionCandidateCount());
        assertEquals(2, report.getRetainedCount());
        assertEquals(Classification.RETAINED_UNCERTAIN,
                report.getProjectsToRetain().get(0).getClassification());
        assertEquals(Classification.RETAINED_UNCERTAIN,
                report.getProjectsToRetain().get(1).getClassification());
        assertEquals(2, cleaner.branchRequests);
        assertTrue("incomplete branch metadata must never call deleteProject", cleaner.deleteRequests.isEmpty());
    }

    @Test
    public void missingDefaultBranchReferenceFailureIsUncertain() {
        StubGitlabCleaner cleaner = new StubGitlabCleaner(project(32, "reference-error", null, false));
        cleaner.projectsWithReferenceFailure.add(32);

        GitlabCleaner.runFromCommandLine(new String[] { "unused", "unused", "--execute" }, cleaner);

        CleanupReport report = cleaner.getLastReport();
        assertEquals(Classification.RETAINED_UNCERTAIN,
                report.getProjectsToRetain().get(0).getClassification());
        assertTrue(cleaner.deleteRequests.isEmpty());
    }

    @Test
    public void failedProjectScanIsDistinctFromSuccessfulEmptyScan() {
        StubGitlabCleaner successfulCleaner = new StubGitlabCleaner();
        successfulCleaner.run("unused", "unused");

        CleanupReport successfulReport = successfulCleaner.getLastReport();
        assertEquals(ScanStatus.SUCCESS, successfulReport.getScanStatus());
        assertTrue(successfulReport.isScanSuccessful());
        assertEquals(0, successfulReport.getTotalCount());
        assertNull(successfulReport.getScanFailureReason());

        StubGitlabCleaner failedCleaner = new StubGitlabCleaner();
        failedCleaner.projectListFailure = true;
        failedCleaner.run("unused", "unused");

        CleanupReport failedReport = failedCleaner.getLastReport();
        assertEquals(ScanStatus.FAILED, failedReport.getScanStatus());
        assertFalse(failedReport.isScanSuccessful());
        assertEquals(0, failedReport.getTotalCount());
        assertTrue(failedReport.getScanFailureReason().contains("simulated project list failure"));
        assertTrue(failedCleaner.deleteRequests.isEmpty());
    }

    @Test
    public void deletionFailuresAreCountedAndDoNotStopOtherDeletions() {
        StubGitlabCleaner cleaner = new StubGitlabCleaner(
                project(30, "delete-error", "main", false),
                project(31, "delete-success", "main", false));
        cleaner.projectsWithDeletionFailure.add(30);
        GitlabCleaner.runFromCommandLine(new String[] { "unused", "unused", "--execute" }, cleaner);

        CleanupReport report = cleaner.getLastReport();
        assertEquals(Arrays.asList(30, 31), cleaner.deleteRequests);
        assertEquals(1, report.getDeletedCount());
        assertEquals(1, report.getDeletionFailureCount());
    }

    @Test
    public void unsupportedCommandLineOptionDoesNotRunCleaner() {
        StubGitlabCleaner cleaner = new StubGitlabCleaner(project(40, "empty", null, false));

        GitlabCleaner.runFromCommandLine(new String[] { "unused", "unused", "--force" }, cleaner);

        assertTrue(cleaner.isDryRun());
        assertEquals(0, cleaner.projectRequests);
        assertTrue(cleaner.deleteRequests.isEmpty());
    }

    private static GitlabProject project(int id, String name, String defaultBranch, Boolean registryEnabled) {
        GitlabProject project = new GitlabProject();
        project.setId(id);
        project.setName(name);
        project.setNameWithNamespace("group/" + name);
        project.setDefaultBranch(defaultBranch);
        project.setContainerRegistryEnabled(registryEnabled);
        project.setCreatedAt(new Date(NOW_MILLIS - (8L * DAY_MILLIS)));
        return project;
    }

    private static void assertPaginated404IsWrapped(Runnable request) {
        try {
            request.run();
            fail("Expected paginated HTTP 404 to be wrapped");
        } catch (UncheckedIOException expected) {
            assertTrue(expected.getCause() instanceof FileNotFoundException);
        }
    }

}
