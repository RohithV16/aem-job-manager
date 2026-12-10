package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.api.ApiException;
import io.github.rohithv16.aem.jobmanager.audit.AuditEvent;
import io.github.rohithv16.aem.jobmanager.audit.AuditService;
import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.util.JobMapper;
import org.apache.sling.event.jobs.Job;
import org.apache.sling.event.jobs.JobManager;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Executes stop/retry/remove/requeue with per-job conflict handling and audit.
 */
@Component(service = JobControlService.class, immediate = true)
public class JobControlServiceImpl implements JobControlService {

    private static final Logger LOG = LoggerFactory.getLogger(JobControlServiceImpl.class);
    private static final Set<String> SUCCESS = Set.of("STOPPED", "STOP_REQUESTED", "RETRIED", "REMOVED", "REQUEUED");
    private static final Set<String> ACTIONS = Set.of("STOP", "RETRY", "REMOVE", "REQUEUE");

    @Reference
    private JobManager jobManager;

    @Reference
    private JobManagerSettings settings;

    @Reference
    private TopicCatalog catalog;

    @Reference
    private AuditService audit;

    @Override
    public JobDtos.ActionResponse execute(JobDtos.ActionRequest request, JobDtos.Capabilities capabilities,
                                          AuditContext context) {
        if (request == null || request.action() == null) {
            throw ApiException.badRequest("An action is required.");
        }
        String action = request.action().trim().toUpperCase(Locale.ROOT);
        if (!ACTIONS.contains(action)) {
            throw ApiException.badRequest("Unsupported action: " + request.action());
        }
        try {
            requireCapability(action, capabilities);
        } catch (ApiException exception) {
            audit.record(new AuditEvent(action, context.actor(), context.role(), null, null,
                    "FORBIDDEN", exception.getMessage(), context.remoteIp(), context.userAgent(), 0,
                    Map.of(), System.currentTimeMillis()));
            throw exception;
        }
        List<String> jobIds = normalizeIds(request.jobIds());
        String reason = request.reason() == null ? "" : request.reason().trim();
        if (settings.requireReason() && reason.length() < settings.minReasonLength()) {
            throw ApiException.badRequest("A reason of at least " + settings.minReasonLength()
                    + " characters is required for this action.");
        }

        List<JobDtos.ActionOutcome> results = new ArrayList<>();
        for (String jobId : jobIds) {
            results.add(executeOne(action, jobId, reason, context));
        }
        boolean success = results.stream().allMatch(result -> SUCCESS.contains(result.outcome()));
        long failed = results.stream().filter(result -> !SUCCESS.contains(result.outcome())).count();
        String message = success
                ? results.size() + " job" + (results.size() == 1 ? "" : "s") + " updated."
                : failed + " of " + results.size() + " job" + (results.size() == 1 ? "" : "s") + " not updated.";
        return new JobDtos.ActionResponse(List.copyOf(results), success, message);
    }

    private JobDtos.ActionOutcome executeOne(String action, String jobId, String reason, AuditContext context) {
        long started = System.currentTimeMillis();
        Job job = null;
        try {
            job = jobManager.getJobById(jobId);
            if (job == null) {
                return finish(action, jobId, null, "NOT_FOUND", "The job is no longer available.", null,
                        false, reason, context, started);
            }
            if (catalog.isHidden(job.getTopic())) {
                return finish(action, jobId, job, "NOT_FOUND", "The job is not available in this console.", null,
                        false, reason, context, started);
            }
            if (!settings.allowOotbOperations() && !catalog.isCustom(job.getTopic())) {
                return finish(action, jobId, job, "FORBIDDEN",
                        "Operations on out-of-the-box jobs are disabled.", null, false, reason, context, started);
            }
            JobDtos.ActionOutcome blocked = intent(action, job, reason, context, started);
            if (blocked != null) {
                return blocked;
            }
            return switch (action) {
                case "STOP" -> stop(job, reason, context, started);
                case "RETRY" -> retry(job, reason, context, started);
                case "REMOVE" -> remove(job, reason, context, started);
                case "REQUEUE" -> requeue(job, reason, context, started);
                default -> finish(action, jobId, job, "ERROR", "Unsupported action.", null, false, reason,
                        context, started);
            };
        } catch (ApiException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            LOG.warn("Job action {} failed for {}", action, jobId, exception);
            return finish(action, jobId, job, "ERROR", safeMessage(exception), null, false, reason, context, started);
        }
    }

    private JobDtos.ActionOutcome stop(Job job, String reason, AuditContext context, long started) {
        String state = JobMapper.state(job);
        if (!"ACTIVE".equals(state) && !"QUEUED".equals(state)) {
            return finish("STOP", job.getId(), job, "CONFLICT",
                    "Only active or queued jobs can be stopped.", null, false, reason, context, started);
        }
        jobManager.stopJobById(job.getId());
        Job after = jobManager.getJobById(job.getId());
        boolean verified = after == null || after.getJobState() == Job.JobState.STOPPED;
        String outcome = verified ? "STOPPED" : "STOP_REQUESTED";
        String message = verified
                ? "The job is stopped."
                : "The stop request was accepted; the consumer has not acknowledged it yet.";
        return finish("STOP", job.getId(), job, outcome, message, null, verified, reason, context, started);
    }

    private JobDtos.ActionOutcome retry(Job job, String reason, AuditContext context, long started) {
        String state = JobMapper.state(job);
        if (!"FAILED".equals(state) && !"STOPPED".equals(state)) {
            return finish("RETRY", job.getId(), job, "CONFLICT",
                    "Only failed or stopped jobs can be retried.", null, false, reason, context, started);
        }
        Job retried = jobManager.retryJobById(job.getId());
        if (retried == null) {
            return finish("RETRY", job.getId(), job, "ERROR",
                    "The job manager did not accept the retry.", null, false, reason, context, started);
        }
        return finish("RETRY", job.getId(), job, "RETRIED", "The job was queued for another attempt.",
                retried.getId(), true, reason, context, started);
    }

    private JobDtos.ActionOutcome remove(Job job, String reason, AuditContext context, long started) {
        String state = JobMapper.state(job);
        if (!JobMapper.terminal(state)) {
            return finish("REMOVE", job.getId(), job, "CONFLICT",
                    "Active or queued jobs must be stopped before they can be removed.", null, false,
                    reason, context, started);
        }
        boolean removed = jobManager.removeJobById(job.getId());
        return finish("REMOVE", job.getId(), job, removed ? "REMOVED" : "NOT_REMOVED",
                removed ? "The history entry was removed." : "The job manager did not remove the entry.",
                null, removed, reason, context, started);
    }

    private JobDtos.ActionOutcome requeue(Job job, String reason, AuditContext context, long started) {
        String state = JobMapper.state(job);
        if (!JobMapper.terminal(state)) {
            return finish("REQUEUE", job.getId(), job, "CONFLICT",
                    "Only finished jobs can be requeued. Stop an active job first.", null, false,
                    reason, context, started);
        }
        Map<String, Object> properties = new LinkedHashMap<>();
        for (String name : job.getPropertyNames()) {
            if (name == null || name.startsWith("event.job.") || name.startsWith("slingevent:")
                    || name.startsWith("jcr:") || name.startsWith("rep:")) {
                continue;
            }
            Object value = job.getProperty(name);
            if (value != null) {
                properties.put(name, value);
            }
        }
        Job created = jobManager.createJob(job.getTopic()).properties(properties).add();
        if (created == null) {
            return finish("REQUEUE", job.getId(), job, "ERROR",
                    "The job manager did not create a new job.", null, false, reason, context, started);
        }
        return finish("REQUEUE", job.getId(), job, "REQUEUED",
                "A new job was created with the same properties.", created.getId(), true, reason, context, started);
    }

    private JobDtos.ActionOutcome intent(String action, Job job, String reason,
                                         AuditContext context, long started) {
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("reason", reason);
        boolean recorded = audit.record(new AuditEvent(action, context.actor(), context.role(), job.getId(),
                job.getTopic(), "INTENT", "Action accepted for execution.", context.remoteIp(),
                context.userAgent(), System.currentTimeMillis() - started, metadata,
                System.currentTimeMillis()));
        if (recorded) {
            return null;
        }
        return new JobDtos.ActionOutcome(job.getId(), action, "ERROR",
                "The audit store is unavailable; the action was not executed.", null, false, false);
    }

    private JobDtos.ActionOutcome finish(String action, String jobId, Job job, String outcome, String message,
                                         String newJobId, boolean verified, String reason,
                                         AuditContext context, long started) {
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("reason", reason);
        if (newJobId != null) {
            metadata.put("newJobId", newJobId);
        }
        if (job != null) {
            metadata.put("previousState", JobMapper.state(job));
        }
        boolean recorded = audit.record(new AuditEvent(action, context.actor(), context.role(), jobId,
                job == null ? null : job.getTopic(), outcome, message, context.remoteIp(), context.userAgent(),
                System.currentTimeMillis() - started, metadata, System.currentTimeMillis()));
        return new JobDtos.ActionOutcome(jobId, action, outcome, message, newJobId, verified, recorded);
    }

    private void requireCapability(String action, JobDtos.Capabilities capabilities) {
        boolean allowed = switch (action) {
            case "STOP" -> capabilities.canStop();
            case "RETRY" -> capabilities.canRetry();
            case "REMOVE" -> capabilities.canRemove();
            case "REQUEUE" -> capabilities.canRequeue();
            default -> false;
        };
        if (!allowed) {
            throw ApiException.forbidden("Your role does not allow " + action.toLowerCase(Locale.ROOT)
                    + " on jobs.");
        }
    }

    private List<String> normalizeIds(List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            throw ApiException.badRequest("At least one job id is required.");
        }
        Set<String> unique = new HashSet<>();
        for (String id : ids) {
            if (id != null && !id.isBlank()) {
                unique.add(id.trim());
            }
        }
        if (unique.isEmpty()) {
            throw ApiException.badRequest("At least one job id is required.");
        }
        if (unique.size() > settings.maxBulkActions()) {
            throw ApiException.badRequest("A single request may operate on at most "
                    + settings.maxBulkActions() + " jobs.");
        }
        return new ArrayList<>(unique);
    }

    private String safeMessage(RuntimeException exception) {
        String message = exception.getMessage();
        if (message == null || message.isBlank()) {
            return exception.getClass().getSimpleName();
        }
        return message.length() > 300 ? message.substring(0, 300) : message;
    }
}
