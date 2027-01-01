package com.dlmp.common.stream;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "dlmp.streams")
public class DlmpStreamProperties {

    /** Blocking XREADGROUP timeout. Long blocks keep Upstash command usage low. */
    private long blockMs = 120_000;

    /** Max records returned per XREADGROUP. */
    private int batchSize = 10;

    /** Approximate MAXLEN trim so streams stay inside the 256 MB free-tier cap. */
    private long maxLen = 10_000;

    /** In-process handler attempts before a record is moved to the DLQ stream. */
    private int maxRetries = 5;

    /** Retry pause between handler attempts. */
    private long retryBackoffMs = 2_000;

    /** Pending entries idle at least this long are claimed for retry. */
    private long claimIdleMs = 60_000;

    /** How often each consumer runs XAUTOCLAIM. */
    private long claimIntervalMs = 300_000;

    /** Consumer name within the group. Defaults to hostname / Render instance. */
    private String consumerName = "";

    public long getBlockMs() { return blockMs; }
    public void setBlockMs(long blockMs) { this.blockMs = blockMs; }

    public int getBatchSize() { return batchSize; }
    public void setBatchSize(int batchSize) { this.batchSize = batchSize; }

    public long getMaxLen() { return maxLen; }
    public void setMaxLen(long maxLen) { this.maxLen = maxLen; }

    public int getMaxRetries() { return maxRetries; }
    public void setMaxRetries(int maxRetries) { this.maxRetries = maxRetries; }

    public long getRetryBackoffMs() { return retryBackoffMs; }
    public void setRetryBackoffMs(long retryBackoffMs) { this.retryBackoffMs = retryBackoffMs; }

    public long getClaimIdleMs() { return claimIdleMs; }
    public void setClaimIdleMs(long claimIdleMs) { this.claimIdleMs = claimIdleMs; }

    public long getClaimIntervalMs() { return claimIntervalMs; }
    public void setClaimIntervalMs(long claimIntervalMs) { this.claimIntervalMs = claimIntervalMs; }

    public String getConsumerName() { return consumerName; }
    public void setConsumerName(String consumerName) { this.consumerName = consumerName; }
}
