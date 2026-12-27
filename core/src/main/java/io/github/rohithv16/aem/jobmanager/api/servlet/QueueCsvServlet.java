package io.github.rohithv16.aem.jobmanager.api.servlet;

import io.github.rohithv16.aem.jobmanager.api.ApiResources;
import io.github.rohithv16.aem.jobmanager.api.service.ConsoleContext;
import io.github.rohithv16.aem.jobmanager.api.support.ApiException;
import io.github.rohithv16.aem.jobmanager.api.support.ApiServlet;
import io.github.rohithv16.aem.jobmanager.api.support.ApiSupport;
import io.github.rohithv16.aem.jobmanager.api.support.Csv;
import io.github.rohithv16.aem.jobmanager.model.JobDtos;
import io.github.rohithv16.aem.jobmanager.service.QueueBoardScoping;
import io.github.rohithv16.aem.jobmanager.service.QueueHealthService;
import io.github.rohithv16.aem.jobmanager.service.TopicCatalog;
import org.apache.sling.api.SlingHttpServletRequest;
import org.apache.sling.api.SlingHttpServletResponse;
import org.apache.sling.servlets.annotations.SlingServletResourceTypes;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import javax.servlet.Servlet;
import javax.servlet.ServletException;
import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * {@code GET …/api/queue.csv} — the same board as CSV, for a shift handover or a spreadsheet.
 *
 * <p>Bound to the queue resource type with the {@code csv} extension; the JSON read stays on
 * {@link io.github.rohithv16.aem.jobmanager.api.model.QueueModel}.</p>
 */
@Component(service = Servlet.class,
        property = "sling.servlet.description=AEM Job Manager - queue health CSV")
@SlingServletResourceTypes(
        resourceTypes = ApiResources.QUEUE,
        methods = "GET",
        extensions = "csv")
public class QueueCsvServlet extends ApiServlet {

    private static final String[] HEADER = {
            "queue", "depth", "active", "suspended", "arrivalPerMin", "completionPerMin",
            "waitP50Ms", "waitP95Ms", "oldestWaitMs", "serviceAvgMs", "drainEtaSeconds",
            "drainEtaCapped", "stalled", "sloState", "sloMs", "sloSamples", "sloBreaches",
            "breachShare5m", "breachShare60m", "samples5m", "sampled"
    };

    private static final int MAX_NOTES_HEADER_LENGTH = 512;

    @Reference
    private transient ConsoleContext context;

    @Reference
    private transient QueueHealthService queues;

    @Reference
    private transient TopicCatalog catalog;

    @Override
    protected void doGet(SlingHttpServletRequest request, SlingHttpServletResponse response)
            throws ServletException, IOException {
        long started = System.currentTimeMillis();
        try {
            JobDtos.Capabilities capabilities = requireView(request, context);
            noStore(response);
            QueueHealthService.Board board = QueueBoardScoping.scope(queues.board(), capabilities,
                    catalog);
            response.setStatus(200);
            response.setCharacterEncoding("UTF-8");
            response.setContentType("text/csv; charset=utf-8");
            response.setHeader("Content-Disposition",
                    "attachment; filename=\"aem-job-manager-queues.csv\"");
            response.setHeader("X-Queue-Slo-State", board.sloState());
            response.setHeader("X-Queue-Board-Stale", Boolean.toString(board.stale()));
            response.setHeader("X-Queue-Board-Age-Ms", Long.toString(board.ageMs()));
            response.setHeader("X-Queue-Board-Truncated", Boolean.toString(board.truncated()));
            String notes = notesHeader(board.notes());
            if (notes != null) {
                response.setHeader("X-Queue-Board-Notes", notes);
            }
            java.io.PrintWriter writer = response.getWriter();
            writer.write(String.join(",", HEADER));
            writer.write('\n');
            StringBuilder out = new StringBuilder(256);
            for (QueueHealthService.QueueRow row : board.queues()) {
                out.setLength(0);
                out.append(csv(row.name())).append(',')
                        .append(row.depth()).append(',')
                        .append(row.active()).append(',')
                        .append(row.suspended()).append(',')
                        .append(value(row.arrivalPerMin())).append(',')
                        .append(value(row.completionPerMin())).append(',')
                        .append(value(row.waitP50Ms())).append(',')
                        .append(value(row.waitP95Ms())).append(',')
                        .append(value(row.oldestWaitMs())).append(',')
                        .append(row.serviceAvgMs()).append(',')
                        .append(value(row.drainEtaSeconds())).append(',')
                        .append(row.drainEtaCapped()).append(',')
                        .append(row.stalled()).append(',')
                        .append(row.slo().state()).append(',')
                        .append(row.slo().targetMs()).append(',')
                        .append(row.slo().samples()).append(',')
                        .append(row.slo().breaches()).append(',')
                        .append(value(row.slo().burnRate5m())).append(',')
                        .append(value(row.slo().burnRate60m())).append(',')
                        .append(row.slo().samples5m()).append(',')
                        .append(row.sampled()).append('\n');
                writer.write(out.toString());
            }
            if (settings(context).auditExports()) {
                audit(new ApiSupport.AuditParameters(request, context, capabilities,
                        "EXPORT", null, null, "OK", "Exported queue board CSV.", started,
                        Map.of(
                                "queues", Integer.toString(board.queues().size()),
                                "sloState", String.valueOf(board.sloState()),
                                "stale", Boolean.toString(board.stale()))));
            }
        } catch (ApiException exception) {
            writeError(response, exception);
        } catch (Exception exception) {
            handle(response, exception);
        }
    }

    /**
     * Joins board notes on one header-safe line: everything outside printable ASCII (controls,
     * line breaks, Unicode separators) collapses to spaces and the result is bounded, so a server
     * note can never inject a response header or split a character.
     */
    static String notesHeader(List<String> notes) {
        if (notes == null || notes.isEmpty()) {
            return null;
        }
        StringBuilder joined = new StringBuilder();
        for (String note : notes) {
            if (note == null || note.isBlank()) {
                continue;
            }
            if (joined.length() > 0) {
                joined.append("; ");
            }
            joined.append(note);
        }
        if (joined.length() == 0) {
            return null;
        }
        // HTTP header values are Latin-1 at best: keep printable ASCII and collapse everything
        // else (controls, line breaks, Unicode separators) to one space. That also makes the cut
        // below safe at any index because no multi-byte or surrogate pair remains.
        String cleaned = joined.toString().replaceAll("[^\\x20-\\x7E]+", " ").trim();
        if (cleaned.isEmpty()) {
            return null;
        }
        if (cleaned.length() > MAX_NOTES_HEADER_LENGTH) {
            return cleaned.substring(0, MAX_NOTES_HEADER_LENGTH - 3) + "...";
        }
        return cleaned;
    }

    private static String value(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    static String csv(String value) {
        // A queue name starting with = + - @, a tab or a carriage return (or hiding one
        // behind leading whitespace or a leading newline) is a spreadsheet formula when the
        // handover CSV is opened in Excel. The shared cell writer prefixes a quote; keep this
        // method so the existing tests and call sites stay pointed at one name.
        return Csv.cell(value);
    }
}
