package com.stockpulse;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Batch-style entry point.
 *
 * <p>This is NOT a long-running server. The OS scheduler (launchd on the Mac Mini)
 * starts the jar once at a fixed time each dawn; {@link com.stockpulse.batch.BatchRunner}
 * runs the pipeline a single time and then terminates the JVM. There is intentionally
 * no {@code @Scheduled} / {@code @EnableScheduling} here — scheduling is the OS's job.
 *
 * <p>A batch run starts no web server ({@link com.stockpulse.batch.BatchWebTypePostProcessor}):
 * binding 8080 only added a way to fail. The read API ({@code /api/reports}, {@code /api/health})
 * is served when started with {@code --stockpulse.batch.auto-run=false}.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class StockPulseApplication {

    public static void main(String[] args) {
        SpringApplication.run(StockPulseApplication.class, args);
    }
}
