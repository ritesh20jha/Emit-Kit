package dev.emitkit.worker.messaging;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Binds {@code emitkit.worker.*}; the work dir is a String because Boot has no Path converter. The
 * publish retry TTL is how long a failed publish job waits on {@code publish.retry} before it
 * returns to {@code publish.jobs}.
 */
@ConfigurationProperties("emitkit.worker")
public record WorkerProperties(
    List<Duration> retryTtls,
    String workDir,
    Duration workDirRetention,
    Duration workDirSweepInterval,
    @DefaultValue("30s") Duration publishRetryTtl) {}
