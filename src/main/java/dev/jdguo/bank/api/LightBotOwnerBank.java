package dev.jdguo.bank.api;

import dev.jdguo.bank.ledger.ModulePayment.Outcome;
import dev.jdguo.bank.persistence.BankRuntime;
import java.util.UUID;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;

/** Personal Bot savings bridge for exact authorized light-unit purchases and their one-note wages. */
public final class LightBotOwnerBank {
    private static final String PROVIDER = "dev.societybots.militia.LightUnitEconomy";

    private LightBotOwnerBank() {}

    private static boolean ready(MinecraftServer s) {
        return s!=null && s.isOnThread() && BankRuntime.server==s && BankRuntime.state!=null
                && FabricLoader.getInstance().isModLoaded("societybots");
    }

    public static String receiptPurchase(MinecraftServer s,UUID unit,UUID seller,UUID oldContract,UUID buyer,UUID nextContract,UUID op) {
        return (ready(s)?BankRuntime.books().lightUnitSaleReceipt(unit,seller,oldContract,buyer,nextContract,op,true)
                :Outcome.UNAVAILABLE).name();
    }

    public static String postPurchase(MinecraftServer s,UUID unit,UUID seller,UUID oldContract,UUID buyer,UUID nextContract,UUID op) {
        String prior=receiptPurchase(s,unit,seller,oldContract,buyer,nextContract,op);
        if(!"NOT_FOUND".equals(prior)) return prior;
        try {
            var gate=Class.forName(PROVIDER).getMethod("personalPurchaseAuthority",MinecraftServer.class,
                    UUID.class,UUID.class,UUID.class,UUID.class,UUID.class,UUID.class);
            var mode=gate.invoke(null,s,unit,seller,oldContract,buyer,nextContract,op);
            if(!(mode instanceof Integer action) || action<1 || action>3) return Outcome.UNAVAILABLE.name();
            long tick=s.getOverworld().getTime();
            var result=BankRuntime.transact(b->b.postLightUnitSale(unit,seller,oldContract,buyer,nextContract,op,tick,action,true));
            if(result.success()) return receiptPurchase(s,unit,seller,oldContract,buyer,nextContract,op);
            return "denied".equals(result.code())?Outcome.DENIED.name():Outcome.UNAVAILABLE.name();
        } catch(ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return Outcome.UNAVAILABLE.name();
        }
    }

    public static String receiptWage(MinecraftServer s,UUID owner,UUID unit,UUID contract,UUID op) {
        return (ready(s)?BankRuntime.books().lightUnitPersonalWageReceipt(owner,unit,contract,op):Outcome.UNAVAILABLE).name();
    }

    public static String postWage(MinecraftServer s,UUID owner,UUID unit,UUID contract,UUID op) {
        String prior=receiptWage(s,owner,unit,contract,op);
        if(!"NOT_FOUND".equals(prior)) return prior;
        try {
            var gate=Class.forName(PROVIDER).getMethod("personalWageAuthority",MinecraftServer.class,
                    UUID.class,UUID.class,UUID.class,UUID.class);
            if(!Boolean.TRUE.equals(gate.invoke(null,s,owner,unit,contract,op))) return Outcome.DENIED.name();
            var result=BankRuntime.transact(b->b.postLightUnitPersonalWage(owner,unit,contract,op));
            if(result.success()) return receiptWage(s,owner,unit,contract,op);
            return "denied".equals(result.code())?Outcome.DENIED.name():Outcome.UNAVAILABLE.name();
        } catch(ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return Outcome.UNAVAILABLE.name();
        }
    }
}
