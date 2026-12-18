# Credits and licenses

Every third-party model and sound in this game is **CC0 1.0 (public domain)**: free to use in a published,
paid or free game, no attribution required. We credit the authors anyway. No franchise (Call of Duty or other)
models, sounds, names or look-alikes are used.

The game's own code is separate from these assets. `tools/convert_assets.py` and `tools/make_sounds.py`
rebuild every file in `app/src/main/assets/` from the packs below.

## 3D models (`app/src/main/assets/models/`)

| Files | What | Author / pack | License | Source |
|---|---|---|---|---|
| `skel_minion`, `skel_mage`, `skel_rogue`, `skel_warrior`, `skel_zombie`, `skeleton.anim` | Skeleton enemies, their weapons (crossbow, staff, blades, axe, shield) and animations (idle, walk, run, attacks, death, rising from the ground) | Kay Lousberg, **KayKit Character Pack: Skeletons 1.0** | CC0 (LICENSE.txt in the pack) | [kaylousberg.itch.io](https://kaylousberg.itch.io/kaykit-skeletons), [KayKit GitHub](https://github.com/KayKit-Game-Assets/KayKit-Character-Pack-Skeletons-1.0) |
| `gun_rifle` (Assault Rifle 2-1), `gun_pistol` (Pistol 1), `gun_shotgun` (Shotgun Short Stock), `gun_smg` (Submachine Gun 2), `gun_marksman` (Assault Rifle 4), `gun_sniper` (Sniper Rifle 1), `gun_lmg` (Assault Rifle 2-4) | First-person guns; paint lightened so they read on a camera feed | Quaternius, **50 Low Poly Guns** | CC0 | [quaternius.com](https://quaternius.com), GLB copies from [shooter-asset-library](https://github.com/Touhid-HZ/shooter-asset-library) (ATTRIBUTION.md there) |
| `gun_launcher` (Rocket Launcher) | Launcher | Kenney, **Weapon Pack** | CC0 | [kenney.nl](https://kenney.nl/assets/weapon-pack), GLB copy from shooter-asset-library |
| `skel_guard` | Shield bearer: KayKit Rogue with Blade and Shield Large B | Kay Lousberg, KayKit Skeletons (above) | CC0 | as above |

## Sounds (`app/src/main/assets/sfx/`)

| Files | What | Author / pack | License | Source |
|---|---|---|---|---|
| `rifle_*` (AR-15), `pistol_*` (Walther PPQ), `shotgun_*` (Benelli Nova), `lmg_*` (AK-47), `sniper_1` (Savage 10) | Real recorded gunshots, trimmed | **The Free Firearm Sound Library** | CC0 | [OpenGameArt](https://opengameart.org/content/the-free-firearm-sound-library), copy in [fps-asset-kit](https://github.com/petroulacl/fps-asset-kit) |
| `hit_*`, `head_*`, `kill_*`, `hurt_*`, `step_*`, `shield_*`, `shield_break_*`, `click_1` | Punches, bone cracks, falls, footsteps | Kenney, **Impact Sounds** | CC0 (License.txt in the pack) | [kenney.nl](https://kenney.nl/assets/impact-sounds) |
| `reload_1`, `empty_1`, `warn_*`, `swap_*` | Magazine click and latch, blade draw (enemy attack wind-up) | Kenney, **RPG Audio** | CC0 | [kenney.nl](https://kenney.nl/assets/rpg-audio), [OpenGameArt](https://opengameart.org/content/50-rpg-sound-effects) |
| `spawn_*`, `drone_1`, `airstrike_*`, `launcher_*`, `shield_full_1` | Ground rumble, drone laser, explosions, rocket whoosh | Kenney, **Sci-fi Sounds** | CC0 | [kenney.nl](https://kenney.nl/assets/sci-fi-sounds) |
| `wave_1`, `levelup_1`, `streak_1`, `down_1`, `cleared_1`, `perk_offer_1` | Announcer: "Go go go", "Level up", "Power up", "Medic", "Target destroyed", "Objective achieved" | Kenney, **Voiceover Pack** | CC0 | [kenney.nl](https://kenney.nl/assets/voiceover-pack) |
| `perk_1` | Perk chosen sting | Kenney, **Music Jingles** (Steel) | CC0 (license.txt in the pack) | [kenney.nl](https://kenney.nl/assets/music-jingles) |
| `ambience_1` | Low wind loop | Made for this game in `tools/make_sounds.py` | Ours | |

Thanks to Kay Lousberg, Quaternius, Kenney and the Free Firearm Sound Library for giving their work away.
