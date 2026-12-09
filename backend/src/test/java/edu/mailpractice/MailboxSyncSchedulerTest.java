package edu.mailpractice;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class MailboxSyncSchedulerTest {
    Repositories.Bindings bindings=mock(Repositories.Bindings.class);
    ExternalMailboxService external=mock(ExternalMailboxService.class);
    Repositories.Bindings.SyncTarget target(long id) {
        var value=mock(Repositories.Bindings.SyncTarget.class); when(value.getId()).thenReturn(id); when(value.getAccountId()).thenReturn(1L); return value;
    }
    @Test void disabledSchedulerDoesNotScanOrConnect() {
        var scheduler=new MailboxSyncScheduler(bindings,external,false);
        try { scheduler.tick(); verifyNoInteractions(bindings,external); } finally { scheduler.close(); }
    }
    @Test void onlyTwoWorkersRunWithoutQueueAndRepeatedTicksCannotDuplicateRunningBinding() throws Exception {
        var targets=List.of(target(1),target(2),target(3),target(4));
        when(bindings.dueForSync(any(),any())).thenReturn(targets);
        CountDownLatch entered=new CountDownLatch(2), release=new CountDownLatch(1), done=new CountDownLatch(2);
        AtomicInteger calls=new AtomicInteger();
        doAnswer(call -> { calls.incrementAndGet(); entered.countDown(); try { release.await(5,TimeUnit.SECONDS); } finally { done.countDown(); } return null; }).when(external).syncIfDue(anyLong(),anyLong());
        var scheduler=new MailboxSyncScheduler(bindings,external,true);
        try {
            scheduler.tick(); assertThat(entered.await(3,TimeUnit.SECONDS)).isTrue();
            scheduler.tick(); assertThat(calls.get()).isEqualTo(2);
            verify(external,times(1)).syncIfDue(1L,1L); verify(external,times(1)).syncIfDue(1L,2L);
        } finally { release.countDown(); done.await(3,TimeUnit.SECONDS); scheduler.close(); }
    }
    @Test void oneMailboxFailureDoesNotPreventAnotherMailboxFromRunning() throws Exception {
        var targets=List.of(target(1),target(2));
        when(bindings.dueForSync(any(),any())).thenReturn(targets);
        CountDownLatch attempted=new CountDownLatch(2);
        doAnswer(call -> { attempted.countDown(); if ((Long)call.getArgument(1)==1L) throw new ApiError(502,"测试连接失败"); return null; }).when(external).syncIfDue(anyLong(),anyLong());
        var scheduler=new MailboxSyncScheduler(bindings,external,true);
        try { scheduler.tick(); assertThat(attempted.await(3,TimeUnit.SECONDS)).isTrue(); verify(external).syncIfDue(1L,2L); }
        finally { scheduler.close(); }
    }
}
