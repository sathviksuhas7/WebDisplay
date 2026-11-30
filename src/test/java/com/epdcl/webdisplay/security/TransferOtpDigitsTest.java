package com.epdcl.webdisplay.security;

import com.epdcl.webdisplay.exception.TransferException;
import com.epdcl.webdisplay.service.security.transfer.TransferOtpService;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Issue 5 for the transfer code: anything but 6 digits is refused by the server. */
class TransferOtpDigitsTest {

    private final TransferWorld w = new TransferWorld();

    @Test
    void lettersAndSymbolsAreRefusedAndTheRealCodeStillWorks() {
        String binding = TransferOtpService.binding(w.raviAcc.getId(), w.sitaAcc.getAccountNumber(), new BigDecimal("300.00"));
        TransferOtpService.Issued issued = w.otpService.issue(w.raviUser.getId(), binding, w.ravi.getPhone());
        String code = w.deliveredCodes.get(w.deliveredCodes.size() - 1);
        for (String bad : new String[]{"12a456", "abcdef", "12345!", "１２３４５６", "12345", "1234567"}) {
            assertEquals("OTP_INVALID", assertThrows(TransferException.class,
                    () -> w.otpService.verify(w.raviUser.getId(), issued.challengeId(), bad, binding)).getCode(), bad);
        }
        assertDoesNotThrow(() -> w.otpService.verify(w.raviUser.getId(), issued.challengeId(), code, binding),
                "format errors did not use up attempts");
    }
}
