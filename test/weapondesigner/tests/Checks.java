package weapondesigner.tests;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.fs.starfarer.api.combat.DamageType;
import com.fs.starfarer.api.combat.WeaponAPI.AIHints;
import com.fs.starfarer.api.combat.WeaponAPI.WeaponSize;
import com.fs.starfarer.api.combat.WeaponAPI.WeaponType;

import weapondesigner.Borrowed;
import weapondesigner.Costing;
import weapondesigner.Design;
import weapondesigner.DesignStore;
import weapondesigner.Hint;
import weapondesigner.Kind;
import weapondesigner.Library;
import weapondesigner.OddiszCommonsVersion;
import weapondesigner.Script;
import weapondesigner.Settings;
import weapondesigner.Stat;
import weapondesigner.Text;
import weapondesigner.combat.RapidFire;
import weapondesigner.combat.ScriptBook;

/** Standalone checks for the model, the pricing and the reserved weapon files. No game needed. */
public final class Checks {
    private static int failures;

    public static void main(String[] args) throws Exception {
        defaultsMatchTheBaseGame();
        steppingUpNeverGetsCheaper();
        everyStepCostsAtLeastOneDesignPoint();
        laddersKeepGoing();
        scriptLevels();
        noOpCap();
        rapidFire();
        gunBursts();
        gunAmmo();
        hints();
        gameOpLimit();
        borrowedScripts();
        opConversion();
        jsonRoundTrip();
        sharedLibrary();
        priceGrowsWithWorth();
        weaponIds();
        freeWeaponIds();
        oldDesignsMoveIntoTheReserve();
        reserveFiles();
        manageTab();
        sweepFixes();
        lunaSettings();
        numberText();
        vanillaComparisons();
        if (failures > 0) {
            System.err.println(failures + " check(s) failed");
            System.exit(1);
        }
        System.out.println("All checks passed");
    }

    private static void check(boolean ok, String what) {
        if (!ok) {
            failures++;
            if (failures <= 60) System.err.println("FAIL: " + what);
        }
    }

    private static Design design(Kind kind, WeaponSize size) {
        Design d = new Design();
        d.kind = kind;
        d.size = size;
        d.resetStats();
        return d;
    }

    private static void defaultsMatchTheBaseGame() {
        check(Costing.op(design(Kind.SHOT, WeaponSize.SMALL)) == 4, "default ballistic costs 4 OP like a Light Autocannon");
        check(Costing.op(design(Kind.BEAM, WeaponSize.SMALL)) == 4, "default beam costs 4 OP like a Tactical Laser");
        int laser = Costing.op(design(Kind.LASER, WeaponSize.SMALL));
        check(laser >= 4 && laser <= 6, "default laser costs about an IR Pulse Laser, got " + laser);
        int missile = Costing.op(design(Kind.MISSILE, WeaponSize.SMALL));
        check(missile >= 3 && missile <= 5, "default missile costs about a Harpoon, got " + missile);
        int dp = Costing.designPoints(design(Kind.SHOT, WeaponSize.SMALL));
        check(dp >= 38 && dp <= 42, "default ballistic is worth about 40 design points, got " + dp);
    }

    private static void steppingUpNeverGetsCheaper() {
        for (Kind kind : Kind.values()) {
            for (WeaponSize size : WeaponSize.values()) {
                for (DamageType damage : DamageType.values()) {
                    if (damage == DamageType.OTHER) continue;
                    Design d = design(kind, size);
                    d.damage = damage;
                    for (Stat stat : kind.stats()) {
                        Design walk = d.copy();
                        walk.set(stat, stat.bottom(kind, size));
                        float last = Costing.raw(walk);
                        int stop = stat.table(kind, size).length + 30;
                        while (walk.rung(stat) < stop && walk.canStep(stat, 1)) {
                            walk.step(stat, 1);
                            float now = Costing.raw(walk);
                            check(now + 1e-4f >= last && now >= 0f, kind + " " + size + " " + stat
                                    + " got cheaper at rung " + walk.rung(stat));
                            last = now;
                        }
                    }
                }
            }
        }
    }

    /** No step, up or down, may show a change of 0 design points, past the table too. */
    private static void everyStepCostsAtLeastOneDesignPoint() {
        for (Kind kind : Kind.values()) {
            for (WeaponSize size : WeaponSize.values()) {
                for (DamageType damage : new DamageType[]{DamageType.KINETIC, DamageType.FRAGMENTATION}) {
                    Design d = design(kind, size);
                    d.damage = damage;
                    for (Stat stat : kind.stats()) {
                        Design walk = d.copy();
                        int stop = stat.table(kind, size).length + 40;
                        while (walk.rung(stat) < stop && walk.canStep(stat, 1)) {
                            long before = Costing.designPointsExact(walk);
                            walk.step(stat, 1);
                            long after = Costing.designPointsExact(walk);
                            check(after - before >= 1, kind + " " + size + " " + stat + " step up to rung "
                                    + walk.rung(stat) + " costs " + (after - before));
                        }
                        walk = d.copy();
                        while (walk.canStep(stat, -1)) {
                            long before = Costing.designPointsExact(walk);
                            walk.step(stat, -1);
                            long after = Costing.designPointsExact(walk);
                            check(after - before <= -1, kind + " " + size + " " + stat + " step down gives back "
                                    + (before - after));
                        }
                        check(walk.rung(stat) == stat.bottom(kind, size), kind + " " + size + " " + stat
                                + " can go all the way down, stopped at " + walk.rung(stat));
                    }
                }
            }
        }
    }

    /** Ladders keep going past their tables, always in the better direction, with no repeats. */
    private static void laddersKeepGoing() {
        for (Kind kind : Kind.values()) {
            for (WeaponSize size : WeaponSize.values()) {
                Design d = design(kind, size);
                for (Stat stat : kind.stats()) {
                    float[] table = stat.table(kind, size);
                    check(table.length > 1, stat + " has a ladder for " + kind + " " + size);
                    int top = stat.top(kind, size);
                    boolean limited = stat.endsAtTable(kind);
                    int end = limited ? top : table.length + 80;
                    check(top >= end && top >= table.length - 1, stat + " " + kind + " " + size + " stops too early");
                    for (int i = stat.bottom(kind, size) + 1; i <= end; i++) {
                        float prev = stat.value(kind, size, i - 1);
                        float now = stat.value(kind, size, i);
                        boolean unlimitedAmmo = stat == Stat.AMMO && kind.isGun() && i == top;
                        check(Float.isFinite(now) || unlimitedAmmo, stat + " " + kind + " " + size + " rung " + i + " is not a number");
                        boolean better = stat.lowerIsBetter() ? now < prev : now > prev;
                        check(better, stat + " " + kind + " " + size + " rung " + i + " (" + now
                                + ") is not better than " + prev);
                    }
                    check(d.rung(stat) < table.length, stat + " default rung inside the table");
                }
            }
        }
        // Andrzej's absolute minimums.
        Design worst = design(Kind.SHOT, WeaponSize.LARGE);
        for (Stat stat : Kind.SHOT.stats()) worst.set(stat, stat.bottom(Kind.SHOT, WeaponSize.LARGE));
        check(worst.value(Stat.DAMAGE) == 1f, "damage goes down to 1, got " + worst.value(Stat.DAMAGE));
        check(worst.value(Stat.RANGE) == 10f, "range goes down to 10, got " + worst.value(Stat.RANGE));
        check(worst.value(Stat.SPEED) == 10f, "shot speed goes down to 10, got " + worst.value(Stat.SPEED));
        check(worst.value(Stat.TURN) == 1f, "turn rate goes down to 1, got " + worst.value(Stat.TURN));
        check(worst.value(Stat.ACCURACY) == 360f, "spread goes up to 360, got " + worst.value(Stat.ACCURACY));
        check(Costing.op(worst) == 1 && Costing.price(worst) >= 10, "the worst gun still costs 1 OP and a price");
        check(Costing.designPoints(worst) < 1, "design points can go below 1, got " + Costing.designPoints(worst));
        Design legacy = design(Kind.SHOT, WeaponSize.SMALL);
        legacy.set(Stat.DAMAGE, 0);
        check(legacy.value(Stat.DAMAGE) == 10f, "rung 0 keeps its old value, so saved designs do not change");

        Design perfect = design(Kind.SHOT, WeaponSize.SMALL);
        perfect.set(Stat.ACCURACY, 99);
        check(perfect.value(Stat.ACCURACY) == 0f && !perfect.canStep(Stat.ACCURACY, 1), "perfect accuracy is the top");
        Design fast = design(Kind.SHOT, WeaponSize.SMALL);
        for (int i = 0; i < 40 && fast.canStep(Stat.RATE, 1); i++) fast.step(Stat.RATE, 1);
        check(fast.value(Stat.RATE) > 200f, "shots per second keeps going past 60, got " + fast.value(Stat.RATE));
    }

    private static void scriptLevels() {
        for (Kind kind : Kind.values()) {
            Design d = design(kind, WeaponSize.MEDIUM);
            for (Script script : Script.values()) {
                Design walk = d.copy();
                check(!walk.canStep(script, -1), script + " cannot go under off");
                for (int i = 0; i < 25 && walk.canStep(script, 1); i++) {
                    long before = Costing.designPointsExact(walk);
                    walk.step(script, 1);
                    long after = Costing.designPointsExact(walk);
                    check(after - before >= 1, kind + " " + script + " level " + walk.level(script) + " costs "
                            + (after - before));
                }
                if (script == Script.POINT_DEFENSE) {
                    check(walk.level(script) == 1, "point defense is on or off");
                } else if (script == Script.SLOW) {
                    check(walk.level(script) == 25 && Script.SLOW.top() == 28, "engine jammer goes to level 28");
                } else {
                    check(walk.level(script) == 25, script + " keeps going past level 24");
                }
                check(!script.valueText(walk.level(script)).isEmpty(), script + " shows a value");
            }
        }
        Design d = design(Kind.SHOT, WeaponSize.SMALL);
        check(d.activeScripts() == 0, "a new design has no scripts");
        d.setLevel(Script.ARC, 3);
        d.setLevel(Script.LEECH, 1);
        check(d.activeScripts() == 2, "active scripts are counted");
        d.resetStats();
        check(d.level(Script.ARC) == 3, "resetting stats keeps the scripts");
        check(Script.slowMult(1) < 1f && Script.slowMult(Script.SLOW_TOP) > 0.0099f
                && Script.slowMult(Script.SLOW_TOP) < 0.011f, "engine jammer stops at 99% slower");
    }

    /** Andrzej's example: 4000 range and 1000 damage per second is allowed, whatever the OP. */
    private static void noOpCap() {
        Design d = design(Kind.BEAM, WeaponSize.LARGE);
        while (d.value(Stat.RANGE) < 4000f && stepOrFail(d, Stat.RANGE)) { }
        while (d.value(Stat.DAMAGE) < 1000f && stepOrFail(d, Stat.DAMAGE)) { }
        check(d.value(Stat.RANGE) >= 4000f && d.value(Stat.DAMAGE) >= 1000f, "beam reaches 4000 range and 1000 DPS");
        check(Costing.op(d) > 40, "a 4000 range, 1000 DPS beam costs more than the old 40 OP cap, got " + Costing.op(d));
        check(d.canStep(Stat.RANGE, 1) && d.canStep(Stat.DAMAGE, 1), "and it can keep going");
        check(!Costing.overLimit(d), "no OP limit by default");
        System.out.printf("  %-24s %4d OP  %6d DP  %8d credits%n", "4000 range 1000 DPS beam", Costing.op(d),
                Costing.designPoints(d), Costing.price(d));
    }

    private static boolean stepOrFail(Design d, Stat stat) {
        if (!d.canStep(stat, 1)) return false;
        d.step(stat, 1);
        return true;
    }

    /** Fire rates above what the game fires by itself are topped up with extra shots. */
    private static void rapidFire() {
        // Andrzej's example: 90 shots a second from a weapon the game fires 60 times a second.
        double carry = 0;
        int extras = 0;
        for (int i = 0; i < 60; i++) {
            RapidFire.Plan plan = RapidFire.plan(90, 1.0 / 60, carry, RapidFire.MAX_PER_SHOT, Double.POSITIVE_INFINITY);
            carry = plan.carry;
            extras += plan.extras;
            check(plan.extras <= 1 && plan.scale == 1f, "90 a second at 60 real shots is one or two projectiles");
        }
        check(extras == 30, "90 a second at 60 real shots adds 30 extras a second, got " + extras);

        // At the game's real 30 shots a second, 100 a second is 3 to 4 projectiles per shot.
        carry = 0;
        double total = 0;
        for (int i = 0; i < 300; i++) {
            RapidFire.Plan plan = RapidFire.plan(100, 1.0 / RapidFire.NATIVE_RATE, carry, RapidFire.MAX_PER_SHOT,
                    Double.POSITIVE_INFINITY);
            carry = plan.carry;
            total += 1 + plan.represented;
        }
        check(Math.abs(total - 1000) <= 1, "100 a second over 10 seconds is 1000 shots, got " + total);

        // Frame drops: the real shots come late, the extras make up for it.
        RapidFire.Plan late = RapidFire.plan(100, 0.1, 0, RapidFire.MAX_PER_SHOT, Double.POSITIVE_INFINITY);
        check(late.represented == 9 && late.extras == RapidFire.MAX_PER_SHOT - 1 && Math.abs(late.scale - 10f / 6f) < 1e-4f,
                "past 6 projectiles a shot, the rest makes them heavier");

        RapidFire.Plan absurd = RapidFire.plan(1e9, 1.0 / 30, 0, RapidFire.MAX_PER_SHOT, Double.POSITIVE_INFINITY);
        check(absurd.extras == RapidFire.MAX_PER_SHOT - 1 && Float.isFinite(absurd.scale) && absurd.scale > 1e6f,
                "an absurd rate never spawns more than the limit, it hits harder instead");

        RapidFire.Plan broke = RapidFire.plan(300, 1.0 / 30, 0, RapidFire.MAX_PER_SHOT, 2.5);
        check(broke.represented == 2 && broke.extras == 2, "extra shots stop at what flux or ammo allows");
        RapidFire.Plan none = RapidFire.plan(300, 1.0 / 30, 0, RapidFire.MAX_PER_SHOT, 0);
        check(none.represented == 0 && none.extras == 0 && none.scale == 1f, "no flux left, no extras");

        Design slow = design(Kind.SHOT, WeaponSize.SMALL);
        check(ScriptBook.rateFor(slow) == null, "a normal fire rate needs no top-up");
        Design quick = design(Kind.LASER, WeaponSize.SMALL);
        while (quick.value(Stat.RATE) <= RapidFire.NATIVE_RATE) quick.step(Stat.RATE, 1);
        check(ScriptBook.rateFor(quick) != null && ScriptBook.rateFor(quick).shotsPerSecond == quick.value(Stat.RATE),
                "a laser faster than the game fires gets topped up");
        Design missiles = design(Kind.MISSILE, WeaponSize.SMALL);
        check(ScriptBook.rateFor(missiles) == null, "a normal missile rack needs no top-up");
        while (missiles.value(Stat.RELOAD) >= 1f / RapidFire.NATIVE_RATE) missiles.step(Stat.RELOAD, 1);
        ScriptBook.Rate rack = ScriptBook.rateFor(missiles);
        check(rack != null && rack.maxPerShot == RapidFire.MAX_PER_MISSILE
                        && Math.abs(rack.shotsPerSecond - 1.0 / missiles.value(Stat.RELOAD)) < 1e-3,
                "a missile rack faster than the game fires gets topped up, two missiles a shot at most");
    }

    /** Guns fire bursts at the same average rate: the burst only bunches the shots up. */
    private static void gunBursts() {
        for (Kind kind : Kind.values()) {
            check(kind.stats().size() <= 11, kind + " stats fit the designer's 11 rows, got " + kind.stats().size());
        }
        Design gun = design(Kind.SHOT, WeaponSize.MEDIUM);
        check(Costing.burstSize(gun) == 1 && Costing.burstDelay(gun) == 0f, "a new gun fires single shots");
        check("Shots per burst".equals(Stat.SALVO.label(Kind.SHOT)) && "Missiles per salvo".equals(Stat.SALVO.label(Kind.MISSILE)),
                "the burst row is named for guns, the salvo row for missiles");
        long dpBefore = Costing.designPointsExact(gun);
        float rawBefore = Costing.raw(gun);
        gun.step(Stat.SALVO, 2);
        check(Costing.burstSize(gun) == 3, "two steps up fire 3-shot bursts, got " + Costing.burstSize(gun));
        check(Costing.raw(gun) == rawBefore && Costing.designPointsExact(gun) - dpBefore == 2,
                "a burst costs only its steps: damage per second stays the same");
        check(Math.abs(Costing.burstDelay(gun) - Costing.GUN_BURST_DELAY) < 1e-6f, "burst shots are 0.1 seconds apart");
        float rate = gun.value(Stat.RATE);
        float refire = 3f / rate - Costing.burstDelay(gun) * 2f;
        check(refire > 0f && Math.abs(3f / (refire + Costing.burstDelay(gun) * 2f) - rate) < 1e-4f,
                "a burst and its pause take as long as its shots at the average rate");

        Design quick = gun.copy();
        while (quick.value(Stat.RATE) < 20f) quick.step(Stat.RATE, 1);
        check(Costing.burstDelay(quick) <= 1f / quick.value(Stat.RATE) + 1e-6f
                        && Costing.burstDelay(quick) >= 1f / RapidFire.NATIVE_RATE - 1e-6f,
                "fast guns pack their burst shots closer, never closer than the game fires");
        while (quick.value(Stat.RATE) <= RapidFire.NATIVE_RATE) quick.step(Stat.RATE, 1);
        check(Costing.burstSize(quick) == 1, "above 30 shots a second the gun streams instead of bursting");
        check(ScriptBook.rateFor(quick) != null, "and its extra shots still come from the top-up");
        check(Costing.burstSize(design(Kind.BEAM, WeaponSize.SMALL)) == 1, "beams have no bursts");
    }

    /** Guns start with unlimited ammo; limited ammo is cheaper, and what comes back is charged only then. */
    private static void gunAmmo() {
        for (Kind kind : new Kind[]{Kind.SHOT, Kind.LASER}) {
            Design gun = design(kind, WeaponSize.SMALL);
            check(gun.unlimitedAmmo() && Float.isInfinite(gun.value(Stat.AMMO)), kind + " starts with unlimited ammo");
            check(!gun.canStep(Stat.AMMO, 1), kind + " cannot go past unlimited");
            check(!gun.canStep(Stat.REGEN, 1) && !gun.canStep(Stat.REGEN, -1) && !gun.inUse(Stat.REGEN),
                    kind + " with unlimited ammo has nothing to regain");
            check(Costing.ammoUptime(gun) == 1f && Costing.sustainedDamagePerSecond(gun) == Costing.damagePerSecond(gun),
                    kind + " with unlimited ammo never runs dry");
            long unlimitedDp = Costing.designPointsExact(gun);

            Design limited = gun.copy();
            limited.step(Stat.AMMO, -1);
            check(!limited.unlimitedAmmo() && limited.value(Stat.AMMO) == 1000f, kind + " one step down carries 1000 shots");
            check(Costing.designPointsExact(limited) < unlimitedDp, kind + " limited ammo is cheaper");
            check(limited.canStep(Stat.REGEN, 1), kind + " with limited ammo can regain it");
            while (limited.value(Stat.AMMO) > 20f) limited.step(Stat.AMMO, -1);
            check(Costing.ammoUptime(limited) < 1f, kind + " with 20 shots cannot fire through a long fight");
            check(Costing.sustainedDamagePerSecond(limited) == 0f, kind + " with no ammo coming back deals nothing once empty");
            long before = Costing.designPointsExact(limited);
            float rawBefore = Costing.raw(limited);
            limited.step(Stat.REGEN, 3);
            check(Costing.designPointsExact(limited) - before >= 3 && Costing.raw(limited) > rawBefore,
                    kind + " ammo that comes back costs design points");
            check(Math.abs(Costing.sustainedDamagePerSecond(limited)
                    - limited.value(Stat.DAMAGE) * limited.value(Stat.REGEN)) < 1e-3f, kind + " keeps firing what comes back");

            Design back = limited.copy();
            while (back.canStep(Stat.AMMO, 1)) back.step(Stat.AMMO, 1);
            check(back.unlimitedAmmo() && Costing.designPointsExact(back) == unlimitedDp,
                    kind + " back to unlimited ammo, the regain steps are no longer charged");
            check(back.rung(Stat.REGEN) == limited.rung(Stat.REGEN), kind + " and they come back with limited ammo");

            Design small = gun.copy();
            small.step(Stat.SALVO, 5);
            while (small.value(Stat.AMMO) > 3f) small.step(Stat.AMMO, -1);
            check(Costing.burstSize(small) == 3, kind + " a burst never fires more shots than the ammo holds");

            Design rateWalk = limited.copy();
            float last = Costing.raw(rateWalk);
            for (int i = 0; i < 30 && rateWalk.canStep(Stat.RATE, 1); i++) {
                rateWalk.step(Stat.RATE, 1);
                check(Costing.raw(rateWalk) + 1e-4f >= last, kind + " with limited ammo a faster gun never gets cheaper");
                last = Costing.raw(rateWalk);
            }
        }
        Design missile = design(Kind.MISSILE, WeaponSize.SMALL);
        check(!missile.unlimitedAmmo() && Float.isFinite(missile.value(Stat.AMMO)) && missile.inUse(Stat.REGEN),
                "missiles keep their own ammo rows");
    }

    /** AI hints are free, apply only where they fit, and go out to the game as its own hint names. */
    private static void hints() throws Exception {
        check(Hint.values().length <= 18, "the Hints tab has room for every hint");
        Design gun = design(Kind.SHOT, WeaponSize.MEDIUM);
        check(Hint.effective(gun).isEmpty(), "a new gun carries no hints");
        long dp = Costing.designPointsExact(gun);
        gun.toggle(Hint.STRIKE);
        gun.toggle(Hint.USE_VS_FRIGATES);
        check(Hint.effective(gun).equals(EnumSet.of(AIHints.STRIKE, AIHints.USE_VS_FRIGATES)), "chosen hints go to the weapon");
        check(Costing.designPointsExact(gun) == dp, "hints cost no design points");
        gun.toggle(Hint.USE_VS_FRIGATES);
        check(!Hint.effective(gun).contains(AIHints.USE_VS_FRIGATES), "a second click switches a hint off");

        gun.toggle(Hint.PD_ALSO);
        check(Hint.PD_ALSO.blocked(gun) != null && !Hint.effective(gun).contains(AIHints.PD_ALSO),
                "ships first needs the point defense script");
        gun.setLevel(Script.POINT_DEFENSE, 1);
        check(Hint.effective(gun).containsAll(EnumSet.of(AIHints.PD, AIHints.PD_ALSO)), "with the script it applies, next to PD");

        check(Hint.CONSERVE.blocked(gun) != null, "saving shots needs limited ammo on a gun");
        gun.toggle(Hint.CONSERVE);
        check(!Hint.effective(gun).contains(AIHints.CONSERVE_1), "and does nothing with unlimited ammo");
        gun.step(Stat.AMMO, -5);
        check(Hint.CONSERVE.blocked(gun) == null && Hint.effective(gun).contains(AIHints.CONSERVE_1),
                "with limited ammo the last shot is saved");
        for (int i = 0; i < 4; i++) gun.toggle(Hint.CONSERVE);
        check(gun.conserve() == 5 && Hint.effective(gun).contains(AIHints.CONSERVE_5)
                && !Hint.effective(gun).contains(AIHints.CONSERVE_4), "five clicks save the last 5 shots");
        gun.toggle(Hint.CONSERVE);
        check(gun.conserve() == 0 && "Save last shots: off".equals(Hint.CONSERVE.buttonText(gun)), "a sixth click turns it off");

        Design missile = design(Kind.MISSILE, WeaponSize.SMALL);
        check(Hint.effective(missile).contains(AIHints.DO_NOT_AIM) && Hint.DO_NOT_AIM.automatic(missile),
                "a turning missile fires off target by itself");
        while (missile.value(Stat.GUIDANCE) > 0f) missile.step(Stat.GUIDANCE, -1);
        check(!Hint.effective(missile).contains(AIHints.DO_NOT_AIM), "an unguided missile is aimed");
        missile.toggle(Hint.DO_NOT_AIM);
        missile.toggle(Hint.HEATSEEKER);
        missile.toggle(Hint.CONSERVE);
        check(Hint.effective(missile).containsAll(EnumSet.of(AIHints.DO_NOT_AIM, AIHints.HEATSEEKER, AIHints.CONSERVE_1)),
                "missiles take missile and ammo hints");
        missile.toggle(Hint.CONSERVE);
        Design back = Design.fromJson(missile.toJson());
        check(back.toJson().toString().equals(missile.toJson().toString()) && back.conserve() == 2
                && back.has(Hint.HEATSEEKER), "hints survive a JSON round trip");
        check(missile.copy().chosenHints() == missile.chosenHints(), "a copy keeps the hints");

        Design beam = design(Kind.BEAM, WeaponSize.SMALL);
        for (Hint h : Hint.listed(beam)) {
            check(h.scope == Hint.Scope.ALL, "beams list no missile or ammo hints, got " + h);
        }
        beam.toggle(Hint.HEATSEEKER);
        check(Hint.effective(beam).isEmpty(), "a hint that does not fit the weapon is never written");

        org.json.JSONObject odd = beam.toJson();
        odd.put("hints", new org.json.JSONArray("[\"NOPE\", null, 5, \"STRIKE\"]"));
        odd.put("conserve", 99);
        Design read = Design.fromJson(odd);
        check(read.has(Hint.STRIKE) && read.chosenHints() == 1 + (read.conserve() > 0 ? 1 : 0)
                && read.conserve() == Hint.MAX_CONSERVE, "unknown hints are skipped and levels are held to 5");
        check(Design.fromJson(design(Kind.SHOT, WeaponSize.SMALL).toJson()).chosenHints() == 0,
                "designs saved before 1.1.0 have no hints");
    }

    private static void borrowedScripts() throws Exception {
        Design gun = design(Kind.SHOT, WeaponSize.MEDIUM);
        long before = Costing.designPointsExact(gun);
        check(gun.canBorrow("ioncannon", Borrowed.Type.HIT), "a gun can borrow an on-hit script");
        check(!gun.canBorrow("ionbeam", Borrowed.Type.BEAM), "a gun cannot borrow a beam script");
        gun.borrow(new Borrowed("ioncannon", Borrowed.Type.HIT, 10f, "Ion Cannon"));
        check(Costing.designPointsExact(gun) - before == 50, "a script from a 10 OP weapon costs 50 design points at 50%, got "
                + (Costing.designPointsExact(gun) - before));
        check(!gun.canBorrow("ioncannon", Borrowed.Type.HIT), "the same script cannot be borrowed twice");
        gun.borrow(new Borrowed("cheap", Borrowed.Type.FRAME, 0f, null));
        check(Costing.borrowedPoints(gun.borrowed().get(1)) == 1, "a script from a 0 OP weapon still costs 1 design point");
        check("cheap".equals(gun.borrowed().get(1).donorName), "a missing name falls back to the weapon id");

        Design back = Design.fromJson(gun.toJson());
        check(back.borrowed().size() == 2 && back.borrowed().get(0).same("ioncannon", Borrowed.Type.HIT)
                && back.borrowed().get(0).donorOp == 10f && "Ion Cannon".equals(back.borrowed().get(0).donorName),
                "borrowed scripts survive a JSON round trip");
        check(gun.copy().borrowed().size() == 2, "a copy keeps the borrowed scripts");

        Design full = design(Kind.MISSILE, WeaponSize.SMALL);
        for (int i = 0; i < 20; i++) full.borrow(new Borrowed("w" + i, Borrowed.Type.FIRE, 5f, null));
        check(full.borrowed().size() == Design.MAX_BORROWED, "at most " + Design.MAX_BORROWED + " borrowed scripts");
        full.unborrow(0);
        check(full.borrowed().size() == Design.MAX_BORROWED - 1, "a borrowed script can be removed");

        Design changing = design(Kind.SHOT, WeaponSize.SMALL);
        changing.borrow(new Borrowed("a", Borrowed.Type.HIT, 5f, null));
        changing.borrow(new Borrowed("b", Borrowed.Type.FRAME, 5f, null));
        changing.kind = Kind.BEAM;
        changing.dropUnfitBorrowed();
        check(changing.borrowed().size() == 1 && changing.borrowed().get(0).type == Borrowed.Type.FRAME,
                "switching a new design to a beam drops the scripts a beam cannot run");

        org.json.JSONObject broken = gun.toJson();
        broken.put("borrowed", new org.json.JSONArray("[{\"donor\":null},{\"donor\":\"x\",\"type\":\"NOPE\"},5]"));
        check(Design.fromJson(broken).borrowed().isEmpty(), "unreadable borrowed entries are skipped, not a crash");
    }

    private static void gameOpLimit() {
        Design big = design(Kind.SHOT, WeaponSize.LARGE);
        for (int i = 0; i < 30 && big.canStep(Stat.DAMAGE, 1); i++) big.step(Stat.DAMAGE, 1);
        for (int i = 0; i < 30 && big.canStep(Stat.RATE, 1); i++) big.step(Stat.RATE, 1);
        check(Costing.opUncapped(big) > 1000, "a huge gun is worth over 1000 OP, got " + Costing.opUncapped(big));
        check(Costing.op(big) == 999, "but costs 999, the most the game lets a weapon cost, got " + Costing.op(big));
    }

    private static void opConversion() {
        check(Settings.opRate() == Settings.DEFAULT_OP_RATE && Settings.DEFAULT_OP_RATE == 10, "default conversion is 10%");
        check(Costing.op(100, 10) == 10, "100 design points at 10% are 10 OP");
        check(Costing.op(100, 1) == 1, "100 design points at 1% are 1 OP");
        check(Costing.op(3, 10) == 1, "OP never drops under 1");
        check(Costing.op(Costing.MAX_DESIGN_POINTS, 100) == (int) Costing.MAX_DESIGN_POINTS, "the ceiling fits in an int");
    }

    private static void jsonRoundTrip() throws Exception {
        Design d = design(Kind.MISSILE, WeaponSize.MEDIUM);
        d.weaponId = "wd_missile_007";
        d.name = "Test \"quoted\", name";
        d.mount = WeaponType.ENERGY;
        d.damage = DamageType.FRAGMENTATION;
        d.step(Stat.AMMO, 3);
        d.step(Stat.GUIDANCE, -2);
        d.look = "harpoonpod";
        d.description = "Line one, \"quoted\".\nLine two.";
        d.setLevel(Script.BLAST, 4);
        d.setLevel(Script.POINT_DEFENSE, 1);
        Design back = Design.fromJson(d.toJson());
        check(d.toJson().toString().equals(back.toJson().toString()), "design survives a JSON round trip");
        check(back.kind == Kind.MISSILE, "kind comes back from the weapon id");
        check("harpoonpod".equals(back.look), "the picked look comes back");
        check(back.level(Script.BLAST) == 4 && back.level(Script.POINT_DEFENSE) == 1, "scripts come back");
        check(d.description.equals(back.description), "the description comes back");
        d.look = null;
        check(Design.fromJson(d.toJson()).look == null, "an automatic look stays automatic");

        org.json.JSONObject json = new org.json.JSONObject();
        json.put("weaponId", org.json.JSONObject.NULL);
        json.put("name", org.json.JSONObject.NULL);
        json.put("size", "HUGE");
        Design odd = Design.fromJson(json);
        check(odd.weaponId == null, "a JSON null weapon id stays null, not the text null");
        check("".equals(odd.name), "a JSON null name becomes empty");
        check(odd.size == WeaponSize.SMALL, "an unknown size falls back to small");
        check("".equals(odd.description) && odd.activeScripts() == 0,
                "designs saved before 0.3.0 have no description or scripts");
    }

    /** 1.4.0 (WD-19): the design library in saves/common that every save shares. */
    private static void sharedLibrary() throws Exception {
        org.json.JSONObject root = Library.parse(null);
        check(Library.designs(root).isEmpty(), "no library file is an empty library");
        check(Library.designs(Library.parse("not json {")).isEmpty(), "an unreadable library file is an empty library");

        Design a = design(Kind.SHOT, WeaponSize.SMALL);
        a.weaponId = "wd_shot_001";
        a.name = "Alpha";
        Design b = design(Kind.BEAM, WeaponSize.MEDIUM);
        b.weaponId = "wd_beam_003";
        b.name = "Beam";
        b.borrow(new Borrowed("ionbeam", Borrowed.Type.BEAM, 10f, "Ion Beam"));
        List<Design> first = new ArrayList<>(java.util.Arrays.asList(a, b));
        check(DesignStore.giveUids(first), "designs saved before 1.4.0 get a lasting id on load");
        check(!DesignStore.giveUids(first), "the id is given once");
        check(a.uid != null && !a.uid.equals(b.uid), "every design gets its own id");
        Design back = Design.fromJson(a.toJson());
        check(a.uid.equals(back.uid), "the id survives the save");
        org.json.JSONObject nullUid = a.toJson();
        nullUid.put("uid", org.json.JSONObject.NULL);
        check(Design.fromJson(nullUid).uid == null, "a JSON null id stays null, not the text null");

        check(Library.share(root, first, "Captain One"), "a save's designs join the library");
        check(!Library.share(root, first, "Captain One"), "and only once");
        List<Design> kept = Library.designs(root);
        check(kept.size() == 2 && kept.get(0).weaponId == null && kept.get(1).weaponId == null,
                "the library keeps designs without their weapon ids");
        check("Captain One".equals(Library.from(root, a.uid)), "the library says whose save a design came from");
        org.json.JSONObject reread = Library.parse(root.toString(2));
        check(Library.designs(reread).size() == 2 && Library.sameContent(Library.designs(reread).get(1), b),
                "the library survives being written and read back");

        List<Design> second = new ArrayList<>();
        List<Design> offered = Library.others(root, second);
        check(offered.size() == 2 && offered.get(0).weaponId == null, "another save is offered the library's designs");
        check(Library.others(root, first).isEmpty(), "a save is not offered its own designs");

        // The second save adds Alpha as it is, then changes it.
        Design added = offered.get(0).copy();
        added.weaponId = DesignStore.freeWeaponId(added.kind, second);
        check(Library.sameContent(added, a), "a design added from the library is the same design");
        second.add(added);
        check(Library.others(root, second).size() == 1, "an added design is no longer offered there");
        added.step(Stat.DAMAGE, 2);
        added.saved = 5000L;
        check(!Library.sameContent(added, a), "a changed design is a new version");
        check(Library.put(root, added, "Captain Two"), "a saved design replaces the library's version");
        check(Library.designs(root).size() == 2, "a new version does not add a second entry");
        check("Captain Two".equals(Library.from(root, a.uid)), "the library says who saved the newest version");
        List<Design> update = Library.others(root, first);
        check(update.size() == 1 && a.uid.equals(update.get(0).uid) && "wd_shot_001".equals(update.get(0).weaponId),
                "the first save is offered the newer version, on its own blank weapon");
        Design sameButNewer = a.copy();
        sameButNewer.saved = 9000L;
        org.json.JSONObject plain = Library.parse(null);
        Library.put(plain, sameButNewer, "x");
        check(Library.others(plain, first).isEmpty(), "a newer save time with the same weapon is not offered");

        // A save whose copy is newer than the library's (a write that failed) puts it back in.
        Design newest = added.copy();
        newest.step(Stat.RANGE, 1);
        newest.saved = 7000L;
        check(Library.share(root, java.util.Collections.singletonList(newest), "Captain Two"),
                "a newer design in a save replaces an older library version on load");
        Design older = a.copy();
        older.saved = 1L;
        check(!Library.share(root, java.util.Collections.singletonList(older), "Captain One"),
                "an older design in a save does not replace a newer library version");

        // Borrowed scripts are priced and named by the mods loaded now; that is not a change.
        Design renamed = b.copy();
        renamed.weaponId = "wd_beam_009";
        renamed.uid = "other";
        renamed.saved = 123L;
        Design reloaded = Design.fromJson(renamed.toJson());
        reloaded.borrowed().get(0).donorOp = 25f;
        reloaded.borrowed().get(0).donorName = "Ion Beam (renamed)";
        check(Library.sameContent(b, reloaded), "weapon id, id, save time and borrowed prices do not count as changes");

        check(Library.remove(root, b.uid), "a design can be removed from the library");
        check(Library.designs(root).size() == 1 && Library.removed(root, b.uid), "and is gone");
        check(!Library.share(root, first, "Captain One"), "loading the save that has it does not bring it back");
        boolean listed = false;
        for (Design d : Library.others(root, second)) listed |= b.uid.equals(d.uid);
        check(!listed, "and other saves no longer list it");
        Design again = b.copy();
        again.saved = 8000L;
        check(Library.put(root, again, "Captain One") && !Library.removed(root, b.uid)
                && Library.designs(root).size() == 2, "saving it again puts it back");
        check(Library.parse(root.toString()).optInt("version") == 1, "the library file has a format number");

        // 1.4.1: a design from another save that needs weapons this game lacks. No game runs here,
        // so no weapon is loaded: every picked look and borrowed script counts as missing.
        Design plainGun = design(Kind.SHOT, WeaponSize.SMALL);
        check(Library.unavailable(plainGun).isEmpty(), "a design with an automatic look and no borrowed scripts needs nothing");
        Design needy = design(Kind.SHOT, WeaponSize.SMALL);
        needy.look = "some_mod_cannon";
        needy.borrow(new Borrowed("some_mod_ion", Borrowed.Type.HIT, 10f, "Ion Thing"));
        List<String> missing = Library.unavailable(needy);
        check(missing.size() == 2 && missing.contains("look of some_mod_cannon")
                && missing.contains("on hit script of Ion Thing"), "a missing look and borrowed script are named, got " + missing);
        needy.look = null;
        needy.unborrow(0);
        check(Library.unavailable(needy).isEmpty(), "picking another look and removing the script lets the design in");
        check("a, b, c and 2 more".equals(Library.partList(java.util.Arrays.asList("a", "b", "c", "d", "e"))),
                "a long list names three parts and counts the rest");
        check("a".equals(Library.partList(java.util.Collections.singletonList("a"))), "a single part is named alone");
    }

    private static void priceGrowsWithWorth() {
        int last = 0;
        for (int rung = 0; rung < 60; rung++) {
            Design d = design(Kind.SHOT, WeaponSize.LARGE);
            d.set(Stat.DAMAGE, rung);
            int price = Costing.price(d);
            check(price >= last, "price never drops as damage rises, rung " + rung);
            check(price <= Costing.MAX_PRICE, "price stays under the ceiling");
            last = price;
        }
        check((long) Costing.MAX_PRICE * 200 < Integer.MAX_VALUE, "200 copies at the ceiling still fit a whole number");
    }

    private static void weaponIds() {
        check("wd_beam_042".equals(Kind.BEAM.weaponId(42)), "weapon id format");
        check(Kind.ofWeaponId("wd_laser_100") == Kind.LASER, "laser id parses");
        check(Kind.ofWeaponId("wd_missile_001") == Kind.MISSILE, "missile id parses");
        check(Kind.ofWeaponId("lightac") == null, "other weapons are not ours");
        check(Kind.ofWeaponId(null) == null, "null id is not ours");
        check(Kind.indexOf("wd_missile_010") == 10 && Kind.indexOf("lightac") == -1, "reserve index parses");
    }

    private static void freeWeaponIds() {
        List<Design> designs = new ArrayList<>();
        check("wd_shot_001".equals(DesignStore.freeWeaponId(Kind.SHOT, designs)), "first free ballistic is 001");
        Design taken = design(Kind.SHOT, WeaponSize.SMALL);
        taken.weaponId = "wd_shot_001";
        designs.add(taken);
        check("wd_shot_002".equals(DesignStore.freeWeaponId(Kind.SHOT, designs)), "taken ids are skipped");
        check("wd_beam_001".equals(DesignStore.freeWeaponId(Kind.BEAM, designs)), "kinds have separate reserves");
        for (int i = 2; i <= Kind.RESERVE; i++) {
            Design d = design(Kind.SHOT, WeaponSize.SMALL);
            d.weaponId = Kind.SHOT.weaponId(i);
            designs.add(d);
        }
        check(DesignStore.freeWeaponId(Kind.SHOT, designs) == null, "a full reserve has no free id");
    }

    private static void oldDesignsMoveIntoTheReserve() {
        List<Design> designs = new ArrayList<>();
        Design inside = design(Kind.SHOT, WeaponSize.SMALL);
        inside.weaponId = "wd_shot_001";
        Design outside = design(Kind.SHOT, WeaponSize.SMALL);
        outside.weaponId = "wd_shot_042";
        designs.add(inside);
        designs.add(outside);
        check(DesignStore.fitReserve(designs), "a design past the reserve is noticed");
        check("wd_shot_002".equals(outside.weaponId), "and moved to the first free blank weapon, got " + outside.weaponId);
        check(!DesignStore.fitReserve(designs), "designs inside the reserve stay put");
    }

    private static void reserveFiles() throws IOException {
        Path root = Paths.get("");
        List<String> rows = Files.readAllLines(root.resolve("data/weapons/weapon_data.csv"), StandardCharsets.UTF_8);
        Set<String> ids = new HashSet<>();
        for (String row : rows.subList(1, rows.size())) {
            if (row.isEmpty()) continue;
            ids.add(row.split(",")[1]);
        }
        Set<String> descriptions = new HashSet<>();
        for (String row : Files.readAllLines(root.resolve("data/strings/descriptions.csv"), StandardCharsets.UTF_8)) {
            descriptions.add(row.split(",")[0]);
        }
        check(Kind.RESERVE == 10, "10 blank weapons per projectile type");
        check(ids.size() == Kind.values().length * Kind.RESERVE, "weapon_data.csv holds the whole reserve, got " + ids.size());
        for (Kind kind : Kind.values()) {
            for (int i = 1; i <= Kind.RESERVE; i++) {
                String id = kind.weaponId(i);
                check(ids.contains(id), id + " has a weapon_data.csv row");
                check(descriptions.contains(id), id + " has a description");
                Path wpn = root.resolve("data/weapons/" + id + ".wpn");
                check(Files.isRegularFile(wpn), id + ".wpn exists");
                check(Files.isRegularFile(wpn) && read(wpn).contains("weapondesigner.combat.ScriptEveryFrame"),
                        id + ".wpn runs borrowed every-frame scripts");
                if (kind != Kind.BEAM) {
                    Path proj = root.resolve("data/weapons/proj/" + id + ".proj");
                    check(Files.isRegularFile(proj) && read(proj).contains("weapondesigner.combat.ScriptHitEffect"),
                            id + ".proj exists and runs the hit scripts");
                    check(Files.isRegularFile(proj) && read(proj).contains("weapondesigner.combat.RapidFire"),
                            id + ".proj tops up fast fire rates");
                } else {
                    check(Files.isRegularFile(wpn) && read(wpn).contains("weapondesigner.combat.ScriptBeamEffect"),
                            id + ".wpn runs the beam scripts");
                }
            }
        }
        check(!Files.exists(root.resolve("data/weapons/wd_shot_011.wpn")), "no blank weapons past the reserve");
        for (String name : new String[]{"mod_info.json", "weapon_designer.version", "data/weapons/weapon_data.csv",
                "data/strings/descriptions.csv", "data/config/version/version_files.csv",
                "data/config/LunaSettings.csv", "data/config/LunaSettingsConfig.json"}) {
            byte[] b = Files.readAllBytes(root.resolve(name));
            check(!(b.length >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF),
                    name + " has no UTF-8 BOM");
        }
    }

    /** 1.2.1 bug sweep: fixes that can be checked without the game. */
    private static void sweepFixes() {
        // A weapon firing faster than designed (rate of fire bonus) builds at most one shot of debt.
        double carry = 0;
        for (int i = 0; i < 600; i++) {
            RapidFire.Plan plan = RapidFire.plan(45, 1.0 / 60, carry, RapidFire.MAX_PER_SHOT, Double.POSITIVE_INFINITY);
            carry = plan.carry;
            check(plan.extras == 0, "real shots faster than designed need no extras");
        }
        check(carry >= -1.0, "the debt stays within one shot, got " + carry);
        RapidFire.Plan after = RapidFire.plan(45, 1.0 / 30 * 3, carry, RapidFire.MAX_PER_SHOT, Double.POSITIVE_INFINITY);
        check(after.represented >= 1, "back at the normal rate, extras come at once");

        // Missile damage per second counts the 0.12 s between a salvo's missiles, as the game does.
        Design rack = design(Kind.MISSILE, WeaponSize.SMALL);
        while (rack.value(Stat.SALVO) < 8f) rack.step(Stat.SALVO, 1);
        while (rack.value(Stat.RELOAD) > 1f) rack.step(Stat.RELOAD, 1);
        float salvo = Math.min(8f, rack.value(Stat.AMMO));
        float cycle = rack.value(Stat.RELOAD) + ScriptBook.MISSILE_BURST_DELAY * (salvo - 1f);
        check(Math.abs(Costing.damagePerSecond(rack) - rack.value(Stat.DAMAGE) * salvo / cycle) < 1e-3f,
                "missile damage per second includes the salvo's spacing");

        // Switching a new design's kind drops hints the new kind cannot carry.
        Design changing = design(Kind.MISSILE, WeaponSize.SMALL);
        changing.toggle(Hint.HEATSEEKER);
        changing.toggle(Hint.STRIKE);
        changing.toggle(Hint.CONSERVE);
        changing.kind = Kind.BEAM;
        changing.resetStats();
        changing.dropUnfitHints();
        check(changing.has(Hint.STRIKE) && !changing.has(Hint.HEATSEEKER) && changing.conserve() == 0
                && changing.chosenHints() == 1, "a beam keeps only the hints a beam can carry");
    }

    /** 1.2.0: the designer is a Manage tab; the colony menu option is gone, and OddiszCommons is checked by version. */
    private static void manageTab() {
        check(!Files.exists(Paths.get("data/campaign/rules.csv")), "no colony menu option any more");
        check(!Files.exists(Paths.get("src/com/fs/starfarer/api/impl/campaign/rulecmd")), "no rule commands left behind");
        // 1.3.0: nothing to unlock; the tab opens from the start.
        check(!Files.exists(Paths.get("src/weapondesigner/Workshop.java")), "no colony unlock any more");
        int[] min = {1, 0, 2};
        check(OddiszCommonsVersion.atLeast("1.0.2", min) && OddiszCommonsVersion.atLeast("1.0.4", min)
                && OddiszCommonsVersion.atLeast("1.1.0", min) && OddiszCommonsVersion.atLeast("2.0", min),
                "OddiszCommons 1.0.2 and newer are accepted");
        check(!OddiszCommonsVersion.atLeast("1.0.1", min) && !OddiszCommonsVersion.atLeast("0.4.1", min)
                && !OddiszCommonsVersion.atLeast("1.0", min), "older OddiszCommons is refused");
        check(OddiszCommonsVersion.atLeast("1.0.2a", min) && OddiszCommonsVersion.atLeast("dev", min)
                && OddiszCommonsVersion.atLeast(null, min), "a version that cannot be read does not block the game");
    }

    private static String read(Path path) throws IOException {
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }

    private static void lunaSettings() throws IOException {
        String csv = read(Paths.get("data/config/LunaSettings.csv"));
        for (String key : new String[]{Settings.OP_RATE, Settings.PRICE_PERCENT, Settings.OP_LIMIT, Settings.BORROW_PERCENT}) {
            check(csv.contains("\n" + key + ","), "LunaSettings.csv defines " + key);
        }
        check(csv.contains("\n" + Settings.OP_RATE + ",Design points to OP conversion rate,Int,10,"),
                "the conversion rate setting defaults to 10");
        check(!csv.contains("%"), "LunaSettings.csv has no % sign (LunaLib formats it and crashes on a bare %)");
    }

    private static void numberText() {
        check("1,250".equals(Text.number(1250f)), "thousands are grouped");
        check("0.094".equals(Text.number(0.094f)), "small numbers keep two digits, got " + Text.number(0.094f));
        check("2.5".equals(Text.number(2.5f)), "halves show one decimal");
        check("-12".equals(Text.grouped(-12)), "negative numbers keep their sign");
        check("zazolc gesla jazn".equals(Text.fontSafe("\u017ca\u017c\u00f3\u0142\u0107 g\u0119\u015bl\u0105 ja\u017a\u0144")
                .replace('\u00f3', 'o')), "Polish letters the fonts lack become plain ones");
        check("\u00f3".equals(Text.fontSafe("\u00f3")), "letters the fonts have stay");
        check("'quoted' - \"yes\"...".equals(Text.fontSafe("\u2018quoted\u2019 \u2014 \u201cyes\u201d\u2026")),
                "curly quotes, long dashes and the ellipsis become plain");
        String longWord = Text.breakLongWords("x".repeat(100) + " ok", 40);
        check(longWord.startsWith("x".repeat(40) + " ") && longWord.endsWith(" ok") && !longWord.contains("x".repeat(41)),
                "long words are split for wrapping");
        check("a b".equals(Text.breakLongWords("a b", 40)), "normal text is left alone");
    }

    /** Prints what designs copying a few base game weapons cost, for tuning. */
    private static void vanillaComparisons() {
        print("Light Autocannon (4)", shot(WeaponSize.SMALL, DamageType.KINETIC, 50, 2, 700, 0.8f, 800, 8, 20));
        print("Light Assault Gun (5)", shot(WeaponSize.SMALL, DamageType.HIGH_EXPLOSIVE, 40, 4, 700, 1f, 800, 5, 40));
        print("Heavy Autocannon (10)", shot(WeaponSize.MEDIUM, DamageType.KINETIC, 50, 4, 800, 0.9f, 900, 10, 20));
        print("Heavy Mauler (12)", shot(WeaponSize.MEDIUM, DamageType.HIGH_EXPLOSIVE, 200, 0.6f, 1000, 1f, 900, 5, 20));
        print("Mark IX (18)", shot(WeaponSize.LARGE, DamageType.KINETIC, 100, 3.5f, 900, 1f, 1000, 10, 15));
        print("Hellbore (16)", shot(WeaponSize.LARGE, DamageType.HIGH_EXPLOSIVE, 750, 0.33f, 900, 1f, 500, 10, 5));
    }

    private static Design shot(WeaponSize size, DamageType type, float damage, float rate, float range, float flux,
                               float speed, float spread, float turn) {
        Design d = design(Kind.SHOT, size);
        d.damage = type;
        nearest(d, Stat.DAMAGE, damage);
        nearest(d, Stat.RATE, rate);
        nearest(d, Stat.RANGE, range);
        nearest(d, Stat.FLUX, flux);
        nearest(d, Stat.SPEED, speed);
        nearest(d, Stat.ACCURACY, spread);
        nearest(d, Stat.TURN, turn);
        return d;
    }

    private static void nearest(Design d, Stat stat, float value) {
        float[] ladder = stat.table(d.kind, d.size);
        int best = 0;
        for (int i = 1; i < ladder.length; i++) {
            if (Math.abs(ladder[i] - value) < Math.abs(ladder[best] - value)) best = i;
        }
        d.set(stat, best);
    }

    private static void print(String name, Design d) {
        System.out.printf("  %-24s %2d OP  %4d DP  %6d credits  (raw %.1f)%n", name, Costing.op(d), Costing.designPoints(d),
                Costing.price(d), Costing.raw(d));
    }
}
