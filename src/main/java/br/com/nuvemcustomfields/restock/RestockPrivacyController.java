package br.com.nuvemcustomfields.restock;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
class RestockPrivacyController {
    private final RestockAccess access;
    private final RestockPrivacy privacy;
    private final ObjectMapper json;
    RestockPrivacyController(RestockAccess access, RestockPrivacy privacy, ObjectMapper json) {
        this.access=access;
        this.privacy=privacy;
        this.json=json;
    }

    @PostMapping("/webhooks/restock/privacidade/{operation}")
    ResponseEntity<Void> receive(@PathVariable String operation,@RequestBody String body,
            @RequestHeader(value="x-linkedstore-hmac-sha256",required=false) String signature) throws Exception {
        if(!access.signed(body,signature)) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        var payload=json.readTree(body);
        switch(operation) {
            case "loja" -> privacy.eraseStore(RestockPrivacy.storeId(payload));
            case "cliente" -> privacy.customer(payload,true);
            case "dados" -> privacy.customer(payload,false);
            default -> throw RestockController.missing();
        }
        return ResponseEntity.noContent().build();
    }
}
