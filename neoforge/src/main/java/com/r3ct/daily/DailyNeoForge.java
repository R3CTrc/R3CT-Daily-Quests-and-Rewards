package com.r3ct.daily;

import com.r3ct.daily.config.DailyServerConfig;
import com.r3ct.daily.data.ModState;
import com.r3ct.daily.data.PlayerData;
import com.r3ct.daily.item.ModItems;
import com.r3ct.daily.logic.*;
import com.r3ct.daily.network.*;
import com.r3ct.daily.platform.Services;
import net.minecraft.ChatFormatting;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.level.block.BreakBlockEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import net.neoforged.neoforge.registries.RegisterEvent;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

@Mod(Constants.MOD_ID)
public class DailyNeoForge {

    public DailyNeoForge(IEventBus modEventBus, ModContainer modContainer) {
        Constants.LOG.info("Starting R3CT Daily system!");
        DailyServerConfig.loadAll();
        modEventBus.addListener(this::registerPayloads);
        modEventBus.addListener(this::onRegister);
        NeoForge.EVENT_BUS.register(this);

        if (FMLEnvironment.getDist() == Dist.CLIENT) {
            DailyNeoForgeClient.init(modContainer);
        }
    }

    private void registerPayloads(final RegisterPayloadHandlersEvent event) {
        final PayloadRegistrar registrar = event.registrar(Constants.MOD_ID);

        registrar.playToClient(ConfigSyncPayload.TYPE, ConfigSyncPayload.CODEC, (payload, context) -> {
            context.enqueueWork(() -> DailyNeoForgeClient.ClientPayloadHandlers.handleConfigSync(payload));
        });

        registrar.playToClient(OpenRewardsPayload.ID, OpenRewardsPayload.CODEC, (payload, context) -> {
            context.enqueueWork(() -> DailyNeoForgeClient.ClientPayloadHandlers.handleOpenRewards(payload));
        });
        registrar.playToClient(OpenQuestsPayload.ID, OpenQuestsPayload.CODEC, (payload, context) -> {
            context.enqueueWork(() -> DailyNeoForgeClient.ClientPayloadHandlers.handleOpenQuests(payload));
        });
        registrar.playToClient(SyncQuestsPayload.ID, SyncQuestsPayload.CODEC, (payload, context) -> {
            context.enqueueWork(() -> DailyNeoForgeClient.ClientPayloadHandlers.handleSyncQuests(payload));
        });
        registrar.playToClient(LeaderboardResponsePayload.ID, LeaderboardResponsePayload.CODEC, (payload, context) -> {
            context.enqueueWork(() -> DailyNeoForgeClient.ClientPayloadHandlers.handleLeaderboardResponse(payload));
        });

        registrar.playToServer(RequestLeaderboardPayload.ID, RequestLeaderboardPayload.CODEC, (payload, context) -> {
            context.enqueueWork(() -> {
                if (context.player() instanceof ServerPlayer player) {
                    int type = payload.boardType();
                    int currentTick = player.level().getServer().getTickCount();

                    if (LeaderboardManager.lastLeaderboardUpdateTick == -1 || (currentTick - LeaderboardManager.lastLeaderboardUpdateTick) >= DailyServerConfig.mechanics.technical.leaderboardUpdateIntervalTicks) {
                        LeaderboardManager.updateLeaderboardCache(player.level().getServer());
                        LeaderboardManager.lastLeaderboardUpdateTick = currentTick;
                    }
                    Services.PLATFORM.sendToPlayer(player, LeaderboardManager.getBoardForPlayer(player.level().getServer(), player, type));
                }
            });
        });
        registrar.playToServer(RerollQuestPayload.ID, RerollQuestPayload.CODEC, (payload, context) -> {
            context.enqueueWork(() -> {
                if (context.player() instanceof ServerPlayer player) {
                    QuestManager.rerollQuest(player, payload.questIndex());
                }
            });
        });

        registrar.playToServer(SubmitQuestItemPayload.TYPE, SubmitQuestItemPayload.STREAM_CODEC, (payload, context) -> {
            context.enqueueWork(() -> {
                if (context.player() instanceof ServerPlayer player) {
                    QuestManager.submitQuestItem(player, payload.questIndex(), payload.slotIndex());
                }
            });
        });
    }

    private void onRegister(RegisterEvent event) {
        if (event.getRegistryKey().equals(Registries.ITEM)) {
            ModItems.register();
        }

        event.register(Registries.CREATIVE_MODE_TAB, helper -> {
            helper.register(Identifier.parse("r3ct_daily:main_tab"),
                    CreativeModeTab.builder()
                            .title(Component.translatable("itemGroup.r3ct_daily.main_tab"))
                            .icon(() -> new ItemStack(ModItems.QUEST_SHIELD))
                            .displayItems((context, output) -> {
                                output.accept(ModItems.QUEST_SHIELD);
                                output.accept(ModItems.REWARD_SHIELD);
                            })
                            .build()
            );
        });
    }

    @SubscribeEvent
    public void onPlayerJoin(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;

        String questsJson = DailyServerConfig.getQuestsConfigString();
        String rewardsJson = DailyServerConfig.getRewardsConfigString();
        String mechanicsJson = DailyServerConfig.getServerConfigString();
        PacketDistributor.sendToPlayer(player, new ConfigSyncPayload(questsJson, rewardsJson, mechanicsJson));

        MinecraftServer server = player.level().getServer();

        LocalDate today = QuestManager.getCurrentQuestDate();
        PlayerData data = ModState.getPlayerData(server, player.getUUID());
        data.lastKnownName = player.getGameProfile().name();

        final boolean hasRewards = !today.toString().equals(data.lastRewardDate);
        final boolean isFirstLoginToday = !today.toString().equals(data.lastQuestDate);

        List<Component> freezeMessages = new ArrayList<>();

        if (isFirstLoginToday) {
            LocalDate yesterday = today.minusDays(1);

            if (data.lastRewardStreakDate != null && !data.lastRewardStreakDate.isEmpty()) {
                if (!data.lastRewardStreakDate.equals(yesterday.toString()) && !data.lastRewardStreakDate.equals(today.toString())) {
                    LocalDate lastStreakRewards = LocalDate.parse(data.lastRewardStreakDate);
                    long daysBetweenRewards = ChronoUnit.DAYS.between(lastStreakRewards, today);
                    long missedRewards = daysBetweenRewards - 1;

                    if (data.availableRewardShields >= missedRewards) {
                        data.availableRewardShields -= (int) missedRewards;
                        data.lastRewardStreakDate = yesterday.toString();

                        Component missedComp = Component.literal(String.valueOf(missedRewards)).withStyle(ChatFormatting.AQUA);
                        freezeMessages.add(Component.empty().append(QuestManager.getPrefix()).append(
                                Component.translatable("r3ct_daily.message.rewards.freeze_used", missedComp).withStyle(ChatFormatting.GREEN)
                        ));
                        QuestManager.grantAdvancement(player, "r3ct_daily:rewards/safe_player");
                    } else {
                        data.rewardStreak = 0;
                        data.availableRewardShields = 0;
                        data.absoluteRewardStreak = 0;
                        freezeMessages.add(Component.empty().append(QuestManager.getPrefix()).append(
                                Component.translatable("r3ct_daily.message.rewards.streak_reset").withStyle(ChatFormatting.RED)
                        ));
                    }
                }
            }

            if (data.lastQuestStreakDate != null && !data.lastQuestStreakDate.isEmpty() && !data.lastQuestStreakDate.equals(yesterday.toString()) && !data.lastQuestStreakDate.equals(today.toString())) {
                LocalDate lastStreakQuests = LocalDate.parse(data.lastQuestStreakDate);
                long daysBetweenQuests = ChronoUnit.DAYS.between(lastStreakQuests, today);
                long missedQuests = daysBetweenQuests - 1;

                if (data.availableQuestShields >= missedQuests) {
                    data.availableQuestShields -= (int) missedQuests;
                    data.lastQuestStreakDate = yesterday.toString();

                    Component missedComp = Component.literal(String.valueOf(missedQuests)).withStyle(ChatFormatting.AQUA);
                    freezeMessages.add(Component.empty().append(QuestManager.getPrefix()).append(
                            Component.translatable("r3ct_daily.message.quests.freeze_used", missedComp).withStyle(ChatFormatting.GREEN)
                    ));
                    QuestManager.grantAdvancement(player, "r3ct_daily:quests/time_lord");
                } else {
                    data.questStreak = 0;
                    data.availableQuestShields = 0;
                    freezeMessages.add(Component.empty().append(QuestManager.getPrefix()).append(
                            Component.translatable("r3ct_daily.message.quests.streak_reset").withStyle(ChatFormatting.RED)
                    ));
                }
            }

            data.lastQuestDate = today.toString();
            data.dailyQuestsCompletedToday = 0;

            List<Quest> newQuests = QuestManager.generateDailyQuests(data, player.getUUID(), today);
            data.activeQuests.clear();
            data.questProgress.clear();
            data.questRewardsClaimed.clear();

            for (Quest q : newQuests) {
                if (q != null && q.id != null) {
                    data.activeQuests.add(q.id);
                    data.questProgress.add(0);
                    data.questRewardsClaimed.add(false);
                }
            }
            server.getLevel(Level.OVERWORLD).getDataStorage().computeIfAbsent(ModState.TYPE).setDirty();
        }

        final int remainingQuests = 5 - data.dailyQuestsCompletedToday;

        Services.PLATFORM.sendToPlayer(player, new SyncQuestsPayload(
                data.questStreak, data.totalQuestPoints, data.dailyQuestsCompletedToday,
                data.activeQuests, data.questProgress, data.rewardStreak,
                data.perfectDaysCount, data.availableQuestShields, data.availableRewardShields,
                data.questRewardsClaimed, data.claimedPointRewards, data.pointCycle
        ));

        server.execute(() -> {
            if (hasRewards) {
                MutableComponent rewardMsg = Component.empty().append(QuestManager.getPrefix()).append(
                        Component.translatable("r3ct_daily.message.rewards.new_reward").withStyle(ChatFormatting.GREEN)
                ).append(Component.translatable("r3ct_daily.message.click_here")
                        .withStyle(Style.EMPTY
                                .withColor(ChatFormatting.YELLOW)
                                .withBold(true)
                                .withClickEvent(new ClickEvent.RunCommand("/daily rewards"))
                                .withHoverEvent(new HoverEvent.ShowText(Component.translatable("r3ct_daily.message.rewards.open_menu")))
                        )
                );
                player.sendSystemMessage(rewardMsg);
            }

            if (isFirstLoginToday) {
                MutableComponent questMsg = Component.empty().append(QuestManager.getPrefix()).append(
                        Component.translatable("r3ct_daily.message.quests.new_quests").withStyle(ChatFormatting.GREEN)
                ).append(Component.translatable("r3ct_daily.message.click_here")
                        .withStyle(Style.EMPTY
                                .withColor(ChatFormatting.YELLOW)
                                .withBold(true)
                                .withClickEvent(new ClickEvent.RunCommand("/daily quests"))
                                .withHoverEvent(new HoverEvent.ShowText(Component.translatable("r3ct_daily.message.quests.open_menu")))
                        )
                );
                player.sendSystemMessage(questMsg);

                for (Component msg : freezeMessages) {
                    player.sendSystemMessage(msg);
                }
            } else if (remainingQuests > 0) {
                Component countComp = Component.literal(String.valueOf(remainingQuests)).withStyle(ChatFormatting.YELLOW);
                MutableComponent reminderMsg = Component.empty().append(QuestManager.getPrefix()).append(
                        Component.translatable("r3ct_daily.message.quests.remaining", countComp).withStyle(ChatFormatting.GREEN)
                ).append(" ").append(Component.translatable("r3ct_daily.message.click_here")
                        .withStyle(Style.EMPTY
                                .withColor(ChatFormatting.YELLOW)
                                .withBold(true)
                                .withClickEvent(new ClickEvent.RunCommand("/daily quests"))
                                .withHoverEvent(new HoverEvent.ShowText(Component.translatable("r3ct_daily.message.quests.open_menu")))
                        )
                );
                player.sendSystemMessage(reminderMsg);
            }
        });
    }

    @SubscribeEvent
    public void onServerTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (server.getTickCount() % 1200 == 0) {
            LocalDate today = QuestManager.getCurrentQuestDate();
            String todayStr = today.toString();

            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                PlayerData data = ModState.getPlayerData(server, player.getUUID());
                if (!todayStr.equals(data.lastQuestDate)) {
                    QuestManager.refreshPlayerDailyData(player, server, today, data);
                }
            }
        }
    }

    @SubscribeEvent
    public void onDimensionChange(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            String dimId = event.getTo().identifier().toString();
            QuestEventHandlers.onDimensionChange(player, dimId);
        }
    }

    @SubscribeEvent
    public void onBlockBreak(BreakBlockEvent event) {
        if (event.getPlayer() instanceof ServerPlayer serverPlayer) {
            QuestEventHandlers.onBlockBreak(serverPlayer, event.getState(), event.getPos(), serverPlayer.level());
        }
    }

    @SubscribeEvent
    public void onEntityDeath(LivingDeathEvent event) {
        Entity attacker = event.getSource().getEntity();
        if (!(attacker instanceof ServerPlayer)) attacker = event.getEntity().getLastHurtByMob();

        if (attacker instanceof ServerPlayer serverPlayer) {
            QuestEventHandlers.onEntityDeath(serverPlayer, event.getEntity());
        }
    }

    @SubscribeEvent
    public void onRegisterCommands(RegisterCommandsEvent event) {
        DailyCommands.register(event.getDispatcher());
    }
}