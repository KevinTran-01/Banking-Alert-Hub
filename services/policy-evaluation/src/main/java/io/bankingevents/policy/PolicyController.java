package io.bankingevents.policy;

import java.security.Principal;
import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/policies")
class PolicyController {
    private final PolicyCatalog catalog;

    PolicyController(PolicyCatalog catalog) {
        this.catalog = catalog;
    }

    record Change(long version, Double threshold, Boolean enabled) {}

    @GetMapping
    List<Policy> list() {
        return catalog.list();
    }

    @PatchMapping("/{id}")
    Policy edit(@PathVariable String id, @RequestBody Change change, Principal principal) {
        return catalog.edit(id, change.version(), change.threshold(), change.enabled(), principal.getName());
    }
}
