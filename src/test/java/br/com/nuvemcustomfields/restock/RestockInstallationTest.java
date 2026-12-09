package br.com.nuvemcustomfields.restock;

import br.com.nuvemcustomfields.testsupport.TestRestClients;
import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.properties.*;
import br.com.nuvemcustomfields.repository.StoreRepository;
import br.com.nuvemcustomfields.service.NuvemshopApiClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.web.client.MockRestServiceServer;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class RestockInstallationTest {
    @Test void installingAndRemovingStandaloneKeepsPilotRequestsAndOtherCredentials() throws Exception {
        var data=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        var db=new JdbcTemplate(data);
        db.execute("create table stores(store_id bigint primary key)");
        db.execute("insert into stores values(10)");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V100__restock.sql")).execute(data);
        var stores=mock(StoreRepository.class);
        var api=mock(NuvemshopApiClient.class);
        var props=mock(NuvemshopProperties.class);
        var builder=TestRestClients.jackson2Builder();
        var oauth=MockRestServiceServer.bindTo(builder).build();
        when(props.clientId()).thenReturn("nc");
        when(props.tokenUrl()).thenReturn("https://auth.example/token");
        when(props.authUrl()).thenReturn("https://auth.example/apps/{clientId}/authorize");
        when(props.appBaseUrl()).thenReturn("https://app.example");
        var access=new RestockAccess(db,stores,api,props,builder,"restock","test-secret",new FeatureAccessProperties("10:restock"));
        var identity=new Store();
        identity.setStoreId(10L);
        identity.setAccessToken("nc-test-token");
        when(stores.findByStoreIdForUpdate(10L)).thenReturn(Optional.of(identity));
        when(stores.findByStoreId(10L)).thenReturn(Optional.of(identity));
        when(stores.findActiveByStoreId(10L)).thenReturn(Optional.of(identity));
        oauth.expect(requestTo("https://auth.example/token")).andRespond(withSuccess(
                "{\"user_id\":10,\"access_token\":\"restock-test-token\",\"scope\":\"read_products\"}",MediaType.APPLICATION_JSON));
        when(api.listWebhooks(any())).thenReturn(new ObjectMapper().readTree("[]"));
        assertThat(access.install("code")).isEqualTo(10);
        oauth.verify();
        verify(api).createWebhook(argThat(s->"restock-test-token".equals(s.getAccessToken())),eq("product/updated"),eq("https://app.example/webhooks/restock"));
        assertThat(access.standalone(10).orElseThrow().getAccessToken()).isEqualTo("restock-test-token");
        db.update("""
                insert into restock_requests(id,store_id,product_id,variant_id,label,product_url,email,cancel_token)
                values(?,10,1,2,'Azul M','https://shop.example/products/1','example@example.test',?)
                """,UUID.randomUUID().toString(),UUID.randomUUID().toString());
        access.uninstall(10);
        assertThat(access.standalone(10)).isEmpty();
        assertThat(access.store(10).orElseThrow().getAccessToken()).isEqualTo("nc-test-token");
        assertThat(db.queryForObject("select count(*) from restock_requests",Integer.class)).isEqualTo(1);
    }
}
