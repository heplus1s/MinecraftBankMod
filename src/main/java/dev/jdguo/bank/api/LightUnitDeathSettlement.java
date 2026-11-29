package dev.jdguo.bank.api;

import dev.jdguo.bank.ledger.ModulePayment;
import dev.jdguo.bank.persistence.BankRuntime;
import java.util.UUID;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;

public final class LightUnitDeathSettlement {
    private LightUnitDeathSettlement() {}

    public static ModulePayment.Outcome post(MinecraftServer server, UUID unit) {
        if (server == null || unit == null || !server.isOnThread() || BankRuntime.server != server
                || BankRuntime.state == null || !FabricLoader.getInstance().isModLoaded("societybots"))
            return ModulePayment.Outcome.UNAVAILABLE;
        try {
            var authorize = Class.forName("dev.societybots.militia.LightUnitEconomy")
                    .getMethod("deathAuthority", MinecraftServer.class, UUID.class);
            if (!Boolean.TRUE.equals(authorize.invoke(null, server, unit))) return ModulePayment.Outcome.DENIED;
            if (BankRuntime.books().lightUnitEstateSettled(unit)) return ModulePayment.Outcome.PAID;
            var result = BankRuntime.transact(books -> books.settleLightUnitEstate(unit));
            if (result.success()) return ModulePayment.Outcome.PAID;
            return "denied".equals(result.code()) ? ModulePayment.Outcome.DENIED : ModulePayment.Outcome.UNAVAILABLE;
        } catch (RuntimeException | LinkageError | ReflectiveOperationException unavailable) {
            return ModulePayment.Outcome.UNAVAILABLE;
        }
    }
}
