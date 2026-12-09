package edu.mailpractice;

import org.junit.jupiter.api.Test;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import static org.assertj.core.api.Assertions.*;

/** The stored timestamp decides inbox order, so it must come from the mail itself and never from the import time. */
class MailDateTest {
    @Test void headerDateWinsBecauseItIsWhatOtherMailClientsShow() {
        Instant header=Instant.parse("2024-03-05T08:00:00Z"), remoteReceipt=Instant.parse("2024-03-06T09:00:00Z");
        assertThat(MailService.resolveMailDate(Date.from(header),remoteReceipt)).isEqualTo(header);
    }
    @Test void remoteReceiptTimeIsUsedWhenTheDateHeaderIsMissing() {
        Instant remoteReceipt=Instant.parse("2024-03-06T09:00:00Z");
        assertThat(MailService.resolveMailDate(null,remoteReceipt)).isEqualTo(remoteReceipt);
    }
    @Test void absentTimestampsFallBackToNowInsteadOfFailing() {
        assertThat(MailService.resolveMailDate(null,null)).isCloseTo(Instant.now(),within(5,ChronoUnit.SECONDS));
    }
    @Test void futureDateIsClampedSoOneMailCannotJumpToTheTopForever() {
        Instant future=Instant.now().plus(365,ChronoUnit.DAYS);
        assertThat(MailService.resolveMailDate(Date.from(future),null)).isCloseTo(Instant.now(),within(5,ChronoUnit.SECONDS));
    }
    @Test void oldDateIsKeptSoHistoricalMailStaysInItsOwnPlace() {
        Instant old=Instant.parse("2001-09-09T01:46:40Z");
        assertThat(MailService.resolveMailDate(Date.from(old),null)).isEqualTo(old);
    }
}
