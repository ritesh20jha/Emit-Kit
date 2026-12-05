package dev.emitkit.worker.sandbox;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Binds {@code emitkit.publish.sandbox.*}: the network, proxy, image and limits of a publish run.
 * The runner bean exists only when {@code enabled} is true.
 *
 * @param enabled whether the publish runner bean is created
 * @param network the internal Docker network the publish containers join; required when enabled
 * @param proxyUrl the egress proxy the containers use for HTTP and HTTPS
 * @param image the publisher image; the default follows {@code deploy/docker/publisher/VERSION}
 * @param timeout the limit on one run; must be under {@code SandboxSweeper.MAX_RUN}
 * @param maxConcurrent publish runs at once on this worker, at least 1
 * @param maxOutputBytes the output cap, before the truncation marker
 */
@ConfigurationProperties("emitkit.publish.sandbox")
public record PublishSandboxProperties(
    @DefaultValue("false") boolean enabled,
    @DefaultValue("") String network,
    @DefaultValue("http://emitkit-publish-proxy:3128") String proxyUrl,
    @DefaultValue("emitkit/publisher:1") String image,
    @DefaultValue("5m") Duration timeout,
    @DefaultValue("2") int maxConcurrent,
    @DefaultValue("1048576") int maxOutputBytes) {}
