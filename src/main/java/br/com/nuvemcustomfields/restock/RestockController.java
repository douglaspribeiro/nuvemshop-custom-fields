package br.com.nuvemcustomfields.restock;

import br.com.nuvemcustomfields.config.AdminSessionInterceptor;
import br.com.nuvemcustomfields.dto.WebhookPayload;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.*;
import jakarta.mail.internet.InternetAddress;
import jakarta.servlet.http.*;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@Controller
class RestockController {
    private final RestockAccess access;
    private final RestockCatalog catalog;
    private final RestockQueue queue;
    private final RestockPush push;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final Cache<String,AtomicInteger> limits=Caffeine.newBuilder().maximumSize(20000)
            .expireAfterWrite(Duration.ofMinutes(5)).build();

    RestockController(RestockAccess access, RestockCatalog catalog, RestockQueue queue, RestockPush push,
            JdbcTemplate db,ObjectMapper json) {
        this.access=access;
        this.catalog=catalog;
        this.queue=queue;
        this.push=push;
        this.db=db;
        this.json=json;
    }
    @GetMapping("/avise-me")
    String landing(Model model) {
        model.addAttribute("configured",access.configured());
        return "restock/landing";
    }
    @GetMapping("/avise-me/instalar")
    String install() { return "redirect:"+access.authorize(); }

    @GetMapping("/restock/oauth/callback")
    String callback(@RequestParam String code,HttpServletRequest request) {
        long store=access.install(code);
        var old=request.getSession(false);
        if(old!=null) old.invalidate();
        request.getSession().setAttribute(RestockAccess.SESSION,store);
        return "redirect:/avise-me/painel";
    }

    @PostMapping("/webhooks/restock")
    @ResponseBody ResponseEntity<Void> webhook(@RequestBody String body,
            @RequestHeader(value="x-linkedstore-hmac-sha256",required=false) String signature) throws Exception {
        if (!access.signed(body,signature)) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        var event=json.readValue(body,WebhookPayload.class);
        if (event.storeId()==null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        if ("app/uninstalled".equals(event.event())) access.uninstall(event.storeId());
        else access.catalogEvent(event);
        return ResponseEntity.noContent().build();
    }

    @CrossOrigin
    @GetMapping("/avise-me/api/lojas/{id}")
    @ResponseBody boolean enabled(@PathVariable long id,@RequestParam(defaultValue="app") String via) {
        if (!queue.emailConfigured()) return false;
        boolean pilot=access.pilot(id).isPresent();
        return switch (via) {
            case "nc" -> pilot;
            case "app" -> !pilot && access.standalone(id).isPresent();
            default -> false;
        };
    }

    record Signup(long store,long product,long variant,String email,boolean consent) {}
    record Confirmation(String activation,String cancellation,String label) {}

    @CrossOrigin
    @PostMapping("/avise-me/api/pedidos")
    @ResponseBody Confirmation signup(@RequestBody Signup input,HttpServletRequest request) {
        if (!queue.emailConfigured()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        limit("ip:"+request.getRemoteAddr(),60);
        if (!input.consent || input.store<=0 || input.product<=0 || input.variant<=0 || input.email==null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        String email=input.email.strip().toLowerCase(Locale.ROOT);
        try {
            var address=new InternetAddress(email,true);
            if (!email.equals(address.getAddress()) || !email.contains("@") || email.length()>254) throw new IllegalArgumentException();
        } catch(Exception ex) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST); }
        limit("email:"+email,12);
        if (email.chars().anyMatch(Character::isISOControl)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var store=access.store(input.store).orElseThrow(RestockController::missing);
        var v=catalog.read(store,input.product,input.variant);
        if(v.status()!=RestockCatalog.Status.SOLD_OUT) throw new ResponseStatusException(HttpStatus.CONFLICT);
        String id=uuid(), bind=uuid(), cancel=uuid();
        try {
            db.update("""
                    insert into restock_requests(id,store_id,product_id,variant_id,label,product_url,email,bind_token,cancel_token)
                    values(?,?,?,?,?,?,?,?,?)
                    """,id,input.store,input.product,input.variant,v.label(),v.url(),email,bind,cancel);
        } catch (DuplicateKeyException ex) {
            return new Confirmation(null,null,v.label());
        }
        return new Confirmation(push.configured()?bind:null,cancel,v.label());
    }

    private void limit(String key,int max) {
        if(limits.get(key,k -> new AtomicInteger()).incrementAndGet()>max)
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
    }
    static ResponseStatusException missing() { return new ResponseStatusException(HttpStatus.NOT_FOUND); }
    private static String uuid() { return UUID.randomUUID().toString(); }

    @GetMapping("/avise-me/ativar")
    String activate(@RequestParam UUID token,Model model) {
        var rows=db.queryForList("select id,label from restock_requests where bind_token=? and active=1 and created_at>?",
                token.toString(),Timestamp.from(Instant.now().minusSeconds(900)));
        if(rows.isEmpty() || !push.configured()) throw missing();
        model.addAttribute("item",rows.getFirst());
        model.addAttribute("key",push.publicKey);
        return "restock/activate";
    }
    record Binding(UUID token,String endpoint) {}
    @PostMapping("/avise-me/ativar")
    @ResponseBody ResponseEntity<Void> bind(@RequestBody Binding binding) {
        try { RestockPush.endpoint(binding.endpoint); } catch(IllegalArgumentException ex) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST); }
        if(!push.configured() || binding.token==null || db.update("""
                update restock_requests set push_endpoint=?,push_state='WAITING',bind_token=null
                where bind_token=? and active=1 and email_state='WAITING' and created_at>?
                """,binding.endpoint,binding.token.toString(),Timestamp.from(Instant.now().minusSeconds(900)))!=1) throw missing();
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/avise-me/browser/{id}/worker.js")
    String worker(@PathVariable UUID id) { return "forward:/avise-me/worker.js"; }

    @GetMapping("/avise-me/browser/{id}/produto")
    @ResponseBody Map<String,Object> notification(@PathVariable UUID id) {
        return db.queryForList("select label,product_url as url from restock_requests where id=? and push_state in ('UNKNOWN','ACCEPTED')",
                id.toString()).stream().findFirst().orElseThrow(RestockController::missing);
    }

    @GetMapping("/avise-me/browser/{id}/abrir")
    String openProduct(@PathVariable UUID id) { return "redirect:"+notification(id).get("url"); }

    @GetMapping("/avise-me/cancelar")
    String cancelForm(@RequestParam UUID token,Model model) {
        model.addAttribute("token",token);
        return "restock/cancel";
    }
    @PostMapping("/avise-me/cancelar")
    String cancel(@RequestParam UUID token,Model model) {
        db.queryForList("select id from restock_requests where cancel_token=?",String.class,token.toString())
                .forEach(id->queue.close(id,"CANCELLED"));
        model.addAttribute("done",true);
        return "restock/cancel";
    }

    @GetMapping("/avise-me/painel")
    String panel(HttpSession session,@RequestParam(required=false) Long variante, @RequestParam(required=false) Long relatorio, Model model) {
        long store;
        if (session.getAttribute(RestockAccess.SESSION) instanceof Long id && access.standalone(id).isPresent()) store=id;
        else if(session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY) instanceof Long id && access.mayOpenFromNc(id)) store=id;
        else return "redirect:/avise-me";
        model.addAttribute("emailConfigured",queue.emailConfigured());
        model.addAttribute("rows",db.queryForList("""
                select variant_id,max(label) label,count(active) demand,count(*) total from restock_requests
                where store_id=? group by variant_id order by demand desc,label
                """,store));
        if(variante!=null) model.addAttribute("history",db.queryForList("""
                select created_at,email_state,push_state from restock_requests where store_id=? and variant_id=?
                order by created_at desc
                """,store,variante));
        model.addAttribute("reports",db.queryForList("select request_id,email from restock_data_requests where store_id=? order by created_at desc",store));
        if (relatorio!=null) model.addAttribute("report",db.queryForList("""
                select r.email,r.label,r.created_at,r.email_state,r.push_state from restock_data_requests d
                join restock_requests r on r.store_id=d.store_id and r.email=d.email
                where d.store_id=? and d.request_id=? order by r.created_at desc
                """,store,relatorio));
        model.addAttribute("shared",session.getAttribute(AdminSessionInterceptor.STORE_SESSION_KEY)!=null);
        return "restock/panel";
    }
}
