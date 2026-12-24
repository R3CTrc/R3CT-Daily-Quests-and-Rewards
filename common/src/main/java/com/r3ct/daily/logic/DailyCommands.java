package com.r3ct.daily.logic;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.r3ct.daily.config.DailyServerConfig;
import com.r3ct.daily.data.ModState;
import com.r3ct.daily.data.PlayerData;
import com.r3ct.daily.item.ModItems;
import com.r3ct.daily.network.OpenQuestsPayload;
import com.r3ct.daily.network.OpenRewardsPayload;
import com.r3ct.daily.network.SyncQuestsPayload;
import com.r3ct.daily.platform.Services;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

public class DailyCommands {

    public static LocalDate getCurrentQuestDate() {
        return LocalDateTime.now()
                .minusHours(DailyServerConfig.mechanics.technical.questRefreshHour)
                .toLocalDate();
    }

    private static void syncPlayerData(ServerPlayer target, PlayerData data) {
        MinecraftServer server = target.level().getServer();
        if (server != null) {
            server.getLevel(Level.OVERWORLD).getDataStorage().computeIfAbsent(ModState.TYPE).setDirty();
        }
        Services.PLATFORM.sendToPlayer(target, new SyncQuestsPayload(
                data.questStreak, data.totalQuestPoints, data.dailyQuestsCompletedToday,
                data.activeQuests, data.questProgress, data.rewardStreak,
                data.perfectDaysCount, data.availableQuestShields, data.availableRewardShields,
                data.questRewardsClaimed, data.claimedPointRewards, data.pointCycle
        ));
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        Predicate<CommandSourceStack> isOp = source -> {
            if (source.getPlayer() != null) {
                NameAndId nameAndId = new NameAndId(source.getPlayer().getGameProfile());
                return source.getServer().getPlayerList().isOp(nameAndId);
            }
            return true;
        };

        dispatcher.register(Commands.literal("daily")

                .then(Commands.literal("quests").executes(context -> {
                    ServerPlayer player = context.getSource().getPlayer();
                    if (player == null) return 0;
                    QuestManager.grantAdvancement(player, "r3ct_daily:quests/root");
                    PlayerData data = ModState.getPlayerData(context.getSource().getServer(), player.getUUID());
                    Services.PLATFORM.sendToPlayer(player, new OpenQuestsPayload(
                            data.questStreak, data.totalQuestPoints, data.dailyQuestsCompletedToday,
                            data.activeQuests, data.questProgress, data.rewardStreak,
                            data.perfectDaysCount, data.availableQuestShields,
                            data.questRewardsClaimed, data.claimedPointRewards, data.pointCycle,
                            DailyServerConfig.mechanics.quests.enableQuestRerolling,
                            DailyServerConfig.mechanics.quests.rerollCostEasy,
                            DailyServerConfig.mechanics.quests.rerollCostMedium,
                            DailyServerConfig.mechanics.quests.rerollCostHard,
                            DailyServerConfig.mechanics.quests.xpDailyReward,
                            DailyServerConfig.mechanics.quests.xpPerQuestEasy,
                            DailyServerConfig.mechanics.quests.xpPerQuestMedium,
                            DailyServerConfig.mechanics.quests.xpPerQuestHard,
                            DailyServerConfig.mechanics.streaks.perfectDaysForShield,
                            DailyServerConfig.mechanics.streaks.maxStoredQuestShields,
                            DailyServerConfig.mechanics.quests.questStreakXpMultiplier
                    ));
                    return 1;
                }))
                .then(Commands.literal("claimquest").then(Commands.argument("index", IntegerArgumentType.integer(0, 4)).executes(context -> {
                    ServerPlayer player = context.getSource().getPlayer();
                    if (player != null) QuestManager.claimQuestReward(player, IntegerArgumentType.getInteger(context, "index"));
                    return 1;
                })))
                .then(Commands.literal("claimpoints").then(Commands.argument("prog", IntegerArgumentType.integer(0, 200)).executes(context -> {
                    ServerPlayer player = context.getSource().getPlayer();
                    if (player != null) QuestManager.claimPointReward(player, IntegerArgumentType.getInteger(context, "prog"));
                    return 1;
                })))
                .then(Commands.literal("claimbonus").then(Commands.argument("dzien", IntegerArgumentType.integer(7, 21)).executes(context -> {
                    ServerPlayer player = context.getSource().getPlayer();
                    if (player != null) RewardManager.claimBonusReward(player, IntegerArgumentType.getInteger(context, "dzien"));
                    return 1;
                })))
                .then(Commands.literal("rewards").executes(context -> {
                    ServerPlayer player = context.getSource().getPlayer();
                    if (player == null) return 0;
                    QuestManager.grantAdvancement(player, "r3ct_daily:rewards/root");
                    PlayerData data = ModState.getPlayerData(context.getSource().getServer(), player.getUUID());
                    LocalDate today = getCurrentQuestDate();
                    LocalDate yesterday = today.minusDays(1);

                    int visualStreak = data.rewardStreak;
                    if (data.lastRewardStreakDate != null && !data.lastRewardStreakDate.isEmpty()) {
                        if (!data.lastRewardStreakDate.equals(today.toString()) && !data.lastRewardStreakDate.equals(yesterday.toString())) {
                            visualStreak = 0;
                        }
                    }
                    Services.PLATFORM.sendToPlayer(player, new OpenRewardsPayload(
                            data.rewardDay, data.lastRewardDate, visualStreak,
                            data.absoluteRewardStreak,
                            data.totalCollected, data.claimedRewardHistory,
                            data.availableRewardShields, data.claimedBonusRewards,
                            DailyServerConfig.mechanics.streaks.maxStoredRewardShields,
                            DailyServerConfig.mechanics.technical.questRefreshHour
                    ));
                    return 1;
                }))
                .then(Commands.literal("claimreward").executes(context -> {
                    ServerPlayer player = context.getSource().getPlayer();
                    if (player == null) return 0;
                    QuestManager.grantAdvancement(player, "r3ct_daily:rewards/first_reward");
                    LocalDate today = getCurrentQuestDate();
                    PlayerData data = ModState.getPlayerData(context.getSource().getServer(), player.getUUID());
                    if (today.toString().equals(data.lastRewardDate)) return 1;

                    if (data.lastRewardStreakDate != null && data.lastRewardStreakDate.equals(today.minusDays(1).toString())) {
                        data.rewardStreak = Math.min(data.rewardStreak + 1, 7);
                        data.absoluteRewardStreak++;
                    } else {
                        data.rewardStreak = 1;
                        data.absoluteRewardStreak = 1;
                    }
                    if (data.absoluteRewardStreak > data.maxRewardStreak) data.maxRewardStreak = data.absoluteRewardStreak;
                    if (data.rewardStreak == 7) QuestManager.grantAdvancement(player, "r3ct_daily:rewards/always_on_time");
                    data.lastRewardStreakDate = today.toString();

                    List<ItemStack> rewards = new ArrayList<>();
                    if (data.rewardDay <= 4) rewards.addAll(RewardManager.getTier1Rewards(context.getSource().getServer()));
                    else if (data.rewardDay <= 6) rewards.addAll(RewardManager.getTier2Rewards(context.getSource().getServer()));
                    else rewards.addAll(RewardManager.getTier3Rewards(context.getSource().getServer()));

                    boolean hasStreakBonus = data.rewardStreak >= 7;
                    if (hasStreakBonus) {
                        ItemStack bonusItem = RewardManager.getStreakBonusReward(data.rewardDay, context.getSource().getServer());
                        if (!bonusItem.isEmpty()) {
                            rewards.add(bonusItem);
                        }
                    }

                    StringBuilder historyBuilder = new StringBuilder();

                    Component dayComp = Component.literal(String.valueOf(data.rewardDay)).withStyle(ChatFormatting.YELLOW);
                    player.sendSystemMessage(Component.empty().append(QuestManager.getPrefix()).append(
                            Component.translatable("r3ct_daily.message.rewards.claimed_base", dayComp).withStyle(ChatFormatting.GREEN)
                    ));

                    if (hasStreakBonus) {
                        player.sendSystemMessage(Component.empty().append(QuestManager.getPrefix()).append(
                                Component.translatable("r3ct_daily.message.rewards.streak_bonus").withStyle(ChatFormatting.GOLD)
                        ));
                    }

                    for (ItemStack rewardStack : rewards) {
                        int amount = rewardStack.getCount();
                        String translationKey = rewardStack.getItem().getDescriptionId();
                        Component amountComp = Component.literal(String.valueOf(amount)).withStyle(ChatFormatting.AQUA);
                        Component translatedItem = rewardStack.getHoverName().copy().withStyle(ChatFormatting.AQUA);

                        QuestManager.giveOrDrop(player, rewardStack);

                        player.sendSystemMessage(Component.empty().append(QuestManager.getPrefix()).append(
                                Component.translatable("r3ct_daily.message.quests.item_gained", amountComp, translatedItem).withStyle(ChatFormatting.GREEN)
                        ));

                        if (!historyBuilder.isEmpty()) historyBuilder.append(",");
                        historyBuilder.append(amount).append(";").append(translationKey);
                    }

                    while(data.claimedRewardHistory.size() < 7) {
                        data.claimedRewardHistory.add("");
                    }
                    data.claimedRewardHistory.set(data.rewardDay - 1, historyBuilder.toString());
                    data.totalCollected++;

                    QuestManager.grantAdvancement(player, "r3ct_daily:rewards/first_reward");
                    if (data.totalCollected >= 50) QuestManager.grantAdvancement(player, "r3ct_daily:rewards/login_veteran");
                    if (data.rewardDay == 7) {
                        QuestManager.grantAdvancement(player, "r3ct_daily:rewards/rich_week");
                        QuestManager.giveOrDrop(player, new ItemStack(ModItems.REWARD_SHIELD));
                        player.sendSystemMessage(Component.empty().append(QuestManager.getPrefix()).append(
                                Component.translatable("r3ct_daily.message.rewards.shield_item_received").withStyle(ChatFormatting.GREEN)
                        ));
                    }

                    data.lastRewardDate = today.toString();
                    data.rewardDay = (data.rewardDay >= 7) ? 1 : data.rewardDay + 1;
                    context.getSource().getServer().getLevel(Level.OVERWORLD).getDataStorage().computeIfAbsent(ModState.TYPE).setDirty();

                    Services.PLATFORM.sendToPlayer(player, new OpenRewardsPayload(
                            data.rewardDay, data.lastRewardDate, data.rewardStreak,
                            data.absoluteRewardStreak,
                            data.totalCollected, data.claimedRewardHistory,
                            data.availableRewardShields, data.claimedBonusRewards,
                            DailyServerConfig.mechanics.streaks.maxStoredRewardShields,
                            DailyServerConfig.mechanics.technical.questRefreshHour
                    ));
                    return 1;
                }))

                .then(Commands.literal("admin").requires(isOp)

                        .then(Commands.literal("reload").executes(context -> {
                            DailyServerConfig.loadAll();
                            context.getSource().sendSuccess(() -> Component.translatable("r3ct_daily.command.reload.success").withStyle(ChatFormatting.GREEN), true);
                            return 1;
                        }))

                        .then(Commands.literal("forcecomplete").then(Commands.argument("target", EntityArgument.player())
                                .then(Commands.literal("all").executes(context -> {
                                    ServerPlayer target = EntityArgument.getPlayer(context, "target");
                                    Component targetName = Component.literal(target.getName().getString()).withStyle(ChatFormatting.YELLOW);

                                    boolean anyCompleted = false;
                                    for (int i = 0; i < 5; i++) {
                                        if (QuestManager.forceCompleteQuest(target, i, true)) anyCompleted = true;
                                    }
                                    if (anyCompleted) {
                                        syncPlayerData(target, ModState.getPlayerData(context.getSource().getServer(), target.getUUID()));
                                        context.getSource().sendSuccess(() -> Component.translatable("r3ct_daily.command.forcecomplete.all_success", targetName).withStyle(ChatFormatting.GREEN), true);
                                    } else {
                                        context.getSource().sendSuccess(() -> Component.translatable("r3ct_daily.command.forcecomplete.all_already_done", targetName).withStyle(ChatFormatting.RED), false);
                                    }
                                    return 1;
                                }))
                                .then(Commands.argument("index", IntegerArgumentType.integer(1, 5)).executes(context -> {
                                    ServerPlayer target = EntityArgument.getPlayer(context, "target");
                                    int index = IntegerArgumentType.getInteger(context, "index") - 1;
                                    Component targetName = Component.literal(target.getName().getString()).withStyle(ChatFormatting.YELLOW);
                                    Component indexComp = Component.literal(String.valueOf(index + 1)).withStyle(ChatFormatting.YELLOW);

                                    boolean success = QuestManager.forceCompleteQuest(target, index, false);
                                    if (success) context.getSource().sendSuccess(() -> Component.translatable("r3ct_daily.command.forcecomplete.single_success", indexComp, targetName).withStyle(ChatFormatting.GREEN), true);
                                    else context.getSource().sendSuccess(() -> Component.translatable("r3ct_daily.command.forcecomplete.single_already_done", indexComp, targetName).withStyle(ChatFormatting.RED), false);
                                    return 1;
                                }))
                        ))

                        .then(Commands.literal("new_quests").then(Commands.argument("target", EntityArgument.player()).executes(context -> {
                            ServerPlayer target = EntityArgument.getPlayer(context, "target");
                            PlayerData data = ModState.getPlayerData(context.getSource().getServer(), target.getUUID());

                            data.dailyQuestsCompletedToday = 0;

                            LocalDate today = getCurrentQuestDate();
                            List<Quest> newQuests = QuestManager.generateDailyQuests(data, UUID.randomUUID(), today);

                            data.activeQuests.clear();
                            data.questProgress.clear();
                            data.questRewardsClaimed.clear();

                            for (Quest quest : newQuests) {
                                if (quest != null && quest.id != null) {
                                    data.activeQuests.add(quest.id);
                                    data.questProgress.add(0);
                                    data.questRewardsClaimed.add(false);
                                }
                            }

                            syncPlayerData(target, data);
                            context.getSource().sendSuccess(() -> Component.translatable("r3ct_daily.command.admin.test.new_quests", Component.literal(target.getName().getString()).withStyle(ChatFormatting.YELLOW)).withStyle(ChatFormatting.GREEN), true);
                            return 1;
                        })))

                        .then(Commands.literal("points")
                                .then(Commands.literal("add").then(Commands.argument("target", EntityArgument.player()).then(Commands.argument("amount", IntegerArgumentType.integer(1)).executes(context -> {
                                    ServerPlayer target = EntityArgument.getPlayer(context, "target");
                                    int amount = IntegerArgumentType.getInteger(context, "amount");
                                    PlayerData data = ModState.getPlayerData(context.getSource().getServer(), target.getUUID());
                                    data.totalQuestPoints += amount;
                                    syncPlayerData(target, data);

                                    Component targetName = Component.literal(target.getName().getString()).withStyle(ChatFormatting.YELLOW);
                                    Component amountComp = Component.literal(String.valueOf(amount)).withStyle(ChatFormatting.LIGHT_PURPLE);
                                    Component totalComp = Component.literal(String.valueOf(data.totalQuestPoints)).withStyle(ChatFormatting.LIGHT_PURPLE);

                                    context.getSource().sendSuccess(() -> Component.translatable("r3ct_daily.command.admin.points.add", amountComp, targetName, totalComp).withStyle(ChatFormatting.GREEN), true);
                                    return 1;
                                }))))
                                .then(Commands.literal("set").then(Commands.argument("target", EntityArgument.player()).then(Commands.argument("amount", IntegerArgumentType.integer(0)).executes(context -> {
                                    ServerPlayer target = EntityArgument.getPlayer(context, "target");
                                    int amount = IntegerArgumentType.getInteger(context, "amount");
                                    PlayerData data = ModState.getPlayerData(context.getSource().getServer(), target.getUUID());
                                    data.totalQuestPoints = amount;
                                    syncPlayerData(target, data);

                                    Component targetName = Component.literal(target.getName().getString()).withStyle(ChatFormatting.YELLOW);
                                    Component amountComp = Component.literal(String.valueOf(amount)).withStyle(ChatFormatting.LIGHT_PURPLE);

                                    context.getSource().sendSuccess(() -> Component.translatable("r3ct_daily.command.admin.points.set", amountComp, targetName).withStyle(ChatFormatting.GREEN), true);
                                    return 1;
                                }))))
                                .then(Commands.literal("remove").then(Commands.argument("target", EntityArgument.player()).then(Commands.argument("amount", IntegerArgumentType.integer(1)).executes(context -> {
                                    ServerPlayer target = EntityArgument.getPlayer(context, "target");
                                    int amount = IntegerArgumentType.getInteger(context, "amount");
                                    PlayerData data = ModState.getPlayerData(context.getSource().getServer(), target.getUUID());
                                    data.totalQuestPoints = Math.max(0, data.totalQuestPoints - amount);

                                    syncPlayerData(target, data);

                                    Component targetName = Component.literal(target.getName().getString()).withStyle(ChatFormatting.YELLOW);
                                    Component amountComp = Component.literal(String.valueOf(amount)).withStyle(ChatFormatting.LIGHT_PURPLE);
                                    Component totalComp = Component.literal(String.valueOf(data.totalQuestPoints)).withStyle(ChatFormatting.LIGHT_PURPLE);

                                    context.getSource().sendSuccess(() -> Component.translatable("r3ct_daily.command.admin.points.remove", amountComp, targetName, totalComp).withStyle(ChatFormatting.GREEN), true);
                                    return 1;
                                }))))
                        )

                        .then(Commands.literal("streak")
                                .then(Commands.literal("set")
                                        .then(Commands.literal("quests").then(Commands.argument("target", EntityArgument.player()).then(Commands.argument("amount", IntegerArgumentType.integer(0)).executes(context -> {
                                            ServerPlayer target = EntityArgument.getPlayer(context, "target");
                                            int amount = IntegerArgumentType.getInteger(context, "amount");
                                            PlayerData data = ModState.getPlayerData(context.getSource().getServer(), target.getUUID());

                                            data.questStreak = amount;
                                            if (amount > data.maxQuestStreak) {
                                                data.maxQuestStreak = amount;
                                            }

                                            LocalDate today = getCurrentQuestDate();
                                            if (today.toString().equals(data.lastQuestDate)) {
                                                data.lastQuestStreakDate = today.toString();
                                            } else {
                                                data.lastQuestStreakDate = today.minusDays(1).toString();
                                            }

                                            syncPlayerData(target, data);

                                            Component targetName = Component.literal(target.getName().getString()).withStyle(ChatFormatting.YELLOW);
                                            Component amountComp = Component.literal(String.valueOf(amount)).withStyle(ChatFormatting.YELLOW);

                                            context.getSource().sendSuccess(() -> Component.translatable("r3ct_daily.command.admin.streak.quests", targetName, amountComp).withStyle(ChatFormatting.GREEN), true);
                                            return 1;
                                        }))))
                                        .then(Commands.literal("rewards").then(Commands.argument("target", EntityArgument.player()).then(Commands.argument("amount", IntegerArgumentType.integer(0)).executes(context -> {
                                            ServerPlayer target = EntityArgument.getPlayer(context, "target");
                                            int amount = IntegerArgumentType.getInteger(context, "amount");
                                            PlayerData data = ModState.getPlayerData(context.getSource().getServer(), target.getUUID());

                                            data.rewardStreak = Math.min(amount, 7);
                                            data.absoluteRewardStreak = amount;
                                            if (amount > data.maxRewardStreak) {
                                                data.maxRewardStreak = amount;
                                            }

                                            LocalDate today = getCurrentQuestDate();
                                            if (today.toString().equals(data.lastRewardDate)) {
                                                data.lastRewardStreakDate = today.toString();
                                            } else {
                                                data.lastRewardStreakDate = today.minusDays(1).toString();
                                            }

                                            syncPlayerData(target, data);

                                            Component targetName = Component.literal(target.getName().getString()).withStyle(ChatFormatting.YELLOW);
                                            Component amountComp = Component.literal(String.valueOf(amount)).withStyle(ChatFormatting.YELLOW);

                                            context.getSource().sendSuccess(() -> Component.translatable("r3ct_daily.command.admin.streak.rewards", targetName, amountComp).withStyle(ChatFormatting.GREEN), true);
                                            return 1;
                                        }))))
                                )
                        )

                        .then(Commands.literal("shields")
                                .then(Commands.literal("set")
                                        .then(Commands.literal("quests").then(Commands.argument("target", EntityArgument.player()).then(Commands.argument("amount", IntegerArgumentType.integer(0)).executes(context -> {
                                            ServerPlayer target = EntityArgument.getPlayer(context, "target");
                                            int amount = IntegerArgumentType.getInteger(context, "amount");
                                            PlayerData data = ModState.getPlayerData(context.getSource().getServer(), target.getUUID());
                                            data.availableQuestShields = amount;
                                            syncPlayerData(target, data);

                                            Component targetName = Component.literal(target.getName().getString()).withStyle(ChatFormatting.YELLOW);
                                            Component amountComp = Component.literal(String.valueOf(amount)).withStyle(ChatFormatting.AQUA);

                                            context.getSource().sendSuccess(() -> Component.translatable("r3ct_daily.command.admin.shields.quests", targetName, amountComp).withStyle(ChatFormatting.GREEN), true);
                                            return 1;
                                        }))))
                                        .then(Commands.literal("rewards").then(Commands.argument("target", EntityArgument.player()).then(Commands.argument("amount", IntegerArgumentType.integer(0)).executes(context -> {
                                            ServerPlayer target = EntityArgument.getPlayer(context, "target");
                                            int amount = IntegerArgumentType.getInteger(context, "amount");
                                            PlayerData data = ModState.getPlayerData(context.getSource().getServer(), target.getUUID());
                                            data.availableRewardShields = amount;
                                            syncPlayerData(target, data);

                                            Component targetName = Component.literal(target.getName().getString()).withStyle(ChatFormatting.YELLOW);
                                            Component amountComp = Component.literal(String.valueOf(amount)).withStyle(ChatFormatting.AQUA);

                                            context.getSource().sendSuccess(() -> Component.translatable("r3ct_daily.command.admin.shields.rewards", targetName, amountComp).withStyle(ChatFormatting.GREEN), true);
                                            return 1;
                                        }))))
                                )
                        )

                        .then(Commands.literal("dimensions")
                                .then(Commands.literal("unlock").then(Commands.argument("target", EntityArgument.player()).then(Commands.argument("dim", StringArgumentType.word()).executes(context -> {
                                    ServerPlayer target = EntityArgument.getPlayer(context, "target");
                                    String dimensionName = StringArgumentType.getString(context, "dim");
                                    PlayerData data = ModState.getPlayerData(context.getSource().getServer(), target.getUUID());

                                    Component dimComp = Component.literal(dimensionName).withStyle(ChatFormatting.LIGHT_PURPLE);
                                    Component targetName = Component.literal(target.getName().getString()).withStyle(ChatFormatting.YELLOW);

                                    if (!data.unlockedDimensions.contains(dimensionName)) {
                                        data.unlockedDimensions.add(dimensionName);
                                        syncPlayerData(target, data);
                                        context.getSource().sendSuccess(() -> Component.translatable("r3ct_daily.command.admin.dimensions.unlock.success", dimComp, targetName).withStyle(ChatFormatting.GREEN), true);
                                    } else {
                                        context.getSource().sendSuccess(() -> Component.translatable("r3ct_daily.command.admin.dimensions.unlock.fail", targetName, dimComp).withStyle(ChatFormatting.RED), false);
                                    }
                                    return 1;
                                }))))
                                .then(Commands.literal("revoke").then(Commands.argument("target", EntityArgument.player()).then(Commands.argument("dim", StringArgumentType.word()).executes(context -> {
                                    ServerPlayer target = EntityArgument.getPlayer(context, "target");
                                    String dimensionName = StringArgumentType.getString(context, "dim");
                                    PlayerData data = ModState.getPlayerData(context.getSource().getServer(), target.getUUID());

                                    Component dimComp = Component.literal(dimensionName).withStyle(ChatFormatting.LIGHT_PURPLE);
                                    Component targetName = Component.literal(target.getName().getString()).withStyle(ChatFormatting.YELLOW);

                                    if (data.unlockedDimensions.contains(dimensionName)) {
                                        data.unlockedDimensions.remove(dimensionName);
                                        syncPlayerData(target, data);
                                        context.getSource().sendSuccess(() -> Component.translatable("r3ct_daily.command.admin.dimensions.revoke.success", dimComp, targetName).withStyle(ChatFormatting.GREEN), true);
                                    } else {
                                        context.getSource().sendSuccess(() -> Component.translatable("r3ct_daily.command.admin.dimensions.revoke.fail", targetName, dimComp).withStyle(ChatFormatting.RED), false);
                                    }
                                    return 1;
                                }))))
                        )

                        .then(Commands.literal("clear_data")
                                .then(Commands.argument("target", EntityArgument.player())
                                        .executes(context -> {
                                            ServerPlayer target = EntityArgument.getPlayer(context, "target");
                                            ModState state = ModState.get(context.getSource().getServer());
                                            PlayerData newData = new PlayerData();
                                            newData.lastKnownName = target.getGameProfile().name();
                                            state.players.put(target.getUUID(), newData);
                                            syncPlayerData(target, newData);

                                            Component targetName = Component.literal(target.getName().getString()).withStyle(ChatFormatting.YELLOW);
                                            context.getSource().sendSuccess(() -> Component.translatable("r3ct_daily.command.admin.clear_data.success", targetName).withStyle(ChatFormatting.GREEN), true);
                                            return 1;
                                        })
                                )
                        )
                )
        );
    }
}