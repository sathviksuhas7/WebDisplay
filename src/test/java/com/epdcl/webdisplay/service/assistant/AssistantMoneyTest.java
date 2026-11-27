package com.epdcl.webdisplay.service.assistant;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The chat assistant shows exact amounts (no conversion through double). */
class AssistantMoneyTest {

    @Test
    void amountsAreShownExactly() {
        assertEquals("₹0.30", CustomerAssistantEngine.money(new BigDecimal("0.10").add(new BigDecimal("0.20"))));
        assertEquals("₹0.00", CustomerAssistantEngine.money(null));
    }
}
