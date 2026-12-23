package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.config.AemRepositoryPaths;

import java.util.List;

/**
 * Team-wide saved filter views under {@code /conf/aem-job-manager/views} (Gap #2).
 *
 * <p>The console's triage views used to be per browser, so the on-call rota could not share the one
 * "commerce failures, last 6 hours" view it relies on. They are instance content now: a viewer reads
 * them, an operator writes their own, an administrator may remove anyone's. The record is a slugged
 * JCR node with the filter state as a JSON string, so a shared view is exactly the search string the
 * address bar would carry (see {@code docs/architecture/frontend.md#shared-views-and-job-links}).</p>
 */
public interface SharedViewStore {

    /** Written by the write service user; nothing else under {@code /conf} is writable. */
    String BASE_PATH = AemRepositoryPaths.VIEWS_PATH;

    /** The same limits {@code ui.frontend/src/lib/views.ts} applies, so the two cannot disagree. */
    int MAX_NAME_LENGTH = 40;
    int MAX_FILTERS_LENGTH = 4096;

    /**
     * One saved view. {@code filtersJson} is the serialised filter object, kept as a string so this
     * store never has to know what a filter is.
     */
    record View(String id, String name, String filtersJson, String createdBy, long savedAt) {
    }

    /** Every view, newest first. An absent or unreadable store is an empty list, never an error. */
    List<View> list();

    /**
     * Creates or updates by id.
     *
     * <p>The original {@code createdBy} is preserved on an update: the record belongs to the
     * operator who made it, and the servlet checks that before calling here. Ownership is checked by
     * the caller; this method only validates and writes.</p>
     *
     * @throws IllegalArgumentException for an invalid id, name or filter payload (stable codes:
     *         {@code VIEW_ID_INVALID}, {@code VIEW_NAME_INVALID}, {@code VIEW_NAME_CONFLICT},
     *         {@code VIEW_FILTERS_INVALID}, {@code VIEW_TOO_LARGE}); name uniqueness is enforced
     *         against this instance's view of the store
     * @throws IllegalStateException when the store cannot be written
     */
    View save(String id, String name, String filtersJson, String createdBy);

    /**
     * @return true when a view was removed; ownership is checked by the caller.
     * @throws IllegalStateException when the removal cannot be committed
     */
    boolean delete(String id);

    /** The creator of a view, or null when it does not exist. */
    String owner(String id);
}
