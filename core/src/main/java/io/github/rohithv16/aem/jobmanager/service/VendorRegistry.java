package io.github.rohithv16.aem.jobmanager.service;

import io.github.rohithv16.aem.jobmanager.model.JobDtos;

import java.util.List;

/**
 * Resolves the single vendor configured in {@code JobManagerConfig}.
 *
 * <p>A deployment fronts one vendor, so the vendor is part of the main configuration rather than a
 * factory configuration. It only maps topics to an owner, a contact and an SLA: there is no separate
 * vendor console and no gateway probing. The definition is rebuilt whenever the configuration
 * revision changes.</p>
 */
public interface VendorRegistry {

    List<JobDtos.Vendor> list();

    /**
     * @return the configured vendor, or {@code null} when no vendor id is set or the vendor is
     *         disabled with {@code vendorEnabled}
     */
    VendorDef definition();

    VendorDef forTopic(String topic);

    /**
     * A record's generated equals/hashCode compare an array by identity, so two vendors loaded with
     * the same patterns would compare unequal - and a test that compares definitions would pass or
     * fail for the wrong reason. Patterns are a list: order preserved, value equality.
     */
    public record VendorDef(String id, String name, List<String> topicPatterns, String owner,
                            String contact, int slaMinutes) {
    }
}
