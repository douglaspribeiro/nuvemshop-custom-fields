package br.com.nuvemcustomfields.service;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.interactive.action.PDActionJavaScript;
import org.junit.jupiter.api.Test;
import java.io.ByteArrayOutputStream;
import java.util.Set;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class BuyerFileValidatorTest {
    private final BuyerFileValidator validator=new BuyerFileValidator();
    private byte[] pdf(boolean script) throws Exception {
        try(var document=new PDDocument();var output=new ByteArrayOutputStream()) {
            document.addPage(new PDPage());if(script)document.getDocumentCatalog().setOpenAction(new PDActionJavaScript("app.alert('test')"));
            document.save(output);return output.toByteArray();
        }
    }
    @Test void acceptsActualPdfAndRejectsScriptAndDisallowedFormat() throws Exception {
        assertEquals("application/pdf",validator.validate(pdf(false),"arte.pdf",Set.of("PDF")).type());
        assertThrows(BuyerUploadLedger.Rejected.class,()->validator.validate(pdf(true),"arte.pdf",Set.of("PDF")));
        assertThrows(BuyerUploadLedger.Rejected.class,()->validator.validate(pdf(false),"arte.pdf",Set.of("PNG")));
    }
    @Test void rejectsDisguisedAndTruncatedPdf() throws Exception {
        assertThrows(BuyerUploadLedger.Rejected.class,()->validator.validate("<script>bad()</script>".getBytes(),"arte.pdf",Set.of("PDF")));
        byte[] complete=pdf(false);
        assertThrows(BuyerUploadLedger.Rejected.class,()->validator.validate(java.util.Arrays.copyOf(complete,complete.length/2),"arte.pdf",Set.of("PDF")));
    }
    @Test void acceptsNewSignaturesAndSafeSvg() {
        var heic=java.util.HexFormat.of().parseHex("000000186674797068656963000000006d696631686569630000000c6d65746100000000000000096d64617400");
        var heicLargeBox=java.util.HexFormat.of().parseHex("000000186674797068656963000000006d696631686569630000000c6d65746100000000000000016d646174000000000000001100");
        var webp=java.util.Base64.getDecoder().decode("UklGRhwAAABXRUJQVlA4TA8AAAAvAAAAAAcQ/Y/+ByKi/wEA");
        assertEquals("HEIC",validator.validate(heic,"foto.heic",Set.of("HEIC")).format());
        assertEquals("HEIC",validator.validate(heic,"foto.heif",Set.of("HEIC")).format());
        assertEquals("HEIC",validator.validate(heicLargeBox,"foto.heif",Set.of("HEIC")).format());
        assertEquals("WEBP",validator.validate(webp,"foto.webp",Set.of("WEBP")).format());
        String svg="<svg xmlns='http://www.w3.org/2000/svg'><path d='M0 0 L1 1'/></svg>";
        assertEquals("image/svg+xml",validator.validate(svg.getBytes(java.nio.charset.StandardCharsets.UTF_8),"foto.svg",Set.of("SVG")).type());
        assertThrows(BuyerUploadLedger.Rejected.class,()->validator.validate(webp,"foto.png",Set.of("WEBP","PNG")));
        assertThrows(BuyerUploadLedger.Rejected.class,()->validator.validate("nada".getBytes(),"foto.heic",Set.of("HEIC")));
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={
      "<script>alert(1)</script>", "<path onload='x()'/>", "<foreignObject/>",
      "<handler/>", "<listener/>", "<use xml:base='remote.svg' href='#a'/>", "<g><?xml-stylesheet type='text/css' href='x.css'?></g>",
      "<defs><g id='a'><use href='#b'/></g></defs><use href='#a'/>",
      "<a href='https://example.com/'/>", "<a xmlns:xlink='http://www.w3.org/1999/xlink' xlink:href='javascript:alert(1)'/>",
      "<image href='data:image/png;base64,AA=='/>", "<style>path {fill:url(https://example.com)}</style>"
    })
    void rejectsActiveSvg(String fragment) {
        String svg="<svg xmlns='http://www.w3.org/2000/svg'>"+fragment+"</svg>";
        assertThrows(BuyerUploadLedger.Rejected.class,()->validator.validate(svg.getBytes(java.nio.charset.StandardCharsets.UTF_8),"x.svg",Set.of("SVG")));
    }
    @Test void rejectsExcessiveUseExpansionInSvg() {
        StringBuilder uses=new StringBuilder("<svg xmlns='http://www.w3.org/2000/svg'><defs><rect id='r' width='1' height='1'/></defs>");
        for(int i=0;i<33;i++) uses.append("<use href='#r'/>");
        uses.append("</svg>");
        assertThrows(BuyerUploadLedger.Rejected.class,()->validator.validate(uses.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8),"x.svg",Set.of("SVG")));
    }
    @Test void rejectsDtdAndMalformedSvg() {
        for(String svg:List.of("<!DOCTYPE svg [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><svg xmlns='http://www.w3.org/2000/svg'>&x;</svg>","<svg xmlns='http://www.w3.org/2000/svg'><path></svg>"))
            assertThrows(BuyerUploadLedger.Rejected.class,()->validator.validate(svg.getBytes(java.nio.charset.StandardCharsets.UTF_8),"x.svg",Set.of("SVG")));
    }

}
