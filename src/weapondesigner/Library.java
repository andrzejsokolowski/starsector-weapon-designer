package weapondesigner;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.json.JSONArray;
import org.json.JSONObject;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.loading.WeaponSpecAPI;

/**
 * Designs shared by every save (1.4.0, WD-19). Players asked for designs made in one campaign to
 * exist in the others, the way Rule Book - Renewed presets and StarterPack templates do: one file
 * in saves/common, the only folder mods may write to, which every save reads.
 *
 * Every design saved in any campaign goes in, keyed by {@link Design#uid}; designs in saves from
 * before 1.4.0 join the first time that save is loaded. The library keeps the last saved version of
 * each design, without its weapon id: each campaign still puts a design on one of its own blank
 * weapons ({@link Kind#RESERVE} per projectile type), so the library itself has no limit. The
 * designer lists the library's designs a campaign does not have, and newer versions of the ones it
 * has; nothing comes in without the player asking. "Remove from library" puts the uid on the removed
 * list, so loading a save that still has the design does not bring it back; saving that design
 * again does.
 *
 * The JSON work is plain functions on the file's root object, so the checks run them without the game.
 */
public final class Library {
    /** Under saves/common; the game adds ".data" to the name on disk. */
    public static final String FILE = "weapon_designer_library.json";
    private static final int FORMAT = 1;
    private static final String DESIGNS = "designs", REMOVED = "removed", FROM = "from";

    private Library() {
    }

    // ---- The file's contents, without the game. ----

    /** The library in a file's text; an empty library for no text or text that cannot be read. */
    public static JSONObject parse(String text) {
        JSONObject root = null;
        if (text != null && !text.trim().isEmpty()) {
            try {
                root = new JSONObject(text);
            } catch (Throwable e) {
                root = null;
            }
        }
        if (root == null) root = new JSONObject();
        try {
            root.put("version", FORMAT);
            if (root.optJSONArray(DESIGNS) == null) root.put(DESIGNS, new JSONArray());
            if (root.optJSONArray(REMOVED) == null) root.put(REMOVED, new JSONArray());
        } catch (Throwable e) {
            // Plain string keys cannot fail.
        }
        return root;
    }

    /** Every design in the library, in the order they first came in, with no weapon id. */
    public static List<Design> designs(JSONObject root) {
        List<Design> out = new ArrayList<>();
        JSONArray list = root.optJSONArray(DESIGNS);
        if (list == null) return out;
        for (int i = 0; i < list.length(); i++) {
            JSONObject json = list.optJSONObject(i);
            if (json == null) continue;
            try {
                Design d = Design.fromJson(json);
                if (d.uid == null) continue;
                d.weaponId = null;
                out.add(d);
            } catch (Throwable e) {
                // A design this version cannot read is skipped; it stays in the file.
            }
        }
        return out;
    }

    /** Who saved the library's version of this design last (the player's name in that save), or "". */
    public static String from(JSONObject root, String uid) {
        int index = indexOf(root, uid);
        if (index < 0) return "";
        JSONObject json = root.optJSONArray(DESIGNS).optJSONObject(index);
        if (json == null || json.isNull(FROM)) return "";
        String from = json.optString(FROM, "").trim();
        return from.equals("null") ? "" : from;
    }

    /**
     * The library's designs to list in a campaign: those it does not have (weapon id null), then newer
     * versions of those it has (weapon id of the campaign's design, so saving one replaces it there).
     */
    public static List<Design> others(JSONObject root, List<Design> campaign) {
        Map<String, Design> here = new HashMap<>();
        for (Design d : campaign) if (d.uid != null) here.put(d.uid, d);
        List<Design> missing = new ArrayList<>();
        List<Design> newer = new ArrayList<>();
        for (Design d : designs(root)) {
            Design mine = here.get(d.uid);
            if (mine == null) {
                missing.add(d);
            } else if (d.saved > mine.saved && d.kind == mine.kind && !sameContent(d, mine)) {
                d.weaponId = mine.weaponId;
                newer.add(d);
            }
        }
        missing.addAll(newer);
        return missing;
    }

    /**
     * Puts a campaign's designs in the library: those it has never had, and those saved after its
     * version (a write that failed earlier). Removed designs stay out. Returns true when anything changed.
     */
    public static boolean share(JSONObject root, List<Design> campaign, String from) {
        boolean changed = false;
        for (Design d : campaign) {
            if (d.uid == null || removed(root, d.uid)) continue;
            int index = indexOf(root, d.uid);
            if (index >= 0) {
                Design theirs = Design.fromJson(root.optJSONArray(DESIGNS).optJSONObject(index));
                if (d.saved <= theirs.saved || sameContent(d, theirs)) continue;
            }
            changed |= write(root, d, from, index);
        }
        return changed;
    }

    /** A design just saved in a campaign: it replaces the library's version and leaves the removed list. */
    public static boolean put(JSONObject root, Design d, String from) {
        if (d.uid == null) return false;
        JSONArray removed = root.optJSONArray(REMOVED);
        if (removed != null) {
            for (int i = removed.length() - 1; i >= 0; i--) {
                if (d.uid.equals(removed.optString(i, ""))) removed.remove(i);
            }
        }
        return write(root, d, from, indexOf(root, d.uid));
    }

    /** Takes a design off the library and keeps it off. Returns true when it was there. */
    public static boolean remove(JSONObject root, String uid) {
        int index = indexOf(root, uid);
        if (index >= 0) root.optJSONArray(DESIGNS).remove(index);
        if (uid != null && !removed(root, uid)) root.optJSONArray(REMOVED).put(uid);
        return index >= 0;
    }

    public static boolean removed(JSONObject root, String uid) {
        JSONArray list = root.optJSONArray(REMOVED);
        if (list == null || uid == null) return false;
        for (int i = 0; i < list.length(); i++) if (uid.equals(list.optString(i, ""))) return true;
        return false;
    }

    /**
     * Whether two designs would make the same weapon. Leaves out where each one sits (weapon id), its
     * id and save time, and what a borrowed script's weapon costs and is called in the mods loaded
     * now (refreshed on every load, so it differs between mod lists).
     */
    public static boolean sameContent(Design a, Design b) {
        return content(a).equals(content(b));
    }

    private static String content(Design d) {
        try {
            Design plain = d.copy();
            plain.weaponId = null;
            plain.uid = null;
            plain.saved = 0;
            JSONObject json = plain.toJson();
            JSONArray borrowed = json.optJSONArray("borrowed");
            if (borrowed != null) {
                for (int i = 0; i < borrowed.length(); i++) {
                    JSONObject b = borrowed.optJSONObject(i);
                    if (b == null) continue;
                    b.remove("op");
                    b.remove("name");
                }
            }
            return json.toString();
        } catch (Throwable e) {
            return String.valueOf(System.identityHashCode(d));
        }
    }

    private static int indexOf(JSONObject root, String uid) {
        JSONArray list = root.optJSONArray(DESIGNS);
        if (list == null || uid == null) return -1;
        for (int i = 0; i < list.length(); i++) {
            JSONObject json = list.optJSONObject(i);
            if (json != null && !json.isNull("uid") && uid.equals(json.optString("uid", ""))) return i;
        }
        return -1;
    }

    private static boolean write(JSONObject root, Design d, String from, int index) {
        try {
            JSONObject json = d.toJson();
            json.remove("weaponId");
            if (from != null && !from.isEmpty()) json.put(FROM, from);
            JSONArray list = root.optJSONArray(DESIGNS);
            if (index >= 0) list.put(index, json);
            else list.put(json);
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    /** At most this many missing parts are named; the rest are counted. */
    private static final int NAMED_PARTS = 3;

    /**
     * What a design from another save needs that this game lacks, in plain words (1.4.1): a picked
     * look whose weapon is gone or is no longer of the design's projectile type and size, and
     * borrowed scripts whose weapon is gone, no longer has that script or no longer fires the same
     * way (guns, missiles, beams). Mods removed or updated since that save do this. The designer
     * refuses such a design until the player changes those parts; empty when it can be taken as it is.
     */
    public static List<String> unavailable(Design d) {
        List<String> out = new ArrayList<>();
        try {
            if (d.look != null && Looks.chosen(d) == null) out.add("look of " + weaponName(d.look));
            Borrowing.Family family = Borrowing.Family.of(d.kind);
            for (Borrowed b : d.borrowed()) {
                Borrowing.Donor donor = Borrowing.donor(b.donorId);
                if (donor == null || donor.family != family || !donor.types.contains(b.type)) {
                    out.add(b.type.label.toLowerCase() + " script of " + (b.donorName == null ? b.donorId : b.donorName));
                }
            }
        } catch (Throwable t) {
            Global.getLogger(Library.class).warn("Weapon Designer: could not check what " + d.name + " needs", t);
            out.add("parts that could not be checked");
        }
        return out;
    }

    /** {@link #unavailable} as one line: the first few parts by name, then how many more. */
    public static String partList(List<String> parts) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < parts.size() && i < NAMED_PARTS; i++) {
            if (i > 0) text.append(", ");
            text.append(parts.get(i));
        }
        if (parts.size() > NAMED_PARTS) text.append(" and ").append(parts.size() - NAMED_PARTS).append(" more");
        return text.toString();
    }

    private static String weaponName(String id) {
        try {
            WeaponSpecAPI w = Global.getSettings().getWeaponSpec(id);
            if (w != null && w.getWeaponName() != null && !w.getWeaponName().isEmpty()) return w.getWeaponName();
        } catch (Throwable t) {
            // Not loaded: its id is all there is.
        }
        return id;
    }

    // ---- The file in saves/common. ----

    public static JSONObject read() {
        try {
            if (Global.getSettings().fileExistsInCommon(FILE)) return parse(Global.getSettings().readTextFileFromCommon(FILE));
        } catch (Throwable e) {
            Global.getLogger(Library.class).error("Weapon Designer: could not read the design library " + FILE, e);
        }
        return parse(null);
    }

    private static void store(JSONObject root) {
        try {
            Global.getSettings().writeTextFileToCommon(FILE, root.toString(2));
        } catch (Throwable e) {
            Global.getLogger(Library.class).error("Weapon Designer: could not write the design library " + FILE, e);
        }
    }

    /** Called on every load: the campaign's designs join the library. */
    public static void shareCampaign(List<Design> campaign) {
        try {
            JSONObject root = read();
            if (share(root, campaign, playerName())) store(root);
        } catch (Throwable e) {
            Global.getLogger(Library.class).error("Weapon Designer: could not share this save's designs", e);
        }
    }

    /** Called when the player saves a design. */
    public static void saved(Design d) {
        JSONObject root = read();
        if (put(root, d, playerName())) store(root);
    }

    /** "Remove from library" in the designer. */
    public static void forget(String uid) {
        JSONObject root = read();
        remove(root, uid);
        store(root);
    }

    /** The player's name in the loaded campaign, to say where a design in the library came from. */
    public static String playerName() {
        try {
            PersonAPI player = Global.getSector() == null ? null : Global.getSector().getPlayerPerson();
            String name = player == null ? null : player.getNameString();
            return name == null ? "" : name.trim();
        } catch (Throwable e) {
            return "";
        }
    }
}
