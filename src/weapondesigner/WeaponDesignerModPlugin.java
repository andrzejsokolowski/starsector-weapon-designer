package weapondesigner;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.fs.starfarer.api.BaseModPlugin;
import com.fs.starfarer.api.Global;

import oddiszcommons.manage.Manage;
import weapondesigner.ui.DesignerPage;

/**
 * Weapon definitions live in memory, not in the save, and are shared by every save loaded in one
 * session. So every load rebuilds all reserved weapons: the save's designs on theirs, blank on the rest.
 * Designs made in other saves come from the shared {@link Library} only when the player adds them.
 */
public class WeaponDesignerModPlugin extends BaseModPlugin {
    public static final String MOD_ID = "weapon_designer";

    @Override
    public void onApplicationLoad() {
        OddiszCommonsVersion.require();
        // The designer is a tab on OddiszCommons' Manage (Y) screen; the page stays for the whole session.
        Manage.addPage(MOD_ID, DesignerPage.TAB_NAME, new DesignerPage());
        Looks.index();
        Borrowing.index();
        int missing = 0;
        for (Kind kind : Kind.values()) {
            for (int i = 1; i <= Kind.RESERVE; i++) {
                try {
                    Global.getSettings().getWeaponSpec(kind.weaponId(i));
                } catch (Throwable e) {
                    missing++;
                }
            }
        }
        if (missing > 0) {
            Global.getLogger(WeaponDesignerModPlugin.class)
                    .error("Weapon Designer: " + missing + " reserved weapons are missing. Reinstall the mod.");
        }
    }

    @Override
    public void onGameLoad(boolean newGame) {
        rebuildAll();
    }

    public static void rebuildAll() {
        Settings.refresh();
        List<Design> designs = DesignStore.load();
        boolean changed = DesignStore.fitReserve(designs);
        if (DesignStore.giveUids(designs)) changed = true;
        if (changed) DesignStore.save(designs);
        // The save's designs join the library every save reads (1.4.0).
        Library.shareCampaign(designs);
        Map<String, Design> byWeapon = new HashMap<>();
        for (Design d : designs) {
            Borrowing.refresh(d);
            byWeapon.put(d.weaponId, d);
        }
        for (Kind kind : Kind.values()) {
            for (int i = 1; i <= Kind.RESERVE; i++) {
                String id = kind.weaponId(i);
                try {
                    Design d = byWeapon.get(id);
                    if (d != null) {
                        SpecWriter.apply(d);
                        Global.getSector().getPlayerFaction().addKnownWeapon(id, false);
                    } else {
                        SpecWriter.blank(id);
                    }
                } catch (Throwable e) {
                    Global.getLogger(WeaponDesignerModPlugin.class).error("Weapon Designer: could not set up " + id, e);
                }
            }
        }
    }
}
