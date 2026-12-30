package br.com.nuvemcustomfields.restock;

import br.com.nuvemcustomfields.properties.*;
import br.com.nuvemcustomfields.service.StoreEmailHistoryService;
import java.sql.Timestamp;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

@Service
class RestockQueue {
    private final JdbcTemplate db;
    private final RestockAccess access;
    private final RestockCatalog catalog;
    private final RestockPush push;
    private final JavaMailSender mail;
    private final SesProperties ses;
    private final String origin;
    private final int retention;
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(RestockQueue.class);

    RestockQueue(JdbcTemplate db, RestockAccess access, RestockCatalog catalog, RestockPush push,
            JavaMailSender mail, SesProperties ses, NuvemshopProperties properties,
            @Value("${restock.retention-days:90}") int retention) {
        this.db=db;
        this.access=access;
        this.catalog=catalog;
        this.push=push;
        this.mail=mail;
        this.ses=ses;
        this.origin=properties.appBaseUrl().replaceFirst("/+$","");
        this.retention=Math.max(1,retention);
    }

    record Request(String id,long store,long product,long variant,String email,String cancel,String endpoint,int emailAttempts,int pushAttempts) {}

    boolean emailConfigured() { return ses.configured(); }

    void reconcile() {
        // A worker may stop after SMTP acceptance but before finalizing the request.
        // MySQL can assign different collations to source_key and the request UUID.
        // Compare generated keys exactly. H2 ignores the MySQL executable comment.
        db.update("""
                update restock_requests r set email_state='ACCEPTED' where email_state='UNKNOWN'
                and exists (select 1 from store_email_history h where h.store_id=r.store_id and h.state='ACCEPTED'
                and h.source_key /*! COLLATE utf8mb4_bin */ in (
                    concat('restock:',r.id,':',r.email_attempts),
                    concat('restock:',r.id,':',r.email_attempts-1)))
                """);
        var batch = db.query("""
                select * from restock_requests where active=1 and next_check<=current_timestamp
                order by next_check,id limit 50
                """,(r,n)->new Request(r.getString("id"),r.getLong("store_id"),r.getLong("product_id"),
                r.getLong("variant_id"),r.getString("email"),r.getString("cancel_token"),
                r.getString("push_endpoint"),r.getInt("email_attempts"),r.getInt("push_attempts")));
        for (Request r : batch) {
            if (db.update("update restock_requests set next_check=? where id=? and active=1 and next_check<=current_timestamp",
                    Timestamp.from(Instant.now().plusSeconds(300)),r.id)==0) continue;
            try { check(r); }
            catch (Exception e) { LOG.warn("restock.check_failed store={} type={}",r.store,e.getClass().getSimpleName()); }
        }
    }

    void expire() {
        Timestamp cutoff = Timestamp.from(Instant.now().minusSeconds(86400L*retention));
        db.update("delete from restock_data_requests where created_at<?",cutoff);
        db.update("delete from restock_requests where created_at<?",cutoff);
        db.update("delete from store_email_history where category='RESTOCK' and attempted_at<?",cutoff);
    }

    private void check(Request r) {
        var store = access.store(r.store);
        if (store.isEmpty()) return;
        var v = catalog.read(store.get(),r.product,r.variant);
        if (v.status()==RestockCatalog.Status.REMOVED) {
            close(r.id,"REMOVED");
            return;
        }
        if (v.status()!=RestockCatalog.Status.AVAILABLE) return;
        db.update("update restock_requests set product_url=?,label=? where id=? and active=1",v.url(),v.label(),r.id);
        if (ses.configured() && claim(r.id,"email_state")) {
            String result = "UNKNOWN";
            try {
                var msg=mail.createMimeMessage();
                var content=new org.springframework.mail.javamail.MimeMessageHelper(msg,false,"UTF-8");
                content.setFrom(ses.from());
                content.setTo(r.email);
                content.setSubject("Voltou ao estoque · " + v.label().replaceAll("[\\r\\n]"," "));
                content.setText(v.label()+" está disponível novamente.\n\nVer produto: "+v.url()
                        +"\n\nCancelar aviso: "+origin+"/avise-me/cancelar?token="+r.cancel);
                StoreEmailHistoryService.identify(msg,r.store,"RESTOCK","restock:"+r.id+":"+r.emailAttempts);
                mail.send(msg);
                result="ACCEPTED";
            } catch (Exception ex) {
                if (failedBeforeHandoff(ex)) result = r.emailAttempts<3 ? "WAITING" : "FAILED";
                LOG.warn("restock.mail_failed store={} state={} type={}",r.store,result,ex.getClass().getSimpleName());
            }
            db.update("update restock_requests set email_attempts=email_attempts+1 where id=?",r.id);
            finish(r.id,"email_state",result);
        }
        if (push.configured() && r.endpoint!=null && claim(r.id,"push_state")) {
            String result="UNKNOWN";
            try {
                int code=push.send(r.endpoint);
                if (code>=200 && code<300) result="ACCEPTED";
                else if ((code==429 || code>=500) && r.pushAttempts<3) result="WAITING";
                else result="FAILED";
            } catch (Exception ex) { LOG.warn("restock.push_uncertain store={} type={}",r.store,ex.getClass().getSimpleName()); }
            db.update("update restock_requests set push_attempts=push_attempts+1 where id=?",r.id);
            finish(r.id,"push_state",result);
        }
        db.update("""
                update restock_requests set active=null,bind_token=null,push_endpoint=null
                where id=? and email_state<>'WAITING' and push_state<>'WAITING'
                """,r.id);
    }

    private static boolean failedBeforeHandoff(Throwable cause) {
        for (Throwable t=cause;t!=null;t=t.getCause()) {
            if (t instanceof java.net.ConnectException || t instanceof java.net.UnknownHostException
                    || t instanceof org.springframework.mail.MailAuthenticationException
                    || t instanceof org.springframework.mail.MailPreparationException) return true;
        }
        return false;
    }

    // Persist the uncertain outcome before external I/O. A crash cannot replay an accepted delivery.
    private boolean claim(String id,String column) {
        return db.update("update restock_requests set "+column+"='UNKNOWN' where id=? and active=1 and "+column+"='WAITING'",id)>0;
    }
    private void finish(String id,String column,String result) {
        db.update("update restock_requests set "+column+"=? where id=? and "+column+"='UNKNOWN'",result,id);
    }
    void close(String id,String reason) {
        db.update("""
                update restock_requests set active=null,bind_token=null,push_endpoint=null,
                email_state=case when email_state='WAITING' then ? else email_state end,
                push_state=case when push_state='WAITING' then ? else push_state end where id=?
                """,reason,reason,id);
    }
}
