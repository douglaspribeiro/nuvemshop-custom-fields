package br.com.nuvemcustomfields.controller;

import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.service.AdminStoreService;
import br.com.nuvemcustomfields.service.BuyerUploadService;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BuyerUploadControllerUnitTest {
    @Test
    void downloadsSvgAsAnAttachmentWithRestrictedHeaders() throws Exception {
        var service = mock(BuyerUploadService.class);
        var stores = mock(AdminStoreService.class);
        var session = new MockHttpSession();
        var store = new Store();
        store.setStoreId(42L);
        when(stores.requireCurrentStore(session)).thenReturn(store);
        byte[] svg = "<svg xmlns=\"http://www.w3.org/2000/svg\"/>".getBytes(StandardCharsets.UTF_8);
        when(service.download(42L, "svg-id")).thenReturn(
                new BuyerUploadService.Download("arte.svg", svg.length, new ByteArrayInputStream(svg)));

        var response = new BuyerUploadController(service, null, stores, null).download("svg-id", session);
        var headers = response.getHeaders();
        assertThat(headers.getContentDisposition().isAttachment()).isTrue();
        assertThat(headers.getContentDisposition().getFilename()).isEqualTo("arte.svg");
        assertThat(headers.getContentType()).isEqualTo(MediaType.APPLICATION_OCTET_STREAM);
        assertThat(headers.getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(headers.getFirst("Content-Security-Policy")).isEqualTo("sandbox");
        assertThat(headers.getContentLength()).isEqualTo(svg.length);
        var output = new ByteArrayOutputStream();
        response.getBody().writeTo(output);
        assertThat(output.toByteArray()).isEqualTo(svg);
    }
}
