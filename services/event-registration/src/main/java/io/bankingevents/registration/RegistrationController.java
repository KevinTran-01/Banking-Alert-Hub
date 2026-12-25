package io.bankingevents.registration;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import io.bankingevents.contracts.Signals;
import io.bankingevents.registration.ReceiptStore.Receipt;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.URI;
import java.security.Principal;
import java.util.regex.Pattern;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/events")
class RegistrationController {
    private static final int BODY_LIMIT = 32768;
    private static final Pattern EVENT_ID = Pattern.compile("[A-Za-z0-9_-]{1,128}");
    private final ObjectReader reader;
    private final RegistrationService service;
    private final ReceiptStore receipts;

    RegistrationController(ObjectMapper mapper, RegistrationService service, ReceiptStore receipts) {
        reader = mapper.readerFor(JsonNode.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
        this.service = service;
        this.receipts = receipts;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Receipt> register(HttpServletRequest request, Principal principal) throws IOException {
        String bank = authenticatedBank(principal);
        byte[] bytes = request.getInputStream().readNBytes(BODY_LIMIT + 1);
        if (bytes.length > BODY_LIMIT) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        JsonNode body;
        try {
            body = reader.readValue(bytes);
        } catch (JsonProcessingException invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        if (body == null || !body.isObject() || !body.path("eventId").isTextual()
                || !EVENT_ID.matcher(body.path("eventId").textValue()).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        if (!bank.equals(body.path("bank").textValue())) throw new ResponseStatusException(HttpStatus.FORBIDDEN);

        String id = body.path("eventId").textValue();
        var reservation = service.submit(bank, id, body);
        if (reservation == null) return unavailable();
        URI location = URI.create("/api/v1/events/" + id);
        return switch (reservation.outcome()) {
            case ACCEPTED -> ResponseEntity.accepted().location(location).body(reservation.receipt());
            case DUPLICATE -> ResponseEntity.ok().location(location).body(reservation.receipt());
            case RATE_LIMITED -> ResponseEntity.status(429).header("Retry-After", "1").build();
        };
    }

    @GetMapping("/{eventId}")
    Receipt receipt(@PathVariable String eventId, Principal principal) {
        String bank = authenticatedBank(principal);
        if (!EVENT_ID.matcher(eventId).matches()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var receipt = receipts.find(bank, eventId);
        if (receipt == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return receipt;
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<Receipt> unavailable() {
        // Redis unavailable means no admission. Do not bypass the bank limit.
        return ResponseEntity.status(503).header("Retry-After", "1").build();
    }

    private static String authenticatedBank(Principal principal) {
        if (principal != null && principal.getName().startsWith("agent-")) {
            String bank = principal.getName().substring("agent-".length());
            if (Signals.banks().contains(bank)) return bank;
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }
}
