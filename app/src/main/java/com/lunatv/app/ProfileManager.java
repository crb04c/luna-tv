package com.lunatv.app;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.webkit.Profile;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Manages persisted household profile metadata for isolated WebView sessions.
 *
 * Profile IDs map directly to {@code androidx.webkit.Profile} names. The seeded
 * default profile uses {@link Profile#DEFAULT_PROFILE_NAME} so existing Amazon
 * cookies survive upgrades without forcing a re-login.
 */
class ProfileManager {

    static final String PREFS_NAME = "luna_profiles";
    private static final String KEY_PROFILES_JSON = "profiles_json";
    private static final String KEY_ACTIVE_PROFILE_ID = "active_profile_id";
    private static final String KEY_ASK_ON_LAUNCH = "ask_profile_on_launch";
    private static final String KEY_OUTDATED_NOTICE_SHOWN = "webview_outdated_notice_shown";

    private static final String DEFAULT_PROFILE_LABEL = "Default";
    static final String[] AVATAR_PALETTE = {
            "#6C3FC5", // Luna purple
            "#00A8E8", // Cyan blue
            "#E63946", // Coral red
            "#2A9D8F", // Teal green
            "#F4A261", // Warm amber
            "#9B5DE5", // Violet
            "#F15BB5", // Magenta
            "#43AA8B", // Sage green
    };

    static final class ProfileEntry {
        final String id;
        String label;
        String avatarColor;
        long lastUsedAt;

        ProfileEntry(String id, String label, String avatarColor, long lastUsedAt) {
            this.id = id;
            this.label = label;
            this.avatarColor = avatarColor;
            this.lastUsedAt = lastUsedAt;
        }

        boolean isDefault() {
            return Profile.DEFAULT_PROFILE_NAME.equals(id);
        }

        String initial() {
            if (label == null || label.trim().isEmpty()) {
                return "?";
            }
            return label.trim().substring(0, 1).toUpperCase();
        }
    }

    private final SharedPreferences prefs;
    private final List<ProfileEntry> profiles = new ArrayList<>();
    private String activeProfileId;

    ProfileManager(Context context) {
        this.prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        loadAndMigrate();
    }

    private void loadAndMigrate() {
        profiles.clear();
        String json = prefs.getString(KEY_PROFILES_JSON, null);
        if (json != null && !json.isEmpty()) {
            try {
                JSONArray array = new JSONArray(json);
                for (int i = 0; i < array.length(); i++) {
                    JSONObject obj = array.optJSONObject(i);
                    if (obj == null) continue;
                    String id = obj.optString("id", "");
                    String label = obj.optString("label", "");
                    String color = obj.optString("avatarColor", AVATAR_PALETTE[0]);
                    long lastUsed = obj.optLong("lastUsedAt", 0L);
                    if (!id.isEmpty()) {
                        profiles.add(new ProfileEntry(
                                id,
                                label.isEmpty() ? DEFAULT_PROFILE_LABEL : label,
                                color,
                                lastUsed));
                    }
                }
            } catch (JSONException ignored) {
                // Corrupted JSON falls through to default profile seeding below.
            }
        }

        boolean changed = false;
        if (findById(Profile.DEFAULT_PROFILE_NAME) == null) {
            profiles.add(0, new ProfileEntry(
                    Profile.DEFAULT_PROFILE_NAME,
                    DEFAULT_PROFILE_LABEL,
                    AVATAR_PALETTE[0],
                    System.currentTimeMillis()));
            changed = true;
        }

        activeProfileId = prefs.getString(KEY_ACTIVE_PROFILE_ID, Profile.DEFAULT_PROFILE_NAME);
        if (findById(activeProfileId) == null) {
            activeProfileId = Profile.DEFAULT_PROFILE_NAME;
            changed = true;
        }

        if (changed || json == null) {
            save();
        }
    }

    private void save() {
        JSONArray array = new JSONArray();
        for (ProfileEntry entry : profiles) {
            JSONObject obj = new JSONObject();
            try {
                obj.put("id", entry.id);
                obj.put("label", entry.label);
                obj.put("avatarColor", entry.avatarColor);
                obj.put("lastUsedAt", entry.lastUsedAt);
                array.put(obj);
            } catch (JSONException ignored) {
            }
        }
        prefs.edit()
                .putString(KEY_PROFILES_JSON, array.toString())
                .putString(KEY_ACTIVE_PROFILE_ID, activeProfileId)
                .apply();
    }

    @NonNull
    List<ProfileEntry> getProfiles() {
        return Collections.unmodifiableList(new ArrayList<>(profiles));
    }

    @NonNull
    ProfileEntry getActiveProfile() {
        ProfileEntry entry = findById(activeProfileId);
        if (entry != null) {
            return entry;
        }
        ProfileEntry def = findById(Profile.DEFAULT_PROFILE_NAME);
        if (def != null) {
            activeProfileId = def.id;
            save();
            return def;
        }
        // Should never happen because loadAndMigrate guarantees Default exists.
        ProfileEntry fallback = new ProfileEntry(
                Profile.DEFAULT_PROFILE_NAME,
                DEFAULT_PROFILE_LABEL,
                AVATAR_PALETTE[0],
                System.currentTimeMillis());
        profiles.add(0, fallback);
        activeProfileId = fallback.id;
        save();
        return fallback;
    }

    ProfileEntry findById(String id) {
        if (id == null) return null;
        for (ProfileEntry entry : profiles) {
            if (entry.id.equals(id)) {
                return entry;
            }
        }
        return null;
    }

    void setActiveProfile(String id) {
        ProfileEntry entry = findById(id);
        if (entry == null) return;
        activeProfileId = entry.id;
        entry.lastUsedAt = System.currentTimeMillis();
        save();
    }

    @NonNull
    ProfileEntry createProfile(String rawLabel) {
        return createProfile(rawLabel, null);
    }

    @NonNull
    ProfileEntry createProfile(String rawLabel, String chosenColor) {
        String label = (rawLabel == null || rawLabel.trim().isEmpty())
                ? "Profile " + (profiles.size() + 1)
                : rawLabel.trim();
        String id = UUID.randomUUID().toString();
        String color = (chosenColor != null && !chosenColor.isEmpty())
                ? chosenColor
                : pickNextColor();
        ProfileEntry entry = new ProfileEntry(id, label, color, System.currentTimeMillis());
        profiles.add(entry);
        save();
        return entry;
    }

    boolean updateProfileColor(String id, String hexColor) {
        if (hexColor == null || hexColor.isEmpty()) return false;
        ProfileEntry entry = findById(id);
        if (entry == null) return false;
        entry.avatarColor = hexColor;
        save();
        return true;
    }

    boolean renameProfile(String id, String rawLabel) {
        if (rawLabel == null || rawLabel.trim().isEmpty()) return false;
        ProfileEntry entry = findById(id);
        if (entry == null) return false;
        entry.label = rawLabel.trim();
        save();
        return true;
    }

    /**
     * Deletes a non-default profile from persisted metadata.
     *
     * @return true if removed, false if the profile was missing or is Default.
     */
    boolean deleteProfile(String id) {
        if (id == null || Profile.DEFAULT_PROFILE_NAME.equals(id)) {
            return false;
        }
        ProfileEntry entry = findById(id);
        if (entry == null) {
            return false;
        }
        profiles.remove(entry);
        if (id.equals(activeProfileId)) {
            activeProfileId = Profile.DEFAULT_PROFILE_NAME;
        }
        save();
        return true;
    }

    boolean isAskProfileOnLaunch() {
        return prefs.getBoolean(KEY_ASK_ON_LAUNCH, true);
    }

    void setAskProfileOnLaunch(boolean ask) {
        prefs.edit().putBoolean(KEY_ASK_ON_LAUNCH, ask).apply();
    }

    boolean shouldShowPickerOnLaunch() {
        return isAskProfileOnLaunch();
    }

    boolean hasShownOutdatedNotice() {
        return prefs.getBoolean(KEY_OUTDATED_NOTICE_SHOWN, false);
    }

    void markOutdatedNoticeShown() {
        prefs.edit().putBoolean(KEY_OUTDATED_NOTICE_SHOWN, true).apply();
    }

    String suggestNextColor() {
        return pickNextColor();
    }

    private String pickNextColor() {
        Set<String> used = new HashSet<>();
        for (ProfileEntry entry : profiles) {
            used.add(entry.avatarColor);
        }
        for (String color : AVATAR_PALETTE) {
            if (!used.contains(color)) {
                return color;
            }
        }
        return AVATAR_PALETTE[profiles.size() % AVATAR_PALETTE.length];
    }
}

