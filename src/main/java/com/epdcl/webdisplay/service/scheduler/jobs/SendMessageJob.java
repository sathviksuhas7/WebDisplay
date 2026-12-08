package com.epdcl.webdisplay.service.scheduler.jobs;

import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.repo.UserRepository;
import com.epdcl.webdisplay.service.scheduler.JobContext;
import com.epdcl.webdisplay.service.scheduler.JobType;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * Sends a message to a user. WebDisplay has no SMS/e-mail gateway yet, so it is
 * delivered the same way as one-time codes in development: written to the
 * application log. Replace deliver() with the real gateway call later.
 */
@Component
public class SendMessageJob implements JobType {

    private static final Logger log = LoggerFactory.getLogger("SCHEDULED_MESSAGE");

    private final UserRepository users;

    public SendMessageJob(UserRepository users) {
        this.users = users;
    }

    @Override public String key() { return "SEND_MESSAGE"; }
    @Override public String label() { return "Send a message to a user (LOG ONLY)"; }
    @Override public String description() {
        return "LOG ONLY: no SMS or e-mail is sent yet. The message is written to the application log (like one-time codes in development) and the run history.";
    }

    @Override
    public List<Param> params() {
        return List.of(
                new Param("username", "Username", "text", true, 100, "Who gets the message"),
                new Param("message", "Message", "textarea", true, 300, "Up to 300 characters"));
    }

    @Override
    public void validate(Map<String, String> params) {
        if (users.findByUsername(params.get("username")).isEmpty()) {
            throw new IllegalArgumentException("No user named '" + params.get("username") + "'.");
        }
    }

    @Override
    public String run(Map<String, String> params, JobContext ctx) {
        User user = users.findByUsername(params.get("username"))
                .orElseThrow(() -> new IllegalStateException("User '" + params.get("username") + "' no longer exists."));
        ctx.ensureOwner(); // protected action follows
        deliver(user, params.get("message"));
        return "Message sent to " + user.getUsername() + ".";
    }

    private void deliver(User user, String message) {
        log.info("DEVELOPMENT MESSAGE | to={} | message={}", user.getUsername(), message);
    }
}
