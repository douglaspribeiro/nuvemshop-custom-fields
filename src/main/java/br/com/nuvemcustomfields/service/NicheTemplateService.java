package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.dto.FieldTemplate;
import br.com.nuvemcustomfields.dto.NicheTemplate;
import br.com.nuvemcustomfields.entity.FieldType;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class NicheTemplateService {

    private final br.com.nuvemcustomfields.i18n.Messages messages;

    public NicheTemplateService(br.com.nuvemcustomfields.i18n.Messages messages) {
        this.messages = messages;
    }

    public List<NicheTemplate> listTemplates() {
        return List.of(
            new NicheTemplate(
                    "camiseta",
                    messages.get("catalog.shirt"),
                    messages.get("catalog.shirt.description"),
                    List.of(
                            new FieldTemplate(messages.get("catalog.shirt.name"), FieldType.TEXT, true, 20, messages.get("catalog.example.name"), null, null),
                            new FieldTemplate(messages.get("catalog.shirt.number"), FieldType.NUMBER, true, 2, messages.get("catalog.example.number"), "^[0-9]{1,2}$", null)
                    )
            ),
            new NicheTemplate(
                    "caneca",
                    messages.get("catalog.mug"),
                    messages.get("catalog.mug.description"),
                    List.of(
                            new FieldTemplate(messages.get("catalog.mug.name"), FieldType.TEXT, true, 30, messages.get("catalog.example.engraving"), null, null),
                            new FieldTemplate(messages.get("catalog.mug.message"), FieldType.TEXT, false, 60, messages.get("catalog.example.message"), null, null)
                    )
            ),
            new NicheTemplate(
                    "convite",
                    messages.get("catalog.invitation"),
                    messages.get("catalog.invitation.description"),
                    List.of(
                            new FieldTemplate(messages.get("catalog.event.name"), FieldType.TEXT, true, 40, messages.get("catalog.example.event"), null, null),
                            new FieldTemplate(messages.get("catalog.event.date"), FieldType.TEXT, true, 20, messages.get("catalog.example.date"), "^[0-9]{2}/[0-9]{2}/[0-9]{4}$", null),
                            new FieldTemplate(messages.get("catalog.event.message"), FieldType.TEXTAREA, false, 200, messages.get("catalog.example.additional"), null, null)
                    )
            )
        );
    }

    public NicheTemplate requireTemplate(String templateId) {
        return listTemplates().stream()
                .filter(template -> template.id().equals(templateId))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Template de nicho nao encontrado."));
    }
}
