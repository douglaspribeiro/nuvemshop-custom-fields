package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.service.FormerSubscriberService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class BackofficeFormerSubscriberController {
    private final FormerSubscriberService subscribers;

    public BackofficeFormerSubscriberController(FormerSubscriberService subscribers) {
        this.subscribers = subscribers;
    }

    @GetMapping("/backoffice/former-subscribers")
    public String list(Model model) {
        var rows = subscribers.list();
        model.addAttribute("rows", rows);
        model.addAttribute("contacts", rows.stream().filter(row -> row.message() != null).count());
        return "backoffice/former-subscribers";
    }
}
