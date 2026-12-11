package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.properties.NuvemshopProperties;
import br.com.nuvemcustomfields.service.AdminStoreService;
import br.com.nuvemcustomfields.service.StoreConnectionService;
import jakarta.servlet.http.HttpSession;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class AdminStoreConnectionController {
    public static final String PATH = "/admin/reconnect";
    public static final String ISSUE_ATTRIBUTE = "connectionIssue";

    private final AdminStoreService stores;
    private final StoreConnectionService connection;
    private final NuvemshopProperties properties;

    public AdminStoreConnectionController(AdminStoreService stores, StoreConnectionService connection,
                                          NuvemshopProperties properties) {
        this.stores = stores;
        this.connection = connection;
        this.properties = properties;
    }

    @GetMapping(PATH)
    public String recheck(HttpSession session, Model model) {
        String issue = (String) model.getAttribute(ISSUE_ATTRIBUTE);
        if (issue == null) issue = connection.verify(stores.requireCurrentStore(session));
        if (issue == null) return "redirect:/admin";
        model.addAttribute(ISSUE_ATTRIBUTE, issue);
        model.addAttribute("nuvemshopClientId", properties.clientId());
        return "admin/reconnect";
    }
}
