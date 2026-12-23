package br.com.nuvemcustomfields.restock;

import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.properties.*;
import br.com.nuvemcustomfields.service.NuvemshopApiClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mock.web.*;
import org.springframework.ui.ExtendedModelMap;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class RestockFlowTest {
    private final ObjectMapper json=new ObjectMapper();
    private final RestockAccess access=mock();
    private final NuvemshopApiClient api=mock();
    private final RestockPush push=mock();
    private final JavaMailSender mail=mock();
    private final Store store=new Store();
    private JdbcTemplate db;
    private RestockController controller;
    private RestockQueue queue;
    private final MockHttpServletRequest http=new MockHttpServletRequest();

    @BeforeEach void setup() throws Exception {
        var data=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        db=new JdbcTemplate(data);
        db.execute("create table stores(store_id bigint primary key)");
        db.execute("insert into stores values (1),(2)");
        db.execute("create table store_email_history(store_id bigint,category varchar(40),recipient varchar(254),state varchar(20),source_key varchar(100))");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V100__restock.sql")).execute(data);
        var props=mock(NuvemshopProperties.class);
        when(props.appBaseUrl()).thenReturn("https://app.example");
        store.setStoreId(1L);
        when(access.store(1L)).thenReturn(Optional.of(store));
        when(push.configured()).thenReturn(true);
        when(mail.createMimeMessage()).thenAnswer(call -> new MimeMessage(Session.getInstance(new Properties())));
        var catalog=new RestockCatalog(api);
        queue=new RestockQueue(db,access,catalog,push,mail,new SesProperties("smtp",587,"user","pass","from@example.com"),props,90);
        controller=new RestockController(access,catalog,queue,push,db,json);
        stock(0,0);
    }
    private void stock(int medium,int large) throws Exception {
        when(api.getCatalogProduct(store,10)).thenReturn(json.readTree("""
                {"name":{"pt":"Camiseta"},"canonical_url":"https://loja.example/produtos/camiseta/",
                "variants":[{"id":20,"stock_management":true,"stock":%d,"values":[{"pt":"Azul M"}]},
                {"id":21,"stock_management":true,"stock":%d,"values":[{"pt":"Azul G"}]}]}
                """.formatted(medium,large)));
    }
    private RestockController.Confirmation signup() {
        return controller.signup(new RestockController.Signup(1,10,20,"test@example.com",true),http);
    }
    private void reconcileNow() {
        db.update("update restock_requests set next_check=current_timestamp");
        queue.reconcile();
    }
    @Test void onlySelectedVariantDispatchesAndRepeatedEventsCannotResend() throws Exception {
        var confirmation=signup();
        assertThat(signup().activation()).isNull();
        String endpoint="https://fcm.googleapis.com/fcm/send/test";
        controller.bind(new RestockController.Binding(UUID.fromString(confirmation.activation()),endpoint));
        when(push.send(endpoint)).thenReturn(201);
        stock(0,4);
        reconcileNow();
        verifyNoInteractions(mail);
        stock(4,4);
        reconcileNow();
        reconcileNow();
        verify(mail,times(1)).send(any(MimeMessage.class));
        verify(push,times(1)).send(endpoint);
        assertThat(db.queryForMap("select active,email_state,push_state from restock_requests"))
                .containsEntry("email_state","ACCEPTED").containsEntry("push_state","ACCEPTED").containsEntry("active",null);
        stock(0,1);
        assertThat(signup().cancellation()).isNotEmpty();
    }
    @Test void refusalKeepsEmailAndCancellationStopsBothChannels() throws Exception {
        var cancelled=signup();
        controller.cancel(UUID.fromString(cancelled.cancellation()),new ExtendedModelMap());
        assertThatThrownBy(()->controller.bind(new RestockController.Binding(UUID.fromString(cancelled.activation()),
                "https://fcm.googleapis.com/fcm/send/test"))).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        stock(2,0);
        reconcileNow();
        verifyNoInteractions(mail);
        stock(0,0);
        signup();
        stock(1,0);
        reconcileNow();
        verify(mail).send(any(MimeMessage.class));
        verify(push,never()).send(anyString());
    }
    @Test void rejectedPushRetriesAloneAndUnknownMailIsNeverRepeated() throws Exception {
        var c=signup();
        String endpoint="https://fcm.googleapis.com/fcm/send/test";
        controller.bind(new RestockController.Binding(UUID.fromString(c.activation()),endpoint));
        when(push.send(endpoint)).thenReturn(503,410);
        doThrow(new org.springframework.mail.MailSendException("uncertain")).when(mail).send(any(MimeMessage.class));
        stock(1,0);
        reconcileNow();
        reconcileNow();
        verify(mail).send(any(MimeMessage.class));
        verify(push,times(2)).send(endpoint);
        assertThat(db.queryForMap("select active,email_state,push_state,push_endpoint from restock_requests"))
                .containsEntry("active",null).containsEntry("email_state","UNKNOWN").containsEntry("push_state","FAILED")
                .containsEntry("push_endpoint",null);
    }
    @Test void privacyReportAndDeletionOnlyAffectRequestedStoreAndContact() throws Exception {
        signup();
        db.update("insert into store_email_history(store_id,category,recipient) values(1,'RESTOCK','test@example.com'),(2,'RESTOCK','test@example.com')");
        var privacy=new RestockPrivacy(db);
        var payload=json.readTree("""
                {"store_id":1,"customer":{"email":"test@example.com"},"data_request":{"id":123}}
                """);
        privacy.customer(payload,false);
        privacy.customer(payload,false);
        assertThat(db.queryForObject("select count(*) from restock_data_requests",Integer.class)).isOne();
        privacy.customer(payload,true);
        assertThat(db.queryForObject("select count(*) from restock_requests",Integer.class)).isZero();
        assertThat(db.queryForObject("select count(*) from restock_data_requests",Integer.class)).isZero();
        assertThat(db.queryForObject("select store_id from store_email_history",Long.class)).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void confirmedSmtpHistoryRecoversAfterWorkerRestartWithoutSendingAgain(int attempts) throws Exception {
        signup();
        db.update("update restock_requests set email_state='UNKNOWN',email_attempts=?",attempts);
        db.update("insert into store_email_history(store_id,state,source_key) select store_id,'ACCEPTED',concat('restock:',id,':0') from restock_requests");
        stock(1,0);
        reconcileNow();
        assertThat(db.queryForObject("select email_state from restock_requests",String.class)).isEqualTo("ACCEPTED");
        verifyNoInteractions(mail);
    }

    @Test void unauthorizedStoreAndRemovedVariant() throws Exception {
        assertThatThrownBy(()->controller.signup(new RestockController.Signup(2,10,20,"test@example.com",true),http))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        signup();
        when(api.getCatalogProduct(store,10)).thenReturn(json.readTree("{\"variants\":[]}"));
        reconcileNow();
        assertThat(db.queryForObject("select email_state from restock_requests",String.class)).isEqualTo("REMOVED");
        verifyNoInteractions(mail);
    }
}
