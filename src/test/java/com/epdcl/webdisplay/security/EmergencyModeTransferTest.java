package com.epdcl.webdisplay.security;

import com.epdcl.webdisplay.exception.TransferException;
import com.epdcl.webdisplay.repo.AppSettingRepository;
import com.epdcl.webdisplay.service.impl.AccountService.TransferResult;
import com.epdcl.webdisplay.service.security.incident.EmergencyModeService;
import com.epdcl.webdisplay.service.security.transfer.TransferOtpRequiredException;
import com.epdcl.webdisplay.testsupport.Fakes;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Feature 2: the switches really change what transfers are allowed. */
class EmergencyModeTransferTest {

    private final TransferWorld w = new TransferWorld();
    private final EmergencyModeService em = new EmergencyModeService(Fakes.repository(AppSettingRepository.class, w.settingRows));

    EmergencyModeTransferTest() {
        w.service.setEmergencyMode(em);
    }

    @Test
    void normalModeChangesNothing() {
        w.paidBefore(w.raviAcc, w.sitaAcc);
        TransferResult r = w.service.transfer(w.cmd("10.00", "k-em-0001", null));
        assertNotNull(r.referenceNumber());
    }

    @Test
    void pauseAllTransfersRefusesEveryTransferAndMovesNoMoney() {
        w.paidBefore(w.raviAcc, w.sitaAcc);
        em.update(Map.of("pauseAllTransfers", true), "admin");
        TransferException e = assertThrows(TransferException.class, () -> w.service.transfer(w.cmd("10.00", "k-em-0002", null)));
        assertEquals("TRANSFERS_PAUSED", e.getCode());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, e.getStatus());
        assertEquals("50000.00", w.raviAcc.getBalance().toPlainString());
        em.allOff("admin");
        assertNotNull(w.service.transfer(w.cmd("10.00", "k-em-0002", null)).referenceNumber(), "works again after 'back to normal'");
    }

    @Test
    void pauseNewRecipientsOnlyBlocksNewOnes() {
        em.update(Map.of("pauseNewRecipients", true), "admin");
        TransferException e = assertThrows(TransferException.class, () -> w.service.transfer(w.cmd("10.00", "k-em-0003", null)));
        assertEquals("NEW_RECIPIENTS_PAUSED", e.getCode());
        assertTrue(w.ledger.rows.isEmpty());
        w.paidBefore(w.raviAcc, w.sitaAcc);
        assertNotNull(w.service.transfer(w.cmd("10.00", "k-em-0004", null)).referenceNumber(), "known recipient still works");
    }

    @Test
    void otpForEveryTransferAsksForACodeEvenForSmallKnownTransfers() {
        w.paidBefore(w.raviAcc, w.sitaAcc);
        em.update(Map.of("otpAllTransfers", true), "admin");
        TransferOtpRequiredException e = assertThrows(TransferOtpRequiredException.class,
                () -> w.service.transfer(w.cmd("1.00", "k-em-0005", null)));
        assertEquals("Extra security is on: every transfer needs a one-time code for now.", e.getReasons().get(0));
    }
}
