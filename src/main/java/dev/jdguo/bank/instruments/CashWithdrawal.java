package dev.jdguo.bank.instruments;

import dev.jdguo.bank.ledger.BankBooks;
import dev.jdguo.bank.ledger.TxResult;
import dev.jdguo.bank.market.DurablePlayerInventory;
import dev.jdguo.bank.persistence.BankRuntime;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.WorldSavePath;
import java.math.BigInteger;
import java.nio.file.Files;
import java.util.*;

/** Withdrawals never drop cash. A durable delivery receipt prevents redispatch after interruption. */
public final class CashWithdrawal {
    private CashWithdrawal() {}
    public static TxResult withdraw(ServerPlayerEntity player,String currency,BigInteger amount) {
        var server=player.getServer();
        if(server==null || !server.isOnThread() || BankRuntime.state==null || BankRuntime.server!=server
                || server.getPlayerManager().getPlayer(player.getUuid())!=player)
            return TxResult.fail("bank_not_ready","Bank is not ready for cash delivery");
        var books=BankRuntime.books();
        var def=books.primaryVirtual();
        if(def==null || !def.id().equals(currency)) return TxResult.fail("unknown_currency","No matching central note");
        if(amount==null || amount.signum()<=0) return TxResult.fail("bad_amount","Invalid amount");
        String partner=BankBooks.LOCAL_CASH_DELIVERY;
        var waiting=books.nextExternalInstrument(partner,player.getUuid());
        if(waiting!=null) {
            var owed=new BigInteger(waiting.get("amount").getAsString());
            if(!amount.equals(owed) || !currency.equals(waiting.get("currency").getAsString()))
                return TxResult.fail("cash_delivery_pending","Pending amount: "+owed);
            return deliver(player,currency,amount,def.name(),waiting.get("ref").getAsString());
        }
        if(books.balance(player.getUuid(),currency).compareTo(amount)<0)
            return TxResult.fail("insufficient_funds","Not enough balance");
        if(plan(player,currency,amount,def.name()).isEmpty()) return noSpace();
        if(player.getCommandTags().size()>=1024)
            return TxResult.fail("cash_delivery_pending","Inventory checkpoint full");
        String ref="cash-"+UUID.randomUUID();
        var result=BankRuntime.transact(bank->bank.prepareCentralCash(player.getUuid(),currency,amount,ref));
        if(!result.success()) return result;
        return deliver(player,currency,amount,def.name(),ref);
    }

    private static TxResult deliver(ServerPlayerEntity player,String currency,BigInteger amount,String name,String ref) {
        String marker="bank_cash_delivery_"+ref;
        try {
            var server=player.getServer();
            var playerPath=server.getSavePath(WorldSavePath.PLAYERDATA).resolve(player.getUuidAsString()+".dat");
            if(!Files.exists(playerPath)) DurablePlayerInventory.save(player);
            var saved=NbtIo.readCompressed(playerPath.toFile());
            if(saved==null) return pending();
            var tags=saved.getList("Tags",8);
            boolean disk=false;
            for(int i=0;i<tags.size();i++) if(marker.equals(tags.getString(i))) { disk=true; break; }
            boolean memory=player.getCommandTags().contains(marker);
            if(disk) {
                if(!memory || !DurablePlayerInventory.integratedReceiptConfirmed(player,marker)) return pending();
            } else {
                if(memory || DurablePlayerInventory.integratedHostReceiptPresent(player,marker)) return pending();
                var plan=plan(player,currency,amount,name);
                if(plan.isEmpty()) return TxResult.fail("cash_delivery_pending","Pending: free inventory space");
                if(!player.addCommandTag(marker)) return pending();
                var inventory=player.getInventory();
                for(int i=0;i<36;i++) {
                    var stack=plan.get().get(i);
                    if(!ItemStack.areEqual(inventory.getStack(i),stack)) inventory.setStack(i,stack);
                }
                inventory.markDirty();
                DurablePlayerInventory.save(player);
            }
            var result=BankRuntime.transact(bank->bank.finishExternalInstrument(BankBooks.LOCAL_CASH_DELIVERY,player.getUuid(),ref));
            if(!result.success()) return pending();
            player.removeScoreboardTag(marker);
            player.currentScreenHandler.sendContentUpdates();
            return TxResult.ok(amount,"Withdrew bank-note cash");
        } catch(Exception failure) {
            BankRuntime.LOGGER.warn("Cash delivery awaiting reconciliation {}",ref,failure);
            return pending();
        }
    }
    private static Optional<List<ItemStack>> plan(ServerPlayerEntity player,String currency,BigInteger amount,String name) {
        var target=new ArrayList<ItemStack>(36);
        for(int i=0;i<36;i++) target.add(player.getInventory().getStack(i).copy());
        for(var slip:NoteSeries.planCentralCash(amount)) {
            if(slip.sheets().compareTo(BigInteger.valueOf(36*64))>0) return Optional.empty();
            var proto=NotePaper.create(new PresentedNote(currency,null,slip.face()),name);
            int remaining=slip.sheets().intValueExact();
            for(int i=0;i<36 && remaining>0;i++) {
                var item=target.get(i);
                if(item.isEmpty() || !ItemStack.canCombine(item,proto)) continue;
                int accepted=Math.max(0,Math.min(remaining,item.getMaxCount()-item.getCount()));
                item.increment(accepted);
                remaining-=accepted;
            }
            for(int i=0;i<36 && remaining>0;i++) if(target.get(i).isEmpty()) {
                int accepted=Math.min(remaining,proto.getMaxCount());
                var pile=proto.copy();
                pile.setCount(accepted);
                target.set(i,pile);
                remaining-=accepted;
            }
            if(remaining>0) return Optional.empty();
        }
        return Optional.of(target);
    }
    private static TxResult pending() { return TxResult.fail("cash_delivery_pending","Cash delivery will not be issued again"); }
    private static TxResult noSpace() { return TxResult.fail("cash_inventory_full","Not enough inventory space"); }
}
