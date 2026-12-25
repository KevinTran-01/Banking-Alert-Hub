package io.bankingevents.situations;

import java.security.Principal;
import java.time.Instant;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class SituationController {
    private final SituationQueries queries;
    private final SituationService service;

    public SituationController(SituationQueries queries, SituationService service) {
        this.queries = queries;
        this.service = service;
    }

    @GetMapping("/snapshot")
    public SituationQueries.Snapshot snapshot() {
        return queries.snapshot();
    }

    @GetMapping("/situations")
    public List<SituationQueries.Detail> list() {
        return queries.list();
    }

    @GetMapping("/situations/{id}")
    public SituationQueries.Detail detail(@PathVariable String id) {
        return queries.detail(SituationQueries.parseId(id));
    }

    @GetMapping("/situations/{id}/audit")
    public List<SituationQueries.Audit> audit(@PathVariable String id) {
        return queries.audit(SituationQueries.parseId(id));
    }

    @GetMapping("/situations/statistics")
    public SituationQueries.Statistics statistics(@RequestParam(required = false) Instant from,
                                                 @RequestParam(required = false) Instant to) {
        return queries.statistics(from, to);
    }

    @PostMapping("/situations/{id}/{action:acknowledge|resolve}")
    public SituationQueries.Detail transition(@PathVariable String id, @PathVariable String action,
                                              Principal principal) {
        return service.transition(SituationQueries.parseId(id), action, principal.getName());
    }
}
