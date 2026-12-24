package com.r3ct.daily.logic;

import com.r3ct.daily.config.DailyServerConfig;
import com.r3ct.daily.platform.Services;
import com.r3ct.daily.data.ModState;
import com.r3ct.daily.data.PlayerData;
import com.r3ct.daily.item.ModItems;
import com.r3ct.daily.network.SyncQuestsPayload;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockItemTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Prediction;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.structure.Structure;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

public class QuestManager {
    public static final List<Quest> EASY_QUESTS = new ArrayList<>();
    public static final List<Quest> MEDIUM_QUESTS = new ArrayList<>();
    public static final List<Quest> HARD_QUESTS = new ArrayList<>();
    public static final Map<String, Quest> QUEST_MAP = new ConcurrentHashMap<>();

    public static final Set<String> PLACED_BLOCKS = Collections.synchronizedSet(
            Collections.newSetFromMap(new LinkedHashMap<String, Boolean>(1000, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                    return size() > DailyServerConfig.mechanics.technical.placedBlocksCacheLimit;
                }
            })
    );

    public static Component getPrefix() {
        return Component.literal("[Daily] ").withStyle(ChatFormatting.AQUA);
    }

    public static void addPlacedBlock(BlockPos pos, Level level) {
        String key = level.dimension().identifier() + ";" + pos.getX() + ";" + pos.getY() + ";" + pos.getZ();
        PLACED_BLOCKS.add(key);
    }

    public static boolean removePlacedBlock(BlockPos pos, Level level) {
        String key = level.dimension().identifier() + ";" + pos.getX() + ";" + pos.getY() + ";" + pos.getZ();
        return PLACED_BLOCKS.remove(key);
    }

    public static void init() {}

    public static Quest getQuestById(String id) {
        return QUEST_MAP.get(id);
    }

    public static List<Quest> generateDailyQuests(PlayerData data, UUID playerUuid, LocalDate date) {

        long mostSigBits = playerUuid.getMostSignificantBits();
        long leastSigBits = playerUuid.getLeastSignificantBits();

        long epochDay = date.toEpochDay();
        long seed = mostSigBits ^ leastSigBits ^ (epochDay * 0x9E3779B97F4A7C15L);

        seed = (seed ^ (seed >>> 30)) * 0xBF58476D1CE4E5B9L;
        seed = (seed ^ (seed >>> 27)) * 0x94D049BB133111EBL;
        seed = seed ^ (seed >>> 31);

        Random random = new Random(seed);

        List<Quest> daily = new ArrayList<>();

        if (data.unlockedDimensions.isEmpty()) {
            data.unlockedDimensions.add("minecraft:overworld");
        }

        List<Quest> availableEasy = filterByDimension(EASY_QUESTS, data.unlockedDimensions);
        List<Quest> availableMedium = filterByDimension(MEDIUM_QUESTS, data.unlockedDimensions);
        List<Quest> availableHard = filterByDimension(HARD_QUESTS, data.unlockedDimensions);

        if (!availableEasy.isEmpty()) {
            Collections.shuffle(availableEasy, random);
            daily.add(availableEasy.get(0));
            if (availableEasy.size() > 1) daily.add(availableEasy.get(1));
        }

        if (!availableMedium.isEmpty()) {
            Collections.shuffle(availableMedium, random);
            daily.add(availableMedium.get(0));
            if (availableMedium.size() > 1) daily.add(availableMedium.get(1));
        }

        if (!availableHard.isEmpty()) {
            Collections.shuffle(availableHard, random);
            daily.add(availableHard.get(0));
        }

        List<Quest> allAvailable = new ArrayList<>();
        allAvailable.addAll(availableEasy);
        allAvailable.addAll(availableMedium);
        allAvailable.addAll(availableHard);

        while (daily.size() < 5 && !allAvailable.isEmpty()) {
            if (daily.containsAll(allAvailable)) break;
            Quest extra = allAvailable.get(random.nextInt(allAvailable.size()));
            if (!daily.contains(extra)) daily.add(extra);
        }

        return daily;
    }

    private static List<Quest> filterByDimension(List<Quest> pool, List<String> unlocked) {
        return pool.stream().filter(q -> {
            if (q.requiredDimension == null || q.requiredDimension.isEmpty() || q.requiredDimension.equals("minecraft:overworld")) {
                return unlocked.contains("minecraft:overworld");
            }
            return unlocked.contains(q.requiredDimension);
        }).collect(Collectors.toList());
    }

    public static void handleAction(ServerPlayer player, String actionType, String target) {
        handleAction(player, actionType, target, 1);
    }

    public static void handleAction(ServerPlayer player, String actionType, String target, int amount) {
        if (player.connection == null) return;

        MinecraftServer server = player.level().getServer();
        if (server == null) return;

        if (actionType.contains("DISTANCE") && !hasQuestTypeActive(player, actionType)) {
            return;
        }

        PlayerData data = ModState.getPlayerData(server, player.getUUID());
        boolean needsSync = false;

        for (int i = 0; i < data.activeQuests.size(); i++) {
            Quest q = getQuestById(data.activeQuests.get(i));

            if (q != null && q.actionType.equals(actionType)) {
                boolean targetMatches = q.target.equals("any") || q.target.equals(target);

                if (!targetMatches && (actionType.equals("VISIT_BIOME") || actionType.equals("TIME_IN_BIOME"))) {
                    if (target.contains(q.target)) {
                        targetMatches = true;
                    }
                }

                if (targetMatches) {

                    if (!isLocationValid(player, q.requiredLocation)) {
                        continue;
                    }

                    int oldProg = data.questProgress.get(i);

                    if (oldProg < q.requiredAmount) {
                        int newProg;

                        if (actionType.equals("HAS_ITEMS")) {
                            newProg = amount;
                        } else if (actionType.equals("PEARL_DISTANCE") || actionType.equals("LEVITATION_HEIGHT")) {
                            newProg = Math.max(oldProg, amount);
                        } else {
                            newProg = oldProg + amount;
                        }

                        if (newProg > q.requiredAmount) newProg = q.requiredAmount;
                        if (newProg < 0) newProg = 0;

                        if (newProg != oldProg) {
                            data.questProgress.set(i, newProg);

                            int syncInterval;
                            if (actionType.equals("ELYTRA_FLIGHT_NO_LAND")) {
                                syncInterval = DailyServerConfig.mechanics.technical.elytraSyncInterval;
                            } else if (actionType.contains("DISTANCE") || actionType.equals("LEVITATION_HEIGHT") || actionType.equals("PEARL_DISTANCE")) {
                                syncInterval = DailyServerConfig.mechanics.technical.distanceSyncInterval;
                            } else {
                                syncInterval = DailyServerConfig.mechanics.technical.actionSyncInterval;
                            }

                            if (syncInterval < 1) syncInterval = 1;

                            boolean passedInterval = (newProg / syncInterval) > (oldProg / syncInterval);

                            if (newProg >= q.requiredAmount || passedInterval) {
                                needsSync = true;
                            }

                            if (newProg >= q.requiredAmount) completeQuest(player, data, q);
                        }
                    }
                }
            }
        }

        if (needsSync) {
            syncPlayerQuests(player, data);
        }
    }

    public static boolean isLocationValid(ServerPlayer player, String location) {
        if (location == null || location.isEmpty() || location.equalsIgnoreCase("any")) return true;

        ServerLevel level = player.level();
        BlockPos pos = player.blockPosition();

        if (location.startsWith("biome:")) {
            String biomeId = location.substring(6);
            Holder<Biome> currentBiome = level.getBiome(pos);

            if (biomeId.startsWith("#")) {
                TagKey<Biome> tagKey = TagKey.create(Registries.BIOME, Identifier.parse(biomeId.substring(1).toLowerCase(Locale.ROOT)));
                return currentBiome.is(tagKey);
            } else {
                ResourceKey<Biome> resKey = ResourceKey.create(Registries.BIOME, Identifier.parse(biomeId.toLowerCase(Locale.ROOT)));
                return currentBiome.is(resKey);
            }
        }

        if (location.startsWith("structure:")) {
            String structureId = location.substring(10);

            if (structureId.startsWith("#")) {
                TagKey<Structure> tagKey = TagKey.create(Registries.STRUCTURE, Identifier.parse(structureId.substring(1).toLowerCase(Locale.ROOT)));
                return level.structureManager().getStructureWithPieceAt(pos, tagKey).isValid();
            } else {
                var lookup = level.registryAccess().lookupOrThrow(Registries.STRUCTURE);
                var structureKey = ResourceKey.create(Registries.STRUCTURE, Identifier.parse(structureId.toLowerCase(Locale.ROOT)));
                var structureHolder = lookup.get(structureKey);

                if (structureHolder.isPresent()) {
                    return level.structureManager().getStructureWithPieceAt(pos.getX(), pos.getY(), pos.getZ(), structureHolder.get().value()).isValid();
                }
            }
            return false;
        }

        return false;
    }

    private static void completeQuest(ServerPlayer player, PlayerData data, Quest q) {
        playSound(player, SoundEvents.PLAYER_LEVELUP, 1.0F, 1.0F);
        Component questNameComp = Component.translatable(q.name).withStyle(ChatFormatting.YELLOW);
        player.sendSystemMessage(Component.empty().append(getPrefix()).append(
                Component.translatable("r3ct_daily.message.quests.completed", questNameComp).withStyle(ChatFormatting.GREEN)
        ));
    }

    public static void submitQuestItem(ServerPlayer player, int questIndex, int slotIndex) {
        if (player.connection == null) return;

        MinecraftServer server = player.level().getServer();
        if (server == null) return;
        PlayerData data = ModState.getPlayerData(server, player.getUUID());

        if (questIndex < 0 || questIndex >= data.activeQuests.size()) return;
        if (data.questRewardsClaimed.get(questIndex)) return;

        Quest q = getQuestById(data.activeQuests.get(questIndex));
        if (q == null || !q.actionType.equals("SUBMIT_ITEMS")) return;

        int currentProg = data.questProgress.get(questIndex);
        if (currentProg >= q.requiredAmount) return;

        int needed = q.requiredAmount - currentProg;

        int taken = 0;
        Inventory inv = player.getInventory();

        if (slotIndex >= 0) {
            ItemStack stack = inv.getItem(slotIndex);
            if (isItemMatchingTarget(stack, q.target)) {
                int toTake = Math.min(needed, stack.getCount());
                stack.shrink(toTake);
                taken += toTake;
            }
        } else {
            for (int i = 0; i < inv.getContainerSize(); i++) {
                ItemStack stack = inv.getItem(i);
                if (isItemMatchingTarget(stack, q.target)) {
                    int toTake = Math.min(needed - taken, stack.getCount());
                    stack.shrink(toTake);
                    taken += toTake;
                    if (taken >= needed) break;
                }
            }
        }

        if (taken > 0) {
            int newProg = currentProg + taken;
            data.questProgress.set(questIndex, newProg);

            playSound(player, SoundEvents.EXPERIENCE_ORB_PICKUP, 0.5F, 1.0F);

            if (newProg >= q.requiredAmount) {
                completeQuest(player, data, q);
            }

            syncPlayerQuests(player, data);
        }
    }

    public static boolean isItemMatchingTarget(ItemStack stack, String target) {
        if (stack.isEmpty()) return false;

        String invId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();

        if (invId.equals(target) || target.equals("any")) return true;

        if (target.startsWith("r3ct_daily:")) {
            if (target.equals("r3ct_daily:mushrooms") && (invId.equals("minecraft:red_mushroom") || invId.equals("minecraft:brown_mushroom") || invId.equals("minecraft:shelf_mushroom"))) return true;
            if (target.equals("r3ct_daily:sniffer_seeds") && (invId.equals("minecraft:torchflower_seeds") || invId.equals("minecraft:pitcher_pod"))) return true;
            if (target.equals("r3ct_daily:flowers") && stack.is(BlockItemTags.FLOWERS.item())) return true;
            if (target.equals("r3ct_daily:leaves") && stack.is(ItemTags.LEAVES)) return true;
            if (target.equals("r3ct_daily:raw_fishes") && stack.is(ItemTags.FISHES)) return true;
            if (target.equals("r3ct_daily:eggs") && (invId.equals("minecraft:egg") || invId.equals("minecraft:brown_egg") || invId.equals("minecraft:blue_egg"))) return true;
            if (target.equals("r3ct_daily:froglights") && (invId.equals("minecraft:ochre_froglight") || invId.equals("minecraft:verdant_froglight") || invId.equals("minecraft:pearlescent_froglight"))) return true;

            if (target.equals("r3ct_daily:beds") && stack.is(ItemTags.BEDS)) return true;
            if (target.equals("r3ct_daily:wool") && stack.is(ItemTags.WOOL)) return true;
            if (target.equals("r3ct_daily:cushions") && stack.is(ItemTags.CUSHIONS)) return true;

            if (target.equals("r3ct_daily:oak_logs") && stack.is(ItemTags.OAK_LOGS)) return true;
            if (target.equals("r3ct_daily:birch_logs") && stack.is(ItemTags.BIRCH_LOGS)) return true;
            if (target.equals("r3ct_daily:spruce_logs") && stack.is(ItemTags.SPRUCE_LOGS)) return true;
            if (target.equals("r3ct_daily:jungle_logs") && stack.is(ItemTags.JUNGLE_LOGS)) return true;
            if (target.equals("r3ct_daily:acacia_logs") && stack.is(ItemTags.ACACIA_LOGS)) return true;
            if (target.equals("r3ct_daily:dark_oak_logs") && stack.is(ItemTags.DARK_OAK_LOGS)) return true;
            if (target.equals("r3ct_daily:mangrove_logs") && stack.is(ItemTags.MANGROVE_LOGS)) return true;
            if (target.equals("r3ct_daily:cherry_logs") && stack.is(ItemTags.CHERRY_LOGS)) return true;
            if (target.equals("r3ct_daily:pale_oak_logs") && stack.is(ItemTags.PALE_OAK_LOGS)) return true;
            if (target.equals("r3ct_daily:poplar_logs") && stack.is(ItemTags.POPLAR_LOGS)) return true;

            if (target.equals("r3ct_daily:coal_ores") && stack.is(ItemTags.COAL_ORES)) return true;
            if (target.equals("r3ct_daily:iron_ores") && stack.is(ItemTags.IRON_ORES)) return true;
            if (target.equals("r3ct_daily:gold_ores") && stack.is(ItemTags.GOLD_ORES)) return true;
            if (target.equals("r3ct_daily:copper_ores") && stack.is(ItemTags.COPPER_ORES)) return true;
            if (target.equals("r3ct_daily:diamond_ores") && stack.is(ItemTags.DIAMOND_ORES)) return true;
            if (target.equals("r3ct_daily:lapis_ores") && stack.is(ItemTags.LAPIS_ORES)) return true;
            if (target.equals("r3ct_daily:redstone_ores") && stack.is(ItemTags.REDSTONE_ORES)) return true;
            if (target.equals("r3ct_daily:nether_quartz_ores") && invId.equals("minecraft:nether_quartz_ore")) return true;

            if (target.equals("r3ct_daily:full_beehive") && (invId.equals("minecraft:beehive") || invId.equals("minecraft:bee_nest"))) {
                var beesData = stack.get(DataComponents.BEES);
                if (beesData != null && beesData.bees().size() >= 3) {
                    return true;
                }
            }
        }
        return false;
    }

    public static void claimQuestReward(ServerPlayer player, int index) {
        if (player.connection == null) return;

        MinecraftServer server = player.level().getServer();
        if (server == null) return;
        PlayerData data = ModState.getPlayerData(server, player.getUUID());

        if (index < 0 || index >= data.activeQuests.size()) return;
        if (data.questRewardsClaimed.get(index)) return;

        Quest q = getQuestById(data.activeQuests.get(index));
        if (q == null) return;

        if (data.questProgress.get(index) < q.requiredAmount) return;

        data.questRewardsClaimed.set(index, true);

        playSound(player, SoundEvents.PLAYER_LEVELUP, 1.0F, 1.0F);

        float xpMulti = (data.questStreak >= 7) ? DailyServerConfig.mechanics.quests.questStreakXpMultiplier : 1.0f;
        boolean hasStreakBonus = data.questStreak >= 7;

        int baseXp = (q.difficulty == 0) ? DailyServerConfig.mechanics.quests.xpPerQuestEasy :
                (q.difficulty == 1) ? DailyServerConfig.mechanics.quests.xpPerQuestMedium :
                        DailyServerConfig.mechanics.quests.xpPerQuestHard;

        int xpReward = (int)(baseXp * xpMulti);
        player.giveExperiencePoints(xpReward);
        if (q.difficulty == 2) {
            QuestManager.grantAdvancement(player, "r3ct_daily:quests/hard_work");
        }

        int amountGiven = q.rewardAmount;
        ItemStack rewardToGive;

        if (q.rawRewardId != null && (q.rawRewardId.startsWith("r3ct_daily:"))) {
            rewardToGive = RewardManager.getCustomReward(q.rawRewardId, amountGiven, server);
        } else {
            rewardToGive = q.getItemReward();
            rewardToGive.setCount(amountGiven);
        }

        giveOrDropSplit(player, rewardToGive, amountGiven);

        Component questNameComp = Component.translatable(q.name).withStyle(ChatFormatting.YELLOW);
        String multiVal = String.valueOf(DailyServerConfig.mechanics.quests.questStreakXpMultiplier).replace(".0", "");
        Component multiComp = hasStreakBonus ? Component.translatable("r3ct_daily.message.quests.streak_bonus", multiVal).withStyle(ChatFormatting.GOLD) : Component.empty();

        player.sendSystemMessage(Component.empty().append(getPrefix()).append(
                Component.translatable("r3ct_daily.message.quests.claimed_base", questNameComp, multiComp).withStyle(ChatFormatting.GREEN)
        ));

        if (xpReward > 0) {
            Component bulletComp = Component.literal("- ").withStyle(ChatFormatting.GREEN);
            Component xpComp = Component.literal(xpReward + " ").append(Component.translatable("r3ct_daily.unit.xp")).withStyle(ChatFormatting.YELLOW);
            player.sendSystemMessage(Component.empty().append(getPrefix()).append(bulletComp).append(xpComp));
        }

        if (!rewardToGive.isEmpty()) {
            Component amountComp = Component.literal(String.valueOf(amountGiven)).withStyle(ChatFormatting.AQUA);
            Component itemNameComp = rewardToGive.getHoverName().copy().withStyle(ChatFormatting.AQUA);

            player.sendSystemMessage(Component.empty().append(getPrefix()).append(
                    Component.translatable("r3ct_daily.message.quests.item_gained", amountComp, itemNameComp).withStyle(ChatFormatting.GREEN)
            ));
        }

        data.totalQuestPoints += q.points;
        data.dailyQuestsCompletedToday++;
        data.totalQuestsCompleted++;
        if (data.totalQuestsCompleted >= 100) {
            QuestManager.grantAdvancement(player, "r3ct_daily:quests/hundred_quests");
        }
        if (data.dailyQuestsCompletedToday == 3) giveDailyReward(player, data);

        if (data.dailyQuestsCompletedToday == 5) {
            QuestManager.grantAdvancement(player, "r3ct_daily:quests/perfect_day");
            data.perfectDaysCount++;

            if (data.perfectDaysCount >= DailyServerConfig.mechanics.streaks.perfectDaysForShield) {
                data.perfectDaysCount = 0;
                QuestManager.giveOrDrop(player, new ItemStack(ModItems.QUEST_SHIELD));
                player.sendSystemMessage(Component.empty().append(getPrefix()).append(
                        Component.translatable("r3ct_daily.message.quests.shield_item_received").withStyle(ChatFormatting.GREEN)
                ));
            } else {
                Component daysComp = Component.literal(String.valueOf(data.perfectDaysCount)).withStyle(ChatFormatting.AQUA);
                Component maxDaysComp = Component.literal(String.valueOf(DailyServerConfig.mechanics.streaks.perfectDaysForShield)).withStyle(ChatFormatting.AQUA);
                Component shieldComp = Component.translatable("item.r3ct_daily.quest_shield").withStyle(ChatFormatting.AQUA);

                player.sendSystemMessage(Component.empty().append(getPrefix()).append(
                        Component.translatable("r3ct_daily.message.quests.perfect_day", daysComp, maxDaysComp, shieldComp).withStyle(ChatFormatting.GREEN)
                ));
            }
        }
        QuestManager.grantAdvancement(player, "r3ct_daily:quests/first_quest");

        syncPlayerQuests(player, data);
    }

    public static void claimPointReward(ServerPlayer player, int threshold) {
        if (player.connection == null) return;
        if (threshold != 50 && threshold != 100 && threshold != 150 && threshold != 200) return;

        MinecraftServer server = player.level().getServer();
        if (server == null) return;
        PlayerData data = ModState.getPlayerData(server, player.getUUID());

        if (data.totalQuestPoints < threshold) return;
        if (data.claimedPointRewards.contains(threshold)) return;

        data.claimedPointRewards.add(threshold);

        playSound(player, SoundEvents.PLAYER_LEVELUP, 1.0F, 1.0F);

        if (threshold == 200) {
            QuestManager.grantAdvancement(player, "r3ct_daily:quests/points_hunter");
        }

        DailyServerConfig.ResolvedMilestone rm = resolvePointMilestone(player.getUUID(), data.pointCycle, threshold);
        ItemStack stack = createMilestoneRewardStack(rm, server);

        String colorStr = rm.getFormattedColor();
        ChatFormatting format = ChatFormatting.getByCode(colorStr.charAt(colorStr.length() - 1));
        if (format == null) format = ChatFormatting.WHITE;

        Component itemNameComp = stack.getHoverName().copy().withStyle(format);
        MutableComponent rewardText = Component.literal("(" + rm.amount() + "x ")
                .append(itemNameComp)
                .append(")")
                .withStyle(format);

        giveOrDropSplit(player, stack, rm.amount());

        Component thresholdComp = Component.literal(String.valueOf(threshold)).withStyle(ChatFormatting.LIGHT_PURPLE);
        player.sendSystemMessage(Component.empty().append(getPrefix()).append(
                Component.translatable("r3ct_daily.message.points.claim", thresholdComp, rewardText).withStyle(ChatFormatting.GREEN)
        ));

        if (data.claimedPointRewards.contains(50) && data.claimedPointRewards.contains(100) &&
                data.claimedPointRewards.contains(150) && data.claimedPointRewards.contains(200)) {

            data.totalQuestPoints = Math.max(0, data.totalQuestPoints - 200);
            data.claimedPointRewards.clear();
            data.pointCycle++;
            player.sendSystemMessage(Component.empty().append(getPrefix()).append(
                    Component.translatable("r3ct_daily.message.points.reset").withStyle(ChatFormatting.GRAY)
            ));
        }

        syncPlayerQuests(player, data);
    }

    private static void giveDailyReward(ServerPlayer player, PlayerData data) {
        float xpMulti = (data.questStreak >= 7) ? DailyServerConfig.mechanics.quests.questStreakXpMultiplier : 1.0f;
        boolean hasStreakBonus = data.questStreak >= 7;

        data.questStreak++;
        if (data.questStreak > data.maxQuestStreak) {
            data.maxQuestStreak = data.questStreak;
        }
        data.lastQuestStreakDate = getCurrentQuestDate().toString();

        playSound(player, SoundEvents.FIREWORK_ROCKET_TWINKLE, 1.0F, 1.2F);

        String multiVal = String.valueOf(DailyServerConfig.mechanics.quests.questStreakXpMultiplier).replace(".0", "");
        Component multiComp = hasStreakBonus ? Component.translatable("r3ct_daily.message.quests.streak_bonus", multiVal).withStyle(ChatFormatting.GOLD) : Component.empty();
        player.sendSystemMessage(Component.empty().append(getPrefix()).append(
                Component.translatable("r3ct_daily.message.quests.daily_reward", multiComp).withStyle(ChatFormatting.GREEN)
        ));

        int xp = (int)(DailyServerConfig.mechanics.quests.xpDailyReward * xpMulti);

        player.giveExperiencePoints(xp);

        Component bulletComp2 = Component.literal("- ").withStyle(ChatFormatting.GREEN);
        Component xpComp2 = Component.literal(xp + " ").append(Component.translatable("r3ct_daily.unit.xp")).withStyle(ChatFormatting.YELLOW);
        player.sendSystemMessage(Component.empty().append(getPrefix()).append(bulletComp2).append(xpComp2));

        if (DailyServerConfig.dailyQuestRewards.isEmpty()) return;

        Random rand = new Random();
        int totalWeight = 0;
        for (DailyServerConfig.RewardEntry entry : DailyServerConfig.dailyQuestRewards) totalWeight += entry.chance;

        DailyServerConfig.RewardEntry selectedEntry = DailyServerConfig.dailyQuestRewards.get(0);
        if (totalWeight > 0) {
            int roll = rand.nextInt(totalWeight);
            int cursor = 0;
            for (DailyServerConfig.RewardEntry entry : DailyServerConfig.dailyQuestRewards) {
                cursor += entry.chance;
                if (roll < cursor) { selectedEntry = entry; break; }
            }
        }

        String parsedItem = selectedEntry.item != null ? selectedEntry.item.toLowerCase(Locale.ROOT) : "minecraft:paper";
        var itemOpt = BuiltInRegistries.ITEM.getOptional(Identifier.parse(parsedItem));
        Item item = itemOpt.orElse(Items.PAPER);

        int baseAmount = selectedEntry.minAmount + rand.nextInt(Math.max(1, selectedEntry.maxAmount - selectedEntry.minAmount + 1));
        int finalAmount = baseAmount;
        ItemStack reward = new ItemStack(item, finalAmount);

        if (itemOpt.isEmpty()) {
            reward.set(DataComponents.CUSTOM_NAME, Component.literal("Report this to admin!"));
        }

        if (item == Items.DIAMOND) {
            QuestManager.grantAdvancement(player, "r3ct_daily:quests/lucky_drop");
        }
        if (data.questStreak == 7) {
            QuestManager.grantAdvancement(player, "r3ct_daily:quests/week_streak");
        }

        Component amountComp = Component.literal(String.valueOf(finalAmount)).withStyle(ChatFormatting.AQUA);
        Component itemNameComp = reward.getHoverName().copy().withStyle(ChatFormatting.AQUA);

        QuestManager.giveOrDrop(player, reward);

        player.sendSystemMessage(Component.empty().append(getPrefix()).append(
                Component.translatable("r3ct_daily.message.quests.item_gained", amountComp, itemNameComp).withStyle(ChatFormatting.GREEN)
        ));
    }

    private static boolean hasQuestTypeActive(ServerPlayer player, String type) {
        MinecraftServer server = player.level().getServer();
        if (server == null) return false;

        PlayerData data = ModState.getPlayerData(server, player.getUUID());
        for (String qId : data.activeQuests) {
            Quest q = getQuestById(qId);
            if (q != null && q.actionType.equals(type)) return true;
        }
        return false;
    }

    public static void giveOrDrop(ServerPlayer player, ItemStack stack) {
        player.getInventory().add(stack);
        if (!stack.isEmpty()) {
            player.drop(stack, false, Prediction.PREDICTED);
        }
    }

    public static void giveOrDropSplit(ServerPlayer player, ItemStack templateStack, int totalAmount) {
        if (templateStack.isEmpty() || totalAmount <= 0) return;
        int maxStack = Math.max(1, templateStack.getMaxStackSize());
        int remaining = totalAmount;
        while (remaining > 0) {
            int size = Math.min(remaining, maxStack);
            ItemStack split = templateStack.copy();
            split.setCount(size);
            giveOrDrop(player, split);
            remaining -= size;
        }
    }

    public static DailyServerConfig.ResolvedMilestone resolvePointMilestone(UUID playerUuid, int pointCycle, int threshold) {
        return resolveMilestone(playerUuid, DailyServerConfig.milestones.getPool(threshold), pointCycle, threshold, false);
    }

    public static DailyServerConfig.ResolvedMilestone resolveBonusMilestone(UUID playerUuid, int bonusCycle, int bonusDay) {
        return resolveMilestone(playerUuid, DailyServerConfig.bonuses.getPool(bonusDay), bonusCycle, bonusDay, true);
    }

    private static DailyServerConfig.ResolvedMilestone resolveMilestone(
            UUID playerUuid,
            List<DailyServerConfig.MilestoneReward> pool,
            int cycleZeroBased,
            int thresholdId,
            boolean isBonus
    ) {
        if (pool == null || pool.isEmpty()) {
            return new DailyServerConfig.ResolvedMilestone("minecraft:paper", 1, "&f");
        }

        String previousItem = null;
        DailyServerConfig.MilestoneReward chosen = pool.get(0);
        int chosenAmount = 1;

        int safeCycle = Math.max(0, cycleZeroBased);
        for (int c = 0; c <= safeCycle; c++) {
            int displayCycle = c + 1;
            List<DailyServerConfig.MilestoneReward> eligible = getEligibleMilestones(pool, displayCycle);

            List<DailyServerConfig.MilestoneReward> candidates = eligible;
            if (previousItem != null && eligible.size() > 1) {
                final String prev = previousItem;
                List<DailyServerConfig.MilestoneReward> nonDupes = eligible.stream()
                        .filter(m -> !m.item.equalsIgnoreCase(prev))
                        .toList();
                if (!nonDupes.isEmpty()) {
                    candidates = nonDupes;
                }
            }

            long seed = computeMilestoneSeed(playerUuid, c, thresholdId, isBonus);
            Random rand = new Random(seed);

            chosen = pickWeightedMilestone(candidates, rand);
            int min = Math.max(1, chosen.minAmount);
            int max = Math.max(min, chosen.maxAmount);
            chosenAmount = min + rand.nextInt(max - min + 1);
            previousItem = chosen.item;
        }

        return new DailyServerConfig.ResolvedMilestone(chosen.item, chosenAmount, chosen.color);
    }

    private static List<DailyServerConfig.MilestoneReward> getEligibleMilestones(List<DailyServerConfig.MilestoneReward> pool, int displayCycle) {
        List<DailyServerConfig.MilestoneReward> exact = pool.stream()
                .filter(m -> displayCycle >= m.minCycle && (m.maxCycle == -1 || displayCycle <= m.maxCycle))
                .toList();
        if (!exact.isEmpty()) return exact;

        List<DailyServerConfig.MilestoneReward> minOnly = pool.stream()
                .filter(m -> displayCycle >= m.minCycle)
                .toList();
        if (!minOnly.isEmpty()) return minOnly;

        return pool;
    }

    private static DailyServerConfig.MilestoneReward pickWeightedMilestone(List<DailyServerConfig.MilestoneReward> candidates, Random rand) {
        int totalWeight = 0;
        for (DailyServerConfig.MilestoneReward entry : candidates) {
            totalWeight += Math.max(1, entry.chance);
        }
        if (totalWeight <= 0) return candidates.get(rand.nextInt(candidates.size()));

        int roll = rand.nextInt(totalWeight);
        int cursor = 0;
        for (DailyServerConfig.MilestoneReward entry : candidates) {
            cursor += Math.max(1, entry.chance);
            if (roll < cursor) return entry;
        }
        return candidates.get(0);
    }

    private static long computeMilestoneSeed(UUID playerUuid, int cycle, int thresholdId, boolean isBonus) {
        long mostSig = playerUuid != null ? playerUuid.getMostSignificantBits() : 0L;
        long leastSig = playerUuid != null ? playerUuid.getLeastSignificantBits() : 0L;
        long salt = ((long) cycle * 0x9E3779B97F4A7C15L)
                ^ ((long) thresholdId * 0xBF58476D1CE4E5B9L)
                ^ (isBonus ? 0x94D049BB133111EBL : 0x517CC1B727220A95L);
        long seed = mostSig ^ leastSig ^ salt;
        seed = (seed ^ (seed >>> 30)) * 0xBF58476D1CE4E5B9L;
        seed = (seed ^ (seed >>> 27)) * 0x94D049BB133111EBL;
        return seed ^ (seed >>> 31);
    }

    public static ItemStack getMilestoneDisplayStack(DailyServerConfig.ResolvedMilestone rm) {
        String parsedItem = rm.item() != null ? rm.item().toLowerCase(Locale.ROOT) : "minecraft:paper";

        if (parsedItem.startsWith("r3ct_daily:")) {
            ItemStack specialStack = new ItemStack(Items.NETHER_STAR, Math.min(rm.amount(), 64));
            specialStack.set(DataComponents.CUSTOM_NAME, Component.translatable("r3ct_daily.item.special_reward"));
            return specialStack;
        }

        var itemOpt = BuiltInRegistries.ITEM.getOptional(Identifier.parse(parsedItem));
        Item item = itemOpt.orElse(Items.PAPER);

        ItemStack stack = new ItemStack(item);
        stack.setCount(Math.min(rm.amount(), stack.getMaxStackSize()));

        if (itemOpt.isEmpty()) {
            stack.set(DataComponents.CUSTOM_NAME, Component.literal("Report this to admin!"));
        }
        return stack;
    }

    public static ItemStack createMilestoneRewardStack(DailyServerConfig.ResolvedMilestone rm, MinecraftServer server) {
        String parsedItem = rm.item() != null ? rm.item().toLowerCase(Locale.ROOT) : "minecraft:paper";
        if (parsedItem.startsWith("r3ct_daily:")) {
            return RewardManager.getCustomReward(parsedItem, 1, server);
        }

        var itemOpt = BuiltInRegistries.ITEM.getOptional(Identifier.parse(parsedItem));
        Item item = itemOpt.orElse(Items.PAPER);

        ItemStack stack = new ItemStack(item, 1);
        if (itemOpt.isEmpty()) {
            stack.set(DataComponents.CUSTOM_NAME, Component.literal("Report this to admin!"));
        }
        return stack;
    }

    public static void grantAdvancement(ServerPlayer player, String advancementId) {
        MinecraftServer server = player.level().getServer();
        if (server == null) return;

        var advancementHolder = server.getAdvancements().get(Identifier.parse(advancementId));
        if (advancementHolder != null) {
            var progress = player.getAdvancements().getOrStartProgress(advancementHolder);
            if (!progress.isDone()) {
                for (String criterion : progress.getRemainingCriteria()) {
                    player.getAdvancements().award(advancementHolder, criterion);
                }
            }
        }
    }

    public static void rerollQuest(ServerPlayer player, int index) {
        if (player.connection == null) return;

        MinecraftServer server = player.level().getServer();
        if (server == null) return;
        PlayerData data = ModState.getPlayerData(server, player.getUUID());

        if (!DailyServerConfig.mechanics.quests.enableQuestRerolling) {
            player.sendSystemMessage(Component.empty().append(getPrefix()).append(
                    Component.translatable("r3ct_daily.message.reroll.disabled").withStyle(ChatFormatting.RED)
            ));
            return;
        }

        if (index < 0 || index >= data.activeQuests.size()) return;
        if (data.questRewardsClaimed.get(index) || data.questProgress.get(index) >= getQuestById(data.activeQuests.get(index)).requiredAmount) {
            player.sendSystemMessage(Component.empty().append(getPrefix()).append(
                    Component.translatable("r3ct_daily.message.reroll.already_completed").withStyle(ChatFormatting.GREEN)
            ));
            return;
        }

        String oldQuestId = data.activeQuests.get(index);
        Quest oldQuest = getQuestById(oldQuestId);
        if (oldQuest == null) return;

        int cost = (oldQuest.difficulty == 0) ? DailyServerConfig.mechanics.quests.rerollCostEasy :
                (oldQuest.difficulty == 1) ? DailyServerConfig.mechanics.quests.rerollCostMedium :
                        DailyServerConfig.mechanics.quests.rerollCostHard;

        Component costComp = Component.literal(String.valueOf(cost)).withStyle(ChatFormatting.RED);
        Component pointsComp = Component.literal(String.valueOf(data.totalQuestPoints)).withStyle(ChatFormatting.LIGHT_PURPLE);

        if (data.totalQuestPoints < cost) {
            playSound(player, SoundEvents.NOTE_BLOCK_BASS.value(), 1.0F, 1.0F);
            player.sendSystemMessage(Component.empty().append(getPrefix()).append(
                    Component.translatable("r3ct_daily.message.reroll.not_enough_points", costComp, pointsComp).withStyle(ChatFormatting.GREEN)
            ));
            return;
        }

        List<Quest> pool;
        if (oldQuest.difficulty == 0) pool = EASY_QUESTS;
        else if (oldQuest.difficulty == 1) pool = MEDIUM_QUESTS;
        else pool = HARD_QUESTS;

        List<Quest> available = filterByDimension(pool, data.unlockedDimensions);

        List<Quest> candidates = available.stream()
                .filter(q -> !data.activeQuests.contains(q.id))
                .toList();

        if (candidates.isEmpty()) {
            player.sendSystemMessage(Component.empty().append(getPrefix()).append(
                    Component.translatable("r3ct_daily.message.reroll.no_quests_available").withStyle(ChatFormatting.GREEN)
            ));
            return;
        }

        data.totalQuestPoints -= cost;

        Random random = new Random();
        Quest newQuest = candidates.get(random.nextInt(candidates.size()));

        data.activeQuests.set(index, newQuest.id);
        data.questProgress.set(index, 0);
        data.questRewardsClaimed.set(index, false);

        playSound(player, SoundEvents.UI_BUTTON_CLICK.value(), 1.0F, 1.0F);

        player.sendSystemMessage(Component.empty().append(getPrefix()).append(
                Component.translatable("r3ct_daily.message.reroll.success", costComp, pointsComp).withStyle(ChatFormatting.GREEN)
        ));

        syncPlayerQuests(player, data);
    }

    public static boolean forceCompleteQuest(ServerPlayer player, int index, boolean skipSync) {
        if (player.connection == null) return false;

        MinecraftServer server = player.level().getServer();
        if (server == null) return false;
        PlayerData data = ModState.getPlayerData(server, player.getUUID());

        if (index < 0 || index >= data.activeQuests.size()) return false;

        Quest q = getQuestById(data.activeQuests.get(index));
        if (q == null) return false;

        int oldProg = data.questProgress.get(index);
        if (oldProg < q.requiredAmount) {
            data.questProgress.set(index, q.requiredAmount);
            completeQuest(player, data, q);

            if (!skipSync) {
                syncPlayerQuests(player, data);
            }
            return true;
        }
        return false;
    }

    public static LocalDate getCurrentQuestDate() {
        return LocalDateTime.now()
                .minusHours(DailyServerConfig.mechanics.technical.questRefreshHour)
                .toLocalDate();
    }

    public static void refreshPlayerDailyData(ServerPlayer player, MinecraftServer server, LocalDate today, PlayerData data) {
        if (player.connection == null) return;

        String todayStr = today.toString();
        LocalDate yesterday = today.minusDays(1);
        List<Component> freezeMessages = new ArrayList<>();

        if (!todayStr.equals(data.lastRewardDate)) {
            if (!data.lastRewardStreakDate.equals(yesterday.toString()) && !data.lastRewardStreakDate.equals(todayStr)) {
                if (data.lastRewardStreakDate != null && !data.lastRewardStreakDate.isEmpty()) {
                    long days = ChronoUnit.DAYS.between(LocalDate.parse(data.lastRewardStreakDate), today);
                    long missed = days - 1;

                    if (data.availableRewardShields >= missed) {
                        data.availableRewardShields -= (int) missed;
                        data.lastRewardStreakDate = yesterday.toString();
                        Component missedRewardComp = Component.literal(String.valueOf(missed)).withStyle(ChatFormatting.AQUA);
                        freezeMessages.add(Component.empty().append(getPrefix()).append(
                                Component.translatable("r3ct_daily.message.rewards.freeze_used", missedRewardComp).withStyle(ChatFormatting.GREEN)
                        ));
                        QuestManager.grantAdvancement(player, "r3ct_daily:rewards/safe_player");
                    } else {
                        data.rewardStreak = 0;
                        data.availableRewardShields = 0;
                        data.absoluteRewardStreak = 0;
                        freezeMessages.add(Component.empty().append(getPrefix()).append(
                                Component.translatable("r3ct_daily.message.rewards.streak_reset").withStyle(ChatFormatting.RED)
                        ));
                    }
                }
            }
        }

        if (data.lastQuestStreakDate != null && !data.lastQuestStreakDate.isEmpty() && !data.lastQuestStreakDate.equals(yesterday.toString()) && !data.lastQuestStreakDate.equals(todayStr)) {
            LocalDate lastStreak = LocalDate.parse(data.lastQuestStreakDate);
            long daysBetween = ChronoUnit.DAYS.between(lastStreak, today);
            long missedDays = daysBetween - 1;

            if (data.availableQuestShields >= missedDays) {
                data.availableQuestShields -= (int) missedDays;
                data.lastQuestStreakDate = yesterday.toString();
                Component missedComp = Component.literal(String.valueOf(missedDays)).withStyle(ChatFormatting.AQUA);
                freezeMessages.add(Component.empty().append(getPrefix()).append(
                        Component.translatable("r3ct_daily.message.quests.freeze_used", missedComp).withStyle(ChatFormatting.GREEN)
                ));
                QuestManager.grantAdvancement(player, "r3ct_daily:quests/time_lord");
            } else {
                data.questStreak = 0;
                data.availableQuestShields = 0;
                freezeMessages.add(Component.empty().append(getPrefix()).append(
                        Component.translatable("r3ct_daily.message.quests.streak_reset").withStyle(ChatFormatting.RED)
                ));
            }
        }

        data.lastQuestDate = todayStr;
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

        syncPlayerQuests(player, data);

        Component clickHereRewardsComp = Component.translatable("r3ct_daily.message.click_here")
                .withStyle(ChatFormatting.YELLOW, ChatFormatting.BOLD)
                .withStyle(style -> style
                        .withClickEvent(new ClickEvent.RunCommand("/daily rewards"))
                        .withHoverEvent(new HoverEvent.ShowText(Component.translatable("r3ct_daily.message.rewards.open_menu"))));

        player.sendSystemMessage(Component.empty().append(getPrefix()).append(
                Component.translatable("r3ct_daily.message.rewards.new_reward").withStyle(ChatFormatting.GREEN)
        ).append(clickHereRewardsComp));

        Component clickHereQuestsComp = Component.translatable("r3ct_daily.message.click_here")
                .withStyle(ChatFormatting.YELLOW, ChatFormatting.BOLD)
                .withStyle(style -> style
                        .withClickEvent(new ClickEvent.RunCommand("/daily quests"))
                        .withHoverEvent(new HoverEvent.ShowText(Component.translatable("r3ct_daily.message.quests.open_menu"))));

        player.sendSystemMessage(Component.empty().append(getPrefix()).append(
                Component.translatable("r3ct_daily.message.quests.new_quests").withStyle(ChatFormatting.GREEN)
        ).append(clickHereQuestsComp));

        for (Component msg : freezeMessages) player.sendSystemMessage(msg);
    }

    public static void resetQuestProgress(ServerPlayer player, String actionType) {
        if (player.connection == null) return;

        MinecraftServer server = player.level().getServer();
        if (server == null) return;
        PlayerData data = ModState.getPlayerData(server, player.getUUID());
        boolean needsSync = false;

        for (int i = 0; i < data.activeQuests.size(); i++) {
            Quest q = getQuestById(data.activeQuests.get(i));
            if (q != null && q.actionType.equals(actionType)) {
                int oldProg = data.questProgress.get(i);

                if (oldProg < q.requiredAmount && oldProg > 0) {
                    data.questProgress.set(i, 0);
                    needsSync = true;
                }
            }
        }

        if (needsSync) {
            syncPlayerQuests(player, data);
        }
    }

    public static void playSound(ServerPlayer player, SoundEvent sound, float volume, float pitch) {
        if (player.connection == null) return;

        player.connection.send(new ClientboundSoundPacket(
                BuiltInRegistries.SOUND_EVENT.wrapAsHolder(sound),
                SoundSource.PLAYERS,
                player.getX(), player.getY(), player.getZ(),
                volume, pitch, player.getRandom().nextLong()
        ));
    }

    public static void syncPlayerQuests(ServerPlayer player, PlayerData data) {
        if (player.connection == null) return;

        MinecraftServer server = player.level().getServer();
        if (server != null) {
            server.getLevel(Level.OVERWORLD).getDataStorage().computeIfAbsent(ModState.TYPE).setDirty();
        }
        Services.PLATFORM.sendToPlayer(player, new SyncQuestsPayload(
                data.questStreak, data.totalQuestPoints, data.dailyQuestsCompletedToday,
                data.activeQuests, data.questProgress, data.rewardStreak,
                data.perfectDaysCount, data.availableQuestShields, data.availableRewardShields,
                data.questRewardsClaimed, data.claimedPointRewards, data.pointCycle
        ));
    }
}