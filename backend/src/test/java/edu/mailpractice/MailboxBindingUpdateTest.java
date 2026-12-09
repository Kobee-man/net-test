package edu.mailpractice;

import edu.mailpractice.Domain.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:bindingupdate;DB_CLOSE_DELAY=-1",
    "spring.jpa.hibernate.ddl-auto=create-drop","mail-system.smtp.port=0"})
class MailboxBindingUpdateTest {
    @Autowired AuthService auth;
    @Autowired SecretBox secrets;
    @Autowired Repositories.Bindings bindings;
    @MockitoSpyBean ExternalMailboxService external;
    Account user;
    MailboxBinding original;
    @BeforeEach void setup() {
        user=auth.create("binding"+UUID.randomUUID().toString().substring(0,8),"绑定编辑测试","Local-test-4826","USER");
        original=new MailboxBinding(); original.accountId=user.id; original.provider="qq"; original.email="old@example.org";
        original.encryptedSecret=secrets.seal("original-secret"); original.smtpHost="smtp.qq.com"; original.smtpPort=465;
        original.imapHost="imap.qq.com"; original.imapPort=993; original.uidValidity="validity"; original.lastUid=123;
        original.lastSyncAt=Instant.parse("2026-11-01T00:00:00Z"); original=bindings.save(original);
    }
    ExternalMailboxService.BindingInput input(String email) { return new ExternalMailboxService.BindingInput("qq",email,"new-secret",null,null,null,null); }
    @Test void failedVerificationPreservesOriginalBindingAndSuccessfulReplacementResetsCursor() {
        doThrow(new ApiError(502,"测试连接失败")).when(external).verifyBinding(any());
        assertThatThrownBy(() -> external.replace(user,input("replacement@qq.com"))).isInstanceOf(ApiError.class);
        MailboxBinding unchanged=bindings.findById(original.id).orElseThrow();
        assertThat(unchanged.email).isEqualTo(original.email); assertThat(unchanged.lastUid).isEqualTo(123);
        assertThat(unchanged.encryptedSecret).isEqualTo(original.encryptedSecret);
        doNothing().when(external).verifyBinding(any());
        external.replace(user,input("replacement@qq.com"));
        MailboxBinding replaced=bindings.findById(original.id).orElseThrow();
        assertThat(replaced.email).isEqualTo("replacement@qq.com"); assertThat(replaced.lastUid).isZero();
        assertThat(replaced.uidValidity).isNull(); assertThat(replaced.lastSyncAt).isNull();
        assertThat(secrets.open(replaced.encryptedSecret)).isEqualTo("new-secret");
    }
    @Test void updatingAuthorizationForSameMailboxPreservesSyncProgress() {
        original.email="same@qq.com"; original=bindings.save(original);
        doNothing().when(external).verifyBinding(any()); external.replace(user,input("same@qq.com"));
        MailboxBinding updated=bindings.findById(original.id).orElseThrow();
        assertThat(updated.lastUid).isEqualTo(123); assertThat(updated.uidValidity).isEqualTo("validity");
        assertThat(updated.lastSyncAt).isEqualTo(original.lastSyncAt);
        assertThat(secrets.open(updated.encryptedSecret)).isEqualTo("new-secret");
    }
    @Test void concurrentBindingChangeDuringVerificationCannotBeOverwritten() {
        doAnswer(call -> { MailboxBinding changed=bindings.findById(original.id).orElseThrow();
            changed.encryptedSecret=secrets.seal("changed-elsewhere"); bindings.save(changed); return null;
        }).when(external).verifyBinding(any());
        assertThatThrownBy(() -> external.replace(user,input("replacement@qq.com")))
            .isInstanceOfSatisfying(ApiError.class,error -> assertThat(error.status).isEqualTo(409));
        assertThat(secrets.open(bindings.findById(original.id).orElseThrow().encryptedSecret)).isEqualTo("changed-elsewhere");
    }
    @Test void multipleBindingsSwitchIndependentlyAndEnforceOwnershipAndUniqueness() {
        doNothing().when(external).verifyBinding(any());
        Long second=(Long)external.bind(user,input("second@qq.com")).get("id");
        assertThat(external.list(user.id)).hasSize(2);
        assertThat(external.binding(user.id).orElseThrow().id).isEqualTo(original.id);
        external.activate(user.id,second);
        assertThat(external.binding(user.id).orElseThrow().id).isEqualTo(second);
        assertThat(bindings.findById(original.id).orElseThrow().lastUid).isEqualTo(123);
        assertThatThrownBy(() -> external.bind(user,input("SECOND@qq.com"))).isInstanceOf(ApiError.class);
        assertThatThrownBy(() -> external.replace(user,original.id,input("second@qq.com"))).isInstanceOf(ApiError.class);
        Account other=auth.create("other"+UUID.randomUUID().toString().substring(0,8),"其他账户","Local-test-4826","USER");
        assertThatThrownBy(() -> external.activate(other.id,second)).isInstanceOf(ApiError.class);
        assertThatThrownBy(() -> external.unbind(other.id,second)).isInstanceOf(ApiError.class);
        assertThatThrownBy(() -> external.sync(other,second)).isInstanceOf(ApiError.class);
        external.unbind(user.id,second);
        assertThat(external.binding(user.id).orElseThrow().id).isEqualTo(original.id);
        assertThat(external.view(external.binding(user.id).orElseThrow()).toString()).doesNotContain(original.encryptedSecret,"original-secret");
    }
    @Test void automaticFailuresBackOffPersistAndPauseStillAllowsManualSync() throws Exception {
        doThrow(new jakarta.mail.MessagingException("test-only-secret-must-not-leak")).when(external).imapStore(any());
        assertThatThrownBy(() -> external.syncIfDue(user.id,original.id)).isInstanceOf(ApiError.class);
        MailboxBinding failed=bindings.findById(original.id).orElseThrow();
        assertThat(failed.syncFailures).isEqualTo(1); assertThat(failed.lastUid).isEqualTo(123);
        assertThat(failed.nextSyncAt).isAfter(Instant.now().plusSeconds(50));
        assertThat(failed.syncResult).doesNotContain("test-only-secret");
        external.syncIfDue(user.id,original.id); // Future deadline: no network connection.
        verify(external,times(1)).imapStore(any());
        failed.nextSyncAt=Instant.now().minusSeconds(1); bindings.save(failed);
        assertThatThrownBy(() -> external.syncIfDue(user.id,original.id)).isInstanceOf(ApiError.class);
        failed=bindings.findById(original.id).orElseThrow();
        assertThat(failed.syncFailures).isEqualTo(2); assertThat(failed.nextSyncAt).isAfter(Instant.now().plusSeconds(110));
        failed.syncFailures=20; failed.nextSyncAt=Instant.now().minusSeconds(1); bindings.save(failed);
        assertThatThrownBy(() -> external.syncIfDue(user.id,original.id)).isInstanceOf(ApiError.class);
        assertThat(bindings.findById(original.id).orElseThrow().nextSyncAt).isBefore(Instant.now().plusSeconds(1801));
        external.autoSync(user.id,original.id,false); external.syncIfDue(user.id,original.id);
        assertThat(bindings.findById(original.id).orElseThrow().nextSyncAt).isNull();
        assertThatThrownBy(() -> external.sync(user,original.id)).isInstanceOf(ApiError.class);
        assertThat(bindings.findById(original.id).orElseThrow().nextSyncAt).isNull();
        Account other=auth.create("syncother"+UUID.randomUUID().toString().substring(0,8),"其他账户","Local-test-4826","USER");
        assertThatThrownBy(() -> external.autoSync(other.id,original.id,true)).isInstanceOf(ApiError.class);
    }
    @Test void manualAndAutomaticSyncShareLockAndReleaseItAfterFailure() throws Exception {
        CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        doAnswer(call -> { entered.countDown(); release.await(5,TimeUnit.SECONDS); throw new jakarta.mail.MessagingException("local-test"); }).when(external).imapStore(any());
        ExecutorService worker=Executors.newSingleThreadExecutor();
        try {
            Future<?> attempt=worker.submit(() -> { assertThatThrownBy(() -> external.syncIfDue(user.id,original.id)).isInstanceOf(ApiError.class); });
            assertThat(entered.await(3,TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> external.sync(user,original.id)).isInstanceOfSatisfying(ApiError.class,e -> assertThat(e.status).isEqualTo(409));
            release.countDown(); attempt.get(5,TimeUnit.SECONDS);
            assertThatThrownBy(() -> external.sync(user,original.id)).isInstanceOfSatisfying(ApiError.class,e -> assertThat(e.status).isEqualTo(502));
        } finally { release.countDown(); worker.shutdownNow(); }
    }
}
