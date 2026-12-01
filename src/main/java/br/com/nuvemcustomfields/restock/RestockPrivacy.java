package br.com.nuvemcustomfields.restock;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class RestockPrivacy {
    private final JdbcTemplate db;
    public RestockPrivacy(JdbcTemplate db) { this.db=db; }

    @Transactional
    public void customer(JsonNode payload,boolean redact) {
        long store=storeId(payload);
        String email=payload.path("customer").path("email").asText("").strip().toLowerCase(Locale.ROOT);
        if(email.isBlank() || email.length()>254) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        if(redact) {
            db.update("delete from restock_requests where store_id=? and email=?",store,email);
            db.update("delete from restock_data_requests where store_id=? and email=?",store,email);
            db.update("delete from store_email_history where store_id=? and category='RESTOCK' and recipient=?",store,email);
        } else {
            long id=payload.path("data_request").path("id").asLong();
            if(id<=0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            db.update("""
                    insert into restock_data_requests(store_id,request_id,email)
                    select store_id,?,? from stores where store_id=?
                    on duplicate key update request_id=values(request_id)
                    """,id,email,store);
        }
    }

    @Transactional
    public void eraseStore(long store) {
        db.update("delete from restock_requests where store_id=?",store);
        db.update("delete from restock_data_requests where store_id=?",store);
        db.update("delete from restock_installations where store_id=?",store);
        db.update("delete from store_email_history where store_id=? and category='RESTOCK'",store);
    }

    static long storeId(JsonNode payload) {
        long store=payload.path("store_id").asLong();
        if(store<=0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return store;
    }
}
