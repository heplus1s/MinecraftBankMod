package dev.jdguo.bank;

import dev.jdguo.bank.commands.BankCommands;
import dev.jdguo.bank.currency.BankConfig;
import dev.jdguo.bank.currency.ConfigJson;
import dev.jdguo.bank.display.DisplayService;
import dev.jdguo.bank.gui.BankScreenHandler;
import dev.jdguo.bank.gui.BankMenus;
import dev.jdguo.bank.gui.GuiItems;
import dev.jdguo.bank.ledger.BankBooks;
import dev.jdguo.bank.market.IssuerLevy;
import dev.jdguo.bank.net.BankUiNetwork;
import dev.jdguo.bank.text.BankPhrases;
import dev.jdguo.bank.text.BankTalk;
import dev.jdguo.bank.market.MarketHooks;
import dev.jdguo.bank.outlet.OutletPoint;
import dev.jdguo.bank.persistence.BankRuntime;
import dev.jdguo.bank.persistence.BankWorldState;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.world.World;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.math.Box;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Bank for a dedicated server and for the integrated server in a Fabric client.
 * Fabric's {@code server} entrypoint does not run in singleplayer, so this uses
 * {@code main} and only hooks server lifecycle events. A vanilla client joining
 * a dedicated server still needs no mod and no resource pack.
 * A later market can implement {@link MarketHooks}; this build has no order book.
 */
public final class BankMod implements ModInitializer {
    private final DisplayService displays = new DisplayService();

    @Override
    public void onInitialize() {
        loadConfig();
        BankCommands.register(displays);
        BankUiNetwork.register();

        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            if (world.isClient() || hand != Hand.MAIN_HAND || !(player instanceof ServerPlayerEntity serverPlayer)) {
                return ActionResult.PASS;
            }
            if (BankRuntime.state == null) {
                return ActionResult.PASS;
            }
            var pos = hit.getBlockPos();
            String id = world.getRegistryKey().getValue().toString();
            OutletPoint outlet = BankRuntime.books().outletAtBlock(id, pos.getX(), pos.getY(), pos.getZ());
            if (outlet == null) {
                return ActionResult.PASS;
            }
            BankMenus.open(serverPlayer, outlet);
            return ActionResult.SUCCESS;
        });

        UseEntityCallback.EVENT.register((player, world, hand, entity, hit) -> openMarker(player, world, hand, entity, hit));

        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            BankRuntime.server = server;
            BankRuntime.state = BankWorldState.get(server);
            BankRuntime.LOGGER.info("中央银行已装入 {} 种货币，手续费 {}，网点 {}",
                    BankRuntime.books().currencies().size(),
                    BankRuntime.books().feeFraction(),
                    BankRuntime.books().outlets().size());
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            if (BankRuntime.state != null) {
                BankRuntime.state.markDirty();
                BankRuntime.state.writeBackup();
            }
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (BankRuntime.state == null) {
                return;
            }
            // Only explicitly configured policies rebalance; old saves stay untouched.
            if (server.getTicks() % 100 == 0) {
                BankRuntime.transact(book -> {
                    boolean changed = false;
                    for (var series : book.personalNotes()) {
                        var adjustment = book.rebalancePersonalPolicy(series.issuer());
                        changed |= adjustment.success();
                    }
                    return changed ? dev.jdguo.bank.ledger.TxResult.ok(java.math.BigInteger.ZERO, "Policies adjusted")
                            : dev.jdguo.bank.ledger.TxResult.fail("no_change", "");
                });
            }
            displays.tick(server);
            IssuerLevy.tick(server);
            long day = server.getOverworld().getTime() / 24000L;
            BankBooks.InterestDay interest = BankRuntime.books().accrueInterest(day);
            if (interest.moved()) {
                // A successful macro transaction also checkpoints today's interest.
                // No registry scan, copy or transaction on ordinary ticks.
                if (!BankRuntime.books().sovereignMacroDue(day)) {
                    BankRuntime.save();
                } else {
                    var macro = BankRuntime.transact(book -> book.runSovereignMacro(day));
                    if (!macro.success()) {
                        BankRuntime.LOGGER.warn("主权汇率日切未提交，MC 日 {}，原因 {}", day, macro.code());
                        BankRuntime.save();
                    }
                }
                for (BankBooks.InterestCredit credit : interest.credits()) {
                    ServerPlayerEntity paid = server.getPlayerManager().getPlayer(credit.player());
                    if (paid != null && credit.amount().signum() > 0) {
                        dev.jdguo.bank.market.PersonalNote series = credit.personalNote() == null
                                ? null : BankRuntime.books().personalNoteById(credit.personalNote());
                        net.minecraft.text.Text text = BankTalk.text(paid, series == null
                                ? BankPhrases.interestPaid(BankRuntime.books(), credit.player(), credit.amount())
                                : BankPhrases.personalInterestPaid(BankRuntime.books(), credit.player(), series.name(), credit.amount()));
                        paid.sendMessage(text, false);
                    }
                }
            }
            for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
                if (player.currentScreenHandler instanceof BankScreenHandler handler) {
                    if (!dev.jdguo.bank.net.BankUiNetwork.upgradeChest(player)) {
                        handler.tick();
                    }
                }
                Box box = player.getBoundingBox().expand(8.0);
                for (ItemEntity item : player.getWorld().getEntitiesByClass(ItemEntity.class, box,
                        entity -> GuiItems.isMarker(entity.getStack()))) {
                    item.discard();
                }
            }
        });
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> displays.onJoin(handler.player));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> displays.onQuit(handler.player));
        ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> displays.resync(newPlayer));
    }

    private static ActionResult openMarker(PlayerEntity player, World world, Hand hand, Entity entity, EntityHitResult hit) {
        if (world.isClient() || hand != Hand.MAIN_HAND || !(player instanceof ServerPlayerEntity serverPlayer)) {
            return ActionResult.PASS;
        }
        if (!entity.getCommandTags().contains(DisplayService.MARKER_TAG) || BankRuntime.state == null) {
            return ActionResult.PASS;
        }
        OutletPoint outlet = BankRuntime.books().outletByMarker(entity.getUuid());
        // Display parts ride the registered interaction marker. Never open a nearby
        // outlet merely because a random entity has a copied tag.
        if (outlet == null && entity.hasVehicle()) {
            Entity root = entity.getRootVehicle();
            if (root.getCommandTags().contains(DisplayService.MARKER_TAG)) {
                outlet = BankRuntime.books().outletByMarker(root.getUuid());
            }
        }
        if (outlet == null) {
            return ActionResult.PASS;
        }
        BankMenus.open(serverPlayer, outlet);
        return ActionResult.SUCCESS;
    }

    private static void loadConfig() {
        Path path = FabricLoader.getInstance().getConfigDir().resolve("bank.json");
        try {
            if (Files.notExists(path)) {
                Files.createDirectories(path.getParent());
                Files.writeString(path, ConfigJson.write(BankConfig.defaults()));
            }
            BankRuntime.config = ConfigJson.parse(Files.readString(path));
        } catch (Exception error) {
            BankRuntime.LOGGER.error("config/bank.json 读不了，改用内置默认", error);
            BankRuntime.config = BankConfig.defaults();
        }
    }
}
