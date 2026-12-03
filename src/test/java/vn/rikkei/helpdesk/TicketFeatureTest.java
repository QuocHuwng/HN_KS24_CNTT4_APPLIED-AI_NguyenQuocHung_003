package vn.rikkei.helpdesk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import vn.rikkei.helpdesk.ticket.SlaBreachResponse;
import vn.rikkei.helpdesk.ticket.Ticket;
import vn.rikkei.helpdesk.ticket.TicketRepository;
import vn.rikkei.helpdesk.ticket.TicketService;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class TicketFeatureTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private Clock clock;

    @Test
    void assignOpenTicketMovesToInProgressAndLowercasesEmail() throws Exception {
        mvc.perform(post("/api/tickets/1/assign")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assignee\":\"CS5@HELPDESK.VN\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(1))
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.assignee").value("cs5@helpdesk.vn"));
    }

    @Test
    void assignInProgressTicketReassignsAndKeepsStatus() throws Exception {
        mvc.perform(post("/api/tickets/2/assign")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assignee\":\"cs9@helpdesk.vn\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(2))
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.assignee").value("cs9@helpdesk.vn"));
    }

    @Test
    void assignInvalidOrBlankEmailReturns400ValidationFailed() throws Exception {
        mvc.perform(post("/api/tickets/1/assign")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assignee\":\"not-an-email\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.details[0].field").value("assignee"));

        mvc.perform(post("/api/tickets/1/assign")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assignee\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));
    }

    @Test
    void assignMissingTicketReturns404NotFound() throws Exception {
        mvc.perform(post("/api/tickets/9999/assign")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assignee\":\"cs5@helpdesk.vn\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));
    }

    @Test
    void assignResolvedOrClosedTicketReturns409InvalidState() throws Exception {
        mvc.perform(post("/api/tickets/3/assign")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assignee\":\"cs5@helpdesk.vn\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("INVALID_STATE"));

        mvc.perform(patch("/api/tickets/3/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"CLOSED\"}"))
                .andExpect(status().isOk());

        mvc.perform(post("/api/tickets/3/assign")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assignee\":\"cs5@helpdesk.vn\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("INVALID_STATE"));
    }

    @Test
    void slaBreachesFiltersFloorsAndSortsCorrectly() throws Exception {
        LocalDateTime now = LocalDateTime.now(clock);

        // Exactly 4h50m open -> floor to 4h, NOT > 4 (slaHours for URGENT)
        Ticket exactBoundary = saveTicket("Boundary URGENT", "URGENT", "OPEN", now.minusHours(4).minusMinutes(50));
        // 10h20m open -> floor to 10h, overdue = 6h (same overdue as ticket 1, larger id -> after ticket 1)
        Ticket tieLaterId = saveTicket("Tie URGENT", "URGENT", "OPEN", now.minusHours(10).minusMinutes(20));
        // 300h open but CLOSED -> ignored
        saveTicket("Closed old", "URGENT", "CLOSED", now.minusHours(300));

        mvc.perform(get("/api/tickets/sla-breaches"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].id").value(1))
                .andExpect(jsonPath("$[0].hoursOpen").value(30))
                .andExpect(jsonPath("$[0].slaHours").value(24))
                .andExpect(jsonPath("$[0].overdueHours").value(6))
                .andExpect(jsonPath("$[1].id").value(tieLaterId.getId()))
                .andExpect(jsonPath("$[1].hoursOpen").value(10))
                .andExpect(jsonPath("$[1].slaHours").value(4))
                .andExpect(jsonPath("$[1].overdueHours").value(6))
                .andExpect(jsonPath("$[2].id").value(2))
                .andExpect(jsonPath("$[2].hoursOpen").value(6))
                .andExpect(jsonPath("$[2].slaHours").value(4))
                .andExpect(jsonPath("$[2].overdueHours").value(2));

        assertThat(exactBoundary.getId()).isNotNull();
    }

    @Test
    void slaBreachesRespectsInjectedClock() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-03T10:00:00Z"), ZoneId.of("UTC"));
        TicketService serviceWithFixedClock = new TicketService(ticketRepository, fixedClock);

        Ticket t = new Ticket();
        t.setCustomerEmail("clock@test.com");
        t.setSubject("Fixed clock test");
        t.setBody("Body");
        t.setPriority("HIGH");
        t.setStatus("OPEN");
        // Created 25h30m before fixedClock -> hoursOpen = 25, overdue = 1
        t.setCreatedAt(LocalDateTime.ofInstant(Instant.parse("2026-12-02T08:30:00Z"), ZoneId.of("UTC")));
        ticketRepository.save(t);

        List<SlaBreachResponse> breaches = serviceWithFixedClock.getSlaBreaches();
        assertThat(breaches).anySatisfy(b -> {
            if (b.id().equals(t.getId())) {
                assertThat(b.hoursOpen()).isEqualTo(25);
                assertThat(b.slaHours()).isEqualTo(24);
                assertThat(b.overdueHours()).isEqualTo(1);
            }
        });
    }

    @Test
    void statsReturnsAllStatusAndPriorityKeysIncludingZeros() throws Exception {
        mvc.perform(get("/api/tickets/stats"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(4))
                .andExpect(jsonPath("$.byStatus.OPEN").value(2))
                .andExpect(jsonPath("$.byStatus.IN_PROGRESS").value(1))
                .andExpect(jsonPath("$.byStatus.RESOLVED").value(1))
                .andExpect(jsonPath("$.byStatus.CLOSED").value(0))
                .andExpect(jsonPath("$.byPriority.LOW").value(1))
                .andExpect(jsonPath("$.byPriority.MEDIUM").value(1))
                .andExpect(jsonPath("$.byPriority.HIGH").value(1))
                .andExpect(jsonPath("$.byPriority.URGENT").value(1));
    }

    @Test
    void regressionB1SearchOrdersNewestFirst() throws Exception {
        mvc.perform(get("/api/tickets"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(4))
                .andExpect(jsonPath("$.content[1].id").value(2))
                .andExpect(jsonPath("$.content[2].id").value(1))
                .andExpect(jsonPath("$.content[3].id").value(3));
    }

    @Test
    void regressionB2OpenToClosedIsBlocked() throws Exception {
        mvc.perform(patch("/api/tickets/1/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"CLOSED\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("INVALID_TRANSITION"));
    }

    @Test
    void regressionB3ResolvedAtLifecycle() throws Exception {
        // IN_PROGRESS (id=2) -> RESOLVED sets resolvedAt
        mvc.perform(patch("/api/tickets/2/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"RESOLVED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RESOLVED"))
                .andExpect(jsonPath("$.resolvedAt").isNotEmpty());

        // RESOLVED (id=2) -> IN_PROGRESS clears resolvedAt
        mvc.perform(patch("/api/tickets/2/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"IN_PROGRESS\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.resolvedAt").doesNotExist());

        // RESOLVED (id=3) -> CLOSED keeps resolvedAt
        mvc.perform(patch("/api/tickets/3/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"CLOSED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CLOSED"))
                .andExpect(jsonPath("$.resolvedAt").isNotEmpty());
    }

    private Ticket saveTicket(String subject, String priority, String status, LocalDateTime createdAt) {
        Ticket t = new Ticket();
        t.setCustomerEmail("test@example.com");
        t.setSubject(subject);
        t.setBody("Test body");
        t.setPriority(priority);
        t.setStatus(status);
        t.setCreatedAt(createdAt);
        return ticketRepository.save(t);
    }
}
