package dev.jdguo.bank.ui;

import com.google.gson.JsonObject;
import it.unimi.dsi.fastutil.booleans.BooleanConsumer;
import net.minecraft.client.gui.screen.ConfirmScreen;
import net.minecraft.text.Text;

/** Keep live bank snapshots from interrupting an open confirmation. */
final class BankConfirmScreen extends ConfirmScreen {
    private final BankTerminalScreen terminal;

    BankConfirmScreen(BankTerminalScreen terminal, BooleanConsumer callback, Text title, Text message, Text yes, Text no) {
        super(callback, title, message, yes, no);
        this.terminal = terminal;
    }

    void show(JsonObject data) {
        terminal.show(data);
    }
}
