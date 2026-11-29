package dev.jdguo.bank.api;

import dev.jdguo.bank.ledger.ModulePayment;
import dev.jdguo.bank.persistence.BankRuntime;
import java.math.BigDecimal;
import java.util.UUID;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;

public final class BotBuyoutCleanup {
    private BotBuyoutCleanup() {}

    public static ModulePayment.Outcome revokeDeclined(MinecraftServer server, UUID owner, UUID resident,
            UUID payrollMandate, UUID oneTimeMandate, UUID operation, String currency, BigDecimal amount) {
        if (server == null || !server.isOnThread() || BankRuntime.server != server || BankRuntime.state == null
                || !FabricLoader.getInstance().isModLoaded("societybots")) return ModulePayment.Outcome.UNAVAILABLE;
        try {
            var authorize = Class.forName("dev.societybots.fabric.LiveBuyout")
                    .getMethod("permitsDeclinedRevocation", MinecraftServer.class,
                            UUID.class, UUID.class, UUID.class, UUID.class, UUID.class, String.class, BigDecimal.class);
            if (!Boolean.TRUE.equals(authorize.invoke(null, server, owner, resident,
                    payrollMandate, oneTimeMandate, operation, currency, amount))) return ModulePayment.Outcome.DENIED;
            var result = BankRuntime.transact(books -> books.revokeDeclinedBuyout(
                    owner, resident, payrollMandate, oneTimeMandate, operation, currency, amount));
            if (result.success()) return ModulePayment.Outcome.PAID;
            return "denied".equals(result.code()) ? ModulePayment.Outcome.DENIED : ModulePayment.Outcome.UNAVAILABLE;
        } catch (RuntimeException | LinkageError | ReflectiveOperationException unavailable) {
            return ModulePayment.Outcome.UNAVAILABLE;
        }
    }
}
