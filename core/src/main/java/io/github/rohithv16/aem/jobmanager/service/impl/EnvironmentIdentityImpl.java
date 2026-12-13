package io.github.rohithv16.aem.jobmanager.service.impl;

import io.github.rohithv16.aem.jobmanager.config.JobManagerSettings;
import io.github.rohithv16.aem.jobmanager.service.EnvironmentIdentity;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

/**
 * F5.3: the identity of the environment the console describes.
 *
 * <p>The id is what makes two runs distinguishable — in the header, in {@code /meta}, in every
 * audit row and in the CSV header. A literal {@code $[env:...]} placeholder is not a label: it
 * means the deployment variable was never substituted, so it is reported as
 * {@code unresolved} and the shell shows a banner instead of quietly printing the placeholder
 * as if it were an environment name.</p>
 */
@Component(service = EnvironmentIdentity.class, immediate = true)
public class EnvironmentIdentityImpl implements EnvironmentIdentity {

    @Reference
    private JobManagerSettings settings;

    @Override
    public Identity current() {
        return EnvironmentIdentity.of(settings.environmentId(), settings.regionId(),
                settings.environmentLabel());
    }
}
