package com.arshooter.game

import android.content.Context

/** Everything saved on the phone between sessions (one SharedPreferences file). */
class Profile(ctx: Context) : SaveStore {
    private val p = ctx.getSharedPreferences("save", Context.MODE_PRIVATE)

    override fun load() = p.getInt("level", 1) to p.getInt("xp", 0)
    override fun save(level: Int, xp: Int) { p.edit().putInt("level", level).putInt("xp", xp).apply() }
    val level get() = load().first

    fun addXp(amount: Int) { val (l, x) = load(); val (nl, nx) = Progression.add(l, x, amount); save(nl, nx) }

    // ---- skills
    fun rank(s: Skill) = p.getInt("skill_${s.name}", 0)
    fun pointsLeft() = Skill.pointsFor(level) - Skill.values().sumOf { rank(it) }
    fun upgrade(s: Skill): Boolean {
        if (pointsLeft() <= 0 || rank(s) >= Skill.MAX_RANK) return false
        p.edit().putInt("skill_${s.name}", rank(s) + 1).apply(); return true
    }
    fun perks() = Skill.perks(Skill.values().associateWith { rank(it) })

    // ---- daily missions (stats are counted per day)
    fun today() = System.currentTimeMillis() / 86_400_000L
    fun stat(s: Stat) = p.getInt("d${today()}_${s.name}", 0)
    fun addStat(s: Stat, n: Int) { if (n > 0) p.edit().putInt("d${today()}_${s.name}", stat(s) + n).apply() }
    fun claimed(i: Int) = p.getBoolean("d${today()}_claim$i", false)
    fun claim(i: Int, m: Mission): Boolean {
        if (claimed(i) || stat(m.stat) < m.target) return false
        p.edit().putBoolean("d${today()}_claim$i", true).apply(); addXp(m.xp); return true
    }

    // ---- zones respawn 30 minutes after being cleared
    fun zoneOpen(z: Zone) = System.currentTimeMillis() > p.getLong("z_${z.id}", 0)
    fun clearZone(id: String) { p.edit().putLong("z_$id", System.currentTimeMillis() + 30 * 60_000L).apply() }

    var awareOk: Boolean
        get() = p.getBoolean("aware_ok", false)
        set(v) { p.edit().putBoolean("aware_ok", v).apply() }
}
