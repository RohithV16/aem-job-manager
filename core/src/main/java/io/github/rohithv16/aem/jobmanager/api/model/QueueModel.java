package io.github.rohithv16.aem.jobmanager.api.model;

import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonAutoDetect;
import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.ApiSupport;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.QueueBoardScoping;
import io.github.rohithv16.aem.jobmanager.service.QueueHealthService;
import io.github.rohithv16.aem.jobmanager.service.TopicCatalog;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.apache.sling.models.annotations.Exporter;
import org.apache.sling.models.annotations.Model;
import org.apache.sling.models.annotations.injectorspecific.OSGiService;
import org.apache.sling.models.annotations.injectorspecific.ScriptVariable;
import org.apache.sling.models.annotations.injectorspecific.Self;

import javax.annotation.PostConstruct;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@code GET …/api/queue.model.json} — the queue health board.
 *
 * <p>Sorted worst-first (stalled, then the longest drain ETA). Every row states what its SLO
 * measures and whether it had data: {@code NO_DATA} is a distinct state, not a pass.</p>
 */
@Model(adaptables = SlingHttpServletRequest.class, resourceType = ApiResources.QUEUE)
@Exporter(name = "jackson", extensions = "json")
@JsonAutoDetect(
        fieldVisibility = JsonAutoDetect.Visibility.NONE,
        getterVisibility = JsonAutoDetect.Visibility.NONE,
        isGetterVisibility = JsonAutoDetect.Visibility.NONE
)
public class QueueModel {

    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger(QueueModel.class);

    @Self
    private SlingHttpServletRequest request;

    @ScriptVariable
    private SlingHttpServletResponse response;

    @OSGiService
    private ConsoleContext context;

    @OSGiService
    private QueueHealthService queues;

    @OSGiService
    private TopicCatalog catalog;

    private Map<String, Object> data = Map.of();

    @PostConstruct
    private void initialize() {
        ApiSupport.noStore(response);
        try {
            JobDtos.Capabilities capabilities = ApiSupport.requireView(request, context);
            QueueHealthService.Board board = QueueBoardScoping.scope(queues.board(), capabilities,
                    catalog);
            if (board == null) {
                throw new ApiException(503, "QUEUE_UNAVAILABLE",
                        "The queue board is unavailable.");
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("generatedAt", board.generatedAt());
            body.put("sloMs", board.sloMs());
            body.put("sloState", board.sloState());
            body.put("sampleLimitPerTopic", board.sampleLimitPerTopic());
            body.put("truncated", board.truncated());
            body.put("queues", board.queues());
            body.put("notes", board.notes());
            // The board reuses a cached bounded sample for queueBoardStaleAfterSeconds and
            // refreshes it when stale, so report its age and whether it is unfresh.
            body.put("stale", board.stale());
            body.put("ageMs", board.ageMs() < 0 ? null : board.ageMs());
            body.put("staleAfterMs", board.staleAfterMs());
            body.put("sampleDurationMs", board.sampleDurationMs());
            body.put("what", "Wait is created -> processing start for the jobs waiting now: exact "
                    + "for queued jobs, served wait for active ones. An empty queue reports NO_DATA, "
                    + "never PASS. Service time is the queue's average, not a percentile.");
            response.setStatus(200);
            data = body;
        } catch (ApiException exception) {
            fail(exception.status(), exception.code(), exception.getMessage());
        } catch (Exception exception) {
            LOG.error("Queue board could not be read", exception);
            fail(500, "INTERNAL_ERROR", "The queue board could not be read.");
        }
    }

    @JsonAnyGetter
    public Map<String, Object> getData() {
        return data;
    }

    private void fail(int status, String code, String message) {
        response.setStatus(status);
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", message == null ? "The request failed." : message);
        data = Map.of("error", error);
    }
}
