package dev.jdguo.bank.ui;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BankDashboardTest {
    @Test void homeViewportAndCardButtonsStayInBoundsAtGuiScalesOneThroughFour() {
        int[][] windows = {{1280, 960}, {1366, 768}, {1920, 1080}, {2560, 1440}};
        for (int[] window : windows) for (int scale = 1; scale <= 4; scale++) {
            int w = Math.max(320, window[0] / scale), h = Math.max(240, window[1] / scale);
            var port = BankDashboard.viewport(w, h);
            assertTrue(port.fits(w, h));
            assertFalse(port.intersects(BankLayout.closeBox(w, h)));
            assertFalse(port.intersects(BankLayout.issuanceBox(w)));
            assertTrue(port.height() >= 100);
            var buttons = BankLayout.flow(port.x() + 6, port.y(), port.right() - 10, 4, 18,
                    java.util.List.of("存入","取出","转给玩家","开立汇票","兑付汇票","个人币交易"),
                    java.util.List.of(42,42,66,66,66,78)).boxes();
            for (int i = 0; i < buttons.size(); i++) {
                assertTrue(buttons.get(i).fits(w, h));
                for (int j = 0; j < i; j++) assertFalse(buttons.get(i).intersects(buttons.get(j)));
            }
        }
    }

    @Test void ellipsisKeepsSurrogatesAndFitsMeasuredWidth() {
        var length = (java.util.function.ToIntFunction<String>) s -> s.codePointCount(0, s.length());
        assertEquals("长🐉…", BankDashboard.shorten("长🐉机构账户", 3, length));
        assertEquals("钻石", BankDashboard.shorten("钻石", 2, length));
        assertEquals("", BankDashboard.shorten("钻石", 0, length));
    }

    @Test void shortcutsOnlyEditDraftAndPreserveDecimalPrecision() {
        assertEquals("1", BankDashboard.add("", "1"));
        assertEquals("10.25", BankDashboard.add("0.25", "10"));
        assertEquals("101", BankDashboard.add("1", "100"));
        assertEquals("10", BankDashboard.add("全部", "10"));
        assertNull(BankDashboard.number("1e3"));
        assertNull(BankDashboard.number("-1"));
    }
}
