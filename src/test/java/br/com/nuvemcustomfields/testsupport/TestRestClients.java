package br.com.nuvemcustomfields.testsupport;

import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.web.client.RestClient;

public final class TestRestClients {
    private TestRestClients() {
    }

    public static RestClient.Builder jackson2Builder() {
        return RestClient.builder()
                .configureMessageConverters(converters -> converters.withJsonConverter(new MappingJackson2HttpMessageConverter()));
    }
}
