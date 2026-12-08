package com.epdcl.webdisplay.testsupport;

import com.epdcl.webdisplay.service.scheduler.JobContext;
import com.epdcl.webdisplay.service.scheduler.JobType;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * TEST ONLY (lives in src/test, never in the application): a slow job for the
 * real multi-server crash tests. Each second it does one "protected operation"
 * (a log line), checking ownership first. Registered only with
 * app.scheduler.test-jobs=true.
 */
@Component
@ConditionalOnProperty(name = "app.scheduler.test-jobs", havingValue = "true")
public class SlowTestJob implements JobType {

    private static final Logger log = LoggerFactory.getLogger("SLOW_TEST_JOB");

    @Override public String key() { return "TEST_SLOW_JOB"; }
    @Override public String label() { return "TEST: slow job"; }
    @Override public String description() { return "Test only."; }

    @Override
    public List<Param> params() {
        return List.of(new Param("seconds", "Seconds", "number", true, 3, "1-600"));
    }

    @Override
    public String run(Map<String, String> params, JobContext ctx) throws Exception {
        int seconds = Integer.parseInt(params.get("seconds"));
        for (int step = 1; step <= seconds; step++) {
            ctx.ensureOwner();
            log.info("PROTECTED OPERATION run={} step={}", ctx.runId(), step);
            Thread.sleep(1000);
        }
        return "Completed " + seconds + " steps.";
    }
}
