package br.com.nuvemcustomfields.restock;

import br.com.nuvemcustomfields.service.NexoSessionTokenService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

@Controller
class RestockEmbedded {
    private final RestockAccess access;
    private final NexoSessionTokenService nexo;

    RestockEmbedded(RestockAccess access, NexoSessionTokenService nexo) {
        this.access=access;
        this.nexo=nexo;
    }

    @GetMapping("/avise-me/admin")
    String entry(Model model) {
        model.addAttribute("clientId",access.clientId());
        return "restock/embedded";
    }

    record SessionToken(String token) {}
    @PostMapping("/avise-me/sessao")
    @ResponseBody Map<String,String> session(@RequestBody SessionToken token,HttpServletRequest request) {
        long storeId=access.verifySession(token.token(),nexo);
        var old=request.getSession(false);
        if(old!=null) old.invalidate();
        request.getSession().setAttribute(RestockAccess.SESSION,storeId);
        return Map.of("redirect","/avise-me/painel");
    }
}
