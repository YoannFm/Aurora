package gg.auroramc.aurora.internal.user;

import fr.novadev.novaprofil.api.ProfileAPI;
import fr.novadev.novaprofil.api.ProfileEvent;
import gg.auroramc.aurora.Aurora;
import gg.auroramc.aurora.api.events.user.AuroraUserLoadedEvent;
import gg.auroramc.aurora.api.events.user.AuroraUserUnloadedEvent;
import gg.auroramc.aurora.api.message.Text;
import gg.auroramc.aurora.api.user.AuroraUser;
import gg.auroramc.aurora.api.user.UserDataHolder;
import org.bukkit.Bukkit;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

import java.util.HashSet;
import java.util.UUID;

/**
 * Every NovaProfil profile has its own data. A player still has one user, which always has the data of the profile
 * they played last: it's switched (see {@link UserProfilesHolder}) when another one is loaded, like after a purge.
 */
public final class NovaProfiles implements Listener {
    private final UserState state;
    private final UserEvents events;
    private final ProfileAPI api;

    private NovaProfiles(UserState state, UserEvents events, ProfileAPI api) {
        this.state = state;
        this.events = events;
        this.api = api;
    }

    // Null if NovaProfil can't reach its database, it refuses all players then
    public static NovaProfiles hook(UserState state, UserEvents events) {
        var api = Bukkit.getServicesManager().load(ProfileAPI.class);
        if (api == null) {
            Aurora.logger().severe("NovaProfil didn't start, see its errors. Player data isn't separated by profile until the next restart!");
            return null;
        }
        var profiles = new NovaProfiles(state, events, api);
        Bukkit.getPluginManager().registerEvents(profiles, Aurora.getInstance());
        Aurora.logger().info("Hooked into NovaProfil, every profile has its own data.");
        return profiles;
    }

    // Before every other listener, they may ask for the data of the new profile
    @EventHandler(priority = EventPriority.LOWEST)
    public void onProfileLoad(ProfileEvent event) {
        if (event.getType() != ProfileEvent.Type.LOAD) return;
        var uuid = event.getProfile().getAccount();
        synchronized (state.playerLock(uuid)) {
            var user = state.cache.getIfPresent(uuid);
            // Still loading, see Sessions#onLoaded
            if (user == null || !user.isLoaded()) return;
            var switched = switchTo(user, event.getProfile().getId());
            if (switched == user) return;
            state.cache.put(uuid, switched);
            events.callEvents(uuid, new AuroraUserUnloadedEvent(user), new AuroraUserLoadedEvent(switched));
        }
    }

    /**
     * Call with the player's lock held.
     *
     * @return the user with the data of the profile they play, a new one if it had another one's
     */
    AuroraUser switchToPlayed(AuroraUser user) {
        var profile = api.getActiveProfile(user.getUniqueId());
        return profile != null ? switchTo(user, profile.getId()) : user;
    }

    private AuroraUser switchTo(AuroraUser user, UUID profile) {
        var uuid = user.getUniqueId();
        var holder = user.getData(UserProfilesHolder.class);
        var active = holder.getActive();
        if (active == null) {
            // Data from before profiles belongs to the first profile of old players, it has their uuid
            active = api.getProfile(uuid) != null ? uuid : profile;
            holder.setActive(active);
        }
        if (active.equals(profile)) return user;

        // Nothing still holding this one can change or save it from now on
        user.setLoaded(false);
        try {
            var shared = new HashSet<>(Aurora.getLibConfig().getNovaprofil().getSharedData());
            user.getDataHolders().stream().filter(UserDataHolder::isProfileAware).forEach(data -> shared.add(data.getId().toString()));

            var switched = new AuroraUser(uuid, true);
            switched.initData(UserProfilesHolder.switchProfile(getAllData(user), active, profile, shared::contains, this::isKept), state.dataHolders);
            switched.getDataHolders().forEach(data -> data.setDirty(true));
            switched.getLeaderboardEntries().putAll(user.getLeaderboardEntries());
            return switched;
        } catch (Exception e) {
            user.setLoaded(true);
            Aurora.logger().severe("Failed to switch the data of " + uuid + " to their profile " + profile + ", kicking them so nothing gets mixed up. Error: " + e);
            var player = state.online.get(uuid);
            if (player != null) {
                player.getScheduler().run(Aurora.getInstance(),
                        (task) -> player.kick(Text.component(Aurora.getMsg(player).getKickedByFailedLoad())), null);
            }
            return user;
        }
    }

    private boolean isKept(UUID profileId) {
        if (!Aurora.getLibConfig().getNovaprofil().getDeleteDataWithProfile()) return true;
        var profile = api.getProfile(profileId);
        return profile == null || profile.isUsable();
    }

    private static YamlConfiguration getAllData(AuroraUser user) throws InvalidConfigurationException {
        synchronized (user.getSerializeLock()) {
            var data = new YamlConfiguration();
            // Also has the data of plugins that aren't installed right now. New users of a MySQL storage have none.
            if (user.getConfiguration() != null) data.loadFromString(user.getConfiguration().saveToString());
            for (var holder : user.getDataHolders()) {
                var id = holder.getId().toString();
                var section = data.getConfigurationSection(id);
                holder.serializeInto(section != null ? section : data.createSection(id));
            }
            return data;
        }
    }
}
