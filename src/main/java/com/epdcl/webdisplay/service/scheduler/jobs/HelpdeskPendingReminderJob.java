package com.epdcl.webdisplay.service.scheduler.jobs;

import com.epdcl.webdisplay.entity.SupportTicket;
import com.epdcl.webdisplay.repo.SupportTicketRepository;
import com.epdcl.webdisplay.service.scheduler.JobContext;
import com.epdcl.webdisplay.service.scheduler.JobType;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Lists Helpdesk tickets still open or in progress after N hours (read-only). */
@Component
public class HelpdeskPendingReminderJob implements JobType {

    private static final Logger log = LoggerFactory.getLogger("SCHEDULED_REMINDER");

    private final SupportTicketRepository tickets;

    public HelpdeskPendingReminderJob(SupportTicketRepository tickets) {
        this.tickets = tickets;
    }

    @Override public String key() { return "HELPDESK_PENDING_REMINDER"; }
    @Override public String label() { return "Helpdesk pending-ticket reminder (LOG ONLY)"; }
    @Override public String description() {
        return "LOG ONLY: finds Helpdesk tickets still open or in progress after N hours and writes a reminder to the application log and the run history. Read-only; nobody is notified.";
    }

    @Override
    public List<Param> params() {
        return List.of(new Param("olderThanHours", "Pending for at least (hours)", "number", true, 4, "1 to 720"));
    }

    @Override
    public void validate(Map<String, String> params) {
        hours(params);
    }

    @Override
    @Transactional(readOnly = true)
    public String run(Map<String, String> params, JobContext ctx) {
        int hours = hours(params);
        LocalDateTime before = LocalDateTime.now().minusHours(hours);
        List<SupportTicket> pending = new ArrayList<>();
        for (String status : List.of("OPEN", "IN_PROGRESS")) {
            for (SupportTicket t : tickets.findByStatus(status)) {
                if (t.getCreatedAt() != null && t.getCreatedAt().isBefore(before)) pending.add(t);
            }
        }
        ctx.ensureOwner();
        if (pending.isEmpty()) {
            return "No tickets pending for more than " + hours + " hours.";
        }
        StringBuilder ids = new StringBuilder();
        for (int i = 0; i < pending.size() && i < 20; i++) {
            ids.append(i == 0 ? "#" : ", #").append(pending.get(i).getTicketId());
        }
        String summary = pending.size() + " ticket(s) pending for more than " + hours + " hours: " + ids
                + (pending.size() > 20 ? " and more" : "") + ".";
        log.warn("HELPDESK REMINDER | {}", summary);
        return summary;
    }

    private static int hours(Map<String, String> params) {
        try {
            int h = Integer.parseInt(params.get("olderThanHours").trim());
            if (h >= 1 && h <= 720) return h;
        } catch (RuntimeException ignored) {
            // fall through
        }
        throw new IllegalArgumentException("Hours must be a whole number from 1 to 720.");
    }
}
