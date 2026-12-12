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
    @Test void acceptsEncodedHeicAndWebpImages() throws Exception {
        byte[] heic = fixture("sample.heic");
        assertEquals("HEIC", validator.validate(heic, "foto.heic", Set.of("HEIC")).format());
        assertEquals("HEIC", validator.validate(heic, "foto.heif", Set.of("HEIC")).format());
        for (String sample : List.of("sample.webp", "sample-lossless.webp", "sample-animated.webp")) {
            byte[] webp = fixture(sample);
            assertEquals("WEBP", validator.validate(webp, sample, Set.of("WEBP")).format());
            assertThrows(BuyerUploadLedger.Rejected.class,
                    () -> validator.validate(webp, "foto.png", Set.of("WEBP", "PNG")));
        }
    }

    @Test void rejectsEmptyHeicMetadataAndInvalidPrimaryImageLocation() throws Exception {
        byte[] emptyMetadata = java.util.HexFormat.of().parseHex(
                "000000186674797068656963000000006d696631686569630000000c6d65746100000000000000096d64617400");
        assertThrows(BuyerUploadLedger.Rejected.class,
                () -> validator.validate(emptyMetadata, "foto.heic", Set.of("HEIC")));
        byte[] missingLocation = fixture("sample.heic");
        int location = new String(missingLocation, java.nio.charset.StandardCharsets.ISO_8859_1).indexOf("iloc");
        assertTrue(location > 0);
        missingLocation[location] = 'x';
        assertThrows(BuyerUploadLedger.Rejected.class,
                () -> validator.validate(missingLocation, "foto.heif", Set.of("HEIC")));
    }

    @Test void rejectsWebpWithoutValidImageData() throws Exception {
        var headerOnlyLossless = java.util.HexFormat.of().parseHex("5249464612000000574542505650384c050000002f0000000000");
        assertThrows(BuyerUploadLedger.Rejected.class,
                () -> validator.validate(headerOnlyLossless, "foto.webp", Set.of("WEBP")));
        var animation = fixture("sample-animated.webp");
        int frameImage = new String(animation, java.nio.charset.StandardCharsets.ISO_8859_1).indexOf("VP8 ");
        assertTrue(frameImage > 0);
        animation[frameImage] = 'X';
        assertThrows(BuyerUploadLedger.Rejected.class,
                () -> validator.validate(animation, "foto.webp", Set.of("WEBP")));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"13,2", "15,0", "17,0", "18,127"})
    void rejectsMissingOrInconsistentHeicPrimaryProperties(int relativeOffset, int value) throws Exception {
        byte[] image = fixture("sample.heic");
        int associations = new String(image, java.nio.charset.StandardCharsets.ISO_8859_1).indexOf("ipma");
        assertTrue(associations > 0);
        // Version-0 fixture: item ID ends at +13; property indices start at +15.
        image[associations + relativeOffset] = (byte) value;
        assertThrows(BuyerUploadLedger.Rejected.class,
                () -> validator.validate(image, "foto.heif", Set.of("HEIC")));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"8,1", "11,1", "14,32", "17,32"})
    void rejectsAnimatedWebpFrameOutsideCanvas(int relativeOffset, int value) throws Exception {
        byte[] image = fixture("sample-animated.webp");
        int frame = new String(image, java.nio.charset.StandardCharsets.ISO_8859_1).indexOf("ANMF");
        assertTrue(frame > 0);
        // Offsets are relative to the chunk tag: X, Y, width minus one, height minus one.
        image[frame + relativeOffset] = (byte) value;
        assertThrows(BuyerUploadLedger.Rejected.class,
                () -> validator.validate(image, "foto.webp", Set.of("WEBP")));
    }

    @Test void acceptsSafeSvg() {
        String svg = "<svg xmlns='http://www.w3.org/2000/svg'><path d='M0 0 L1 1'/></svg>";
        assertEquals("image/svg+xml", validator.validate(svg.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                "foto.svg", Set.of("SVG")).type());
    }

    private byte[] fixture(String name) throws java.io.IOException {
        // Small RGB images generated with Pillow and pillow-heif for tests.
        try (var input = getClass().getResourceAsStream("/buyer-upload/" + name + ".base64")) {
            assertNotNull(input, name);
            return java.util.Base64.getMimeDecoder().decode(input.readAllBytes());
        }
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
